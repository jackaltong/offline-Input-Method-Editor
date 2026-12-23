#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define HAS_NEON 1
#if defined(__aarch64__) && defined(__linux__)
#include <sys/auxv.h>
#ifndef AT_HWCAP
#define AT_HWCAP 16
#endif
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#define CAN_RUNTIME_SDOT 1
static int g_has_sdot = -1;
static inline int detect_sdot(void) {
    int v = g_has_sdot;
    if (v < 0) {
        unsigned long hwcap = getauxval(AT_HWCAP);
        v = (hwcap & HWCAP_ASIMDDP) ? 1 : 0;
        g_has_sdot = v;
    }
    return v;
}
#else
#define CAN_RUNTIME_SDOT 0
#endif
#else
#define HAS_NEON 0
#define CAN_RUNTIME_SDOT 0
#endif

#define BOS_ID 2
#define LN_EPS 1e-5f

typedef struct {
    float *ln1_w, *ln1_b, *ln2_w, *ln2_b;
    int8_t *qkv_w;  float *qkv_s, *qkv_b;
    int8_t *proj_w; float *proj_s, *proj_b;
    int8_t *fc_w;   float *fc_s, *fc_b;
    int8_t *out_w;  float *out_s, *out_b;
} Block;

typedef struct {
    int vocab;
    int n_layer;
    int n_head;
    int n_embd;
    int head_dim;
    int max_ctx;
    int ffn_dim;

    uint8_t *blob;       /* Single contiguous copy of safetensors tensor data section */
    size_t blob_len;

    int8_t *tok_w;       /* [vocab, n_embd] */
    float  *tok_s;       /* [vocab] */
    float  *pos_w;       /* [max_ctx, n_embd] */
    float  *ln_f_w;      /* [n_embd] */
    float  *ln_f_b;      /* [n_embd] */
    Block  *blocks;

    /* Reusable workspace & KV-cache (guarded by synchronized on Java side) */
    float *k_cache;      /* [n_layer * max_ctx * n_embd] */
    float *v_cache;      /* [n_layer * max_ctx * n_embd] */
    float *x, *norm, *qkv, *attn_out, *proj_out, *ffn_mid, *ffn_out, *logits;
    int8_t *xq;          /* quantized activation buffer [max(ffn_dim, n_embd)] */
} LmHandle;

static inline int64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + (int64_t)ts.tv_nsec;
}

static inline float quantize_f32_to_i8(const float *x, int8_t *xq, int n) {
    float amax = 0.0f;
    for (int i = 0; i < n; i++) {
        float v = fabsf(x[i]);
        if (v > amax) amax = v;
    }
    if (amax < 1e-12f) {
        memset(xq, 0, (size_t)n);
        return 0.0f;
    }
    float inv = 127.0f / amax;
    for (int i = 0; i < n; i++) {
        int q = (int)lrintf(x[i] * inv);
        if (q > 127) q = 127;
        else if (q < -127) q = -127;
        xq[i] = (int8_t)q;
    }
    return amax / 127.0f;
}

#if HAS_NEON
static inline int32_t dot_i8_neon(const int8_t *w, const int8_t *x, int cols) {
    int32x4_t acc0 = vdupq_n_s32(0);
    int32x4_t acc1 = vdupq_n_s32(0);
    int c = 0;
    for (; c + 16 <= cols; c += 16) {
        int8x16_t vw = vld1q_s8(w + c);
        int8x16_t vx = vld1q_s8(x + c);
        int16x8_t p0 = vmull_s8(vget_low_s8(vw), vget_low_s8(vx));
#if defined(__aarch64__)
        int16x8_t p1 = vmull_high_s8(vw, vx);
#else
        int16x8_t p1 = vmull_s8(vget_high_s8(vw), vget_high_s8(vx));
#endif
        acc0 = vpadalq_s16(acc0, p0);
        acc1 = vpadalq_s16(acc1, p1);
    }
    int32x4_t sum = vaddq_s32(acc0, acc1);
#if defined(__aarch64__)
    int32_t total = vaddvq_s32(sum);
#else
    int32x2_t s2 = vadd_s32(vget_low_s32(sum), vget_high_s32(sum));
    int32_t total = vget_lane_s32(s2, 0) + vget_lane_s32(s2, 1);
#endif
    for (; c < cols; c++) total += (int32_t)w[c] * (int32_t)x[c];
    return total;
}

#if CAN_RUNTIME_SDOT
/*
 * ARMv8.2-A DotProd (sdot / vdotq_s32) 4-row tiled int8xint8 matvec.
 * Compiled with target("+dotprod") ONLY for this function and dispatched at
 * runtime via getauxval(AT_HWCAP) & HWCAP_ASIMDDP so baseline ARMv8.0 devices
 * never execute an sdot instruction while 2019+ ARM64 devices get 2-3x speedup
 * with 100% bit-identical int32 accumulation.
 */
__attribute__((target("arch=armv8.2-a+dotprod"), noinline))
static void matvec_i8_4row_sdot(const int8_t *W, const float *S, const float *B,
                                const int8_t *xq, float x_scale, float *out, int rows, int cols) {
    int r = 0;
    for (; r + 4 <= rows; r += 4) {
        const int8_t *w0 = W + (size_t)(r + 0) * cols;
        const int8_t *w1 = W + (size_t)(r + 1) * cols;
        const int8_t *w2 = W + (size_t)(r + 2) * cols;
        const int8_t *w3 = W + (size_t)(r + 3) * cols;
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0);
        int32x4_t a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        int c = 0;
        for (; c + 32 <= cols; c += 32) {
            int8x16_t vx0 = vld1q_s8(xq + c);
            int8x16_t vx1 = vld1q_s8(xq + c + 16);
            a0 = vdotq_s32(a0, vld1q_s8(w0 + c), vx0);
            a0 = vdotq_s32(a0, vld1q_s8(w0 + c + 16), vx1);
            a1 = vdotq_s32(a1, vld1q_s8(w1 + c), vx0);
            a1 = vdotq_s32(a1, vld1q_s8(w1 + c + 16), vx1);
            a2 = vdotq_s32(a2, vld1q_s8(w2 + c), vx0);
            a2 = vdotq_s32(a2, vld1q_s8(w2 + c + 16), vx1);
            a3 = vdotq_s32(a3, vld1q_s8(w3 + c), vx0);
            a3 = vdotq_s32(a3, vld1q_s8(w3 + c + 16), vx1);
        }
        for (; c + 16 <= cols; c += 16) {
            int8x16_t vx = vld1q_s8(xq + c);
            a0 = vdotq_s32(a0, vld1q_s8(w0 + c), vx);
            a1 = vdotq_s32(a1, vld1q_s8(w1 + c), vx);
            a2 = vdotq_s32(a2, vld1q_s8(w2 + c), vx);
            a3 = vdotq_s32(a3, vld1q_s8(w3 + c), vx);
        }
        int32_t d0 = vaddvq_s32(a0), d1 = vaddvq_s32(a1);
        int32_t d2 = vaddvq_s32(a2), d3 = vaddvq_s32(a3);
        for (; c < cols; c++) {
            int32_t xv = (int32_t)xq[c];
            d0 += (int32_t)w0[c] * xv;
            d1 += (int32_t)w1[c] * xv;
            d2 += (int32_t)w2[c] * xv;
            d3 += (int32_t)w3[c] * xv;
        }
        float b0 = B ? B[r + 0] : 0.0f, b1 = B ? B[r + 1] : 0.0f;
        float b2 = B ? B[r + 2] : 0.0f, b3 = B ? B[r + 3] : 0.0f;
        out[r + 0] = (float)d0 * (S[r + 0] * x_scale) + b0;
        out[r + 1] = (float)d1 * (S[r + 1] * x_scale) + b1;
        out[r + 2] = (float)d2 * (S[r + 2] * x_scale) + b2;
        out[r + 3] = (float)d3 * (S[r + 3] * x_scale) + b3;
    }
    for (; r < rows; r++) {
        const int8_t *w = W + (size_t)r * cols;
        int32x4_t acc = vdupq_n_s32(0);
        int c = 0;
        for (; c + 16 <= cols; c += 16) {
            acc = vdotq_s32(acc, vld1q_s8(w + c), vld1q_s8(xq + c));
        }
        int32_t d = vaddvq_s32(acc);
        for (; c < cols; c++) d += (int32_t)w[c] * (int32_t)xq[c];
        out[r] = (float)d * (S[r] * x_scale) + (B ? B[r] : 0.0f);
    }
}
#endif

/* 4-row tiled NEON int8xint8 matvec: loads x once per 4 weight rows. */
static void matvec_i8_4row(const int8_t *W, const float *S, const float *B,
                           const int8_t *xq, float x_scale, float *out, int rows, int cols) {
#if CAN_RUNTIME_SDOT
    if (detect_sdot()) {
        matvec_i8_4row_sdot(W, S, B, xq, x_scale, out, rows, cols);
        return;
    }
#endif
    int r = 0;
    for (; r + 4 <= rows; r += 4) {
        const int8_t *w0 = W + (size_t)(r + 0) * cols;
        const int8_t *w1 = W + (size_t)(r + 1) * cols;
        const int8_t *w2 = W + (size_t)(r + 2) * cols;
        const int8_t *w3 = W + (size_t)(r + 3) * cols;
        int32x4_t a0 = vdupq_n_s32(0), a1 = vdupq_n_s32(0);
        int32x4_t a2 = vdupq_n_s32(0), a3 = vdupq_n_s32(0);
        int c = 0;
        for (; c + 16 <= cols; c += 16) {
            int8x16_t vx = vld1q_s8(xq + c);
            int8x8_t vxl = vget_low_s8(vx);
            int8x8_t vxh = vget_high_s8(vx);

            int8x16_t vw0 = vld1q_s8(w0 + c);
            a0 = vpadalq_s16(a0, vmull_s8(vget_low_s8(vw0), vxl));
            a0 = vpadalq_s16(a0, vmull_s8(vget_high_s8(vw0), vxh));

            int8x16_t vw1 = vld1q_s8(w1 + c);
            a1 = vpadalq_s16(a1, vmull_s8(vget_low_s8(vw1), vxl));
            a1 = vpadalq_s16(a1, vmull_s8(vget_high_s8(vw1), vxh));

            int8x16_t vw2 = vld1q_s8(w2 + c);
            a2 = vpadalq_s16(a2, vmull_s8(vget_low_s8(vw2), vxl));
            a2 = vpadalq_s16(a2, vmull_s8(vget_high_s8(vw2), vxh));

            int8x16_t vw3 = vld1q_s8(w3 + c);
            a3 = vpadalq_s16(a3, vmull_s8(vget_low_s8(vw3), vxl));
            a3 = vpadalq_s16(a3, vmull_s8(vget_high_s8(vw3), vxh));
        }
#if defined(__aarch64__)
        int32_t d0 = vaddvq_s32(a0), d1 = vaddvq_s32(a1);
        int32_t d2 = vaddvq_s32(a2), d3 = vaddvq_s32(a3);
#else
        int32x2_t t0 = vadd_s32(vget_low_s32(a0), vget_high_s32(a0));
        int32x2_t t1 = vadd_s32(vget_low_s32(a1), vget_high_s32(a1));
        int32x2_t t2 = vadd_s32(vget_low_s32(a2), vget_high_s32(a2));
        int32x2_t t3 = vadd_s32(vget_low_s32(a3), vget_high_s32(a3));
        int32_t d0 = vget_lane_s32(t0, 0) + vget_lane_s32(t0, 1);
        int32_t d1 = vget_lane_s32(t1, 0) + vget_lane_s32(t1, 1);
        int32_t d2 = vget_lane_s32(t2, 0) + vget_lane_s32(t2, 1);
        int32_t d3 = vget_lane_s32(t3, 0) + vget_lane_s32(t3, 1);
#endif
        for (; c < cols; c++) {
            int32_t xv = (int32_t)xq[c];
            d0 += (int32_t)w0[c] * xv;
            d1 += (int32_t)w1[c] * xv;
            d2 += (int32_t)w2[c] * xv;
            d3 += (int32_t)w3[c] * xv;
        }
        float b0 = B ? B[r + 0] : 0.0f, b1 = B ? B[r + 1] : 0.0f;
        float b2 = B ? B[r + 2] : 0.0f, b3 = B ? B[r + 3] : 0.0f;
        out[r + 0] = (float)d0 * (S[r + 0] * x_scale) + b0;
        out[r + 1] = (float)d1 * (S[r + 1] * x_scale) + b1;
        out[r + 2] = (float)d2 * (S[r + 2] * x_scale) + b2;
        out[r + 3] = (float)d3 * (S[r + 3] * x_scale) + b3;
    }
    for (; r < rows; r++) {
        int32_t d = dot_i8_neon(W + (size_t)r * cols, xq, cols);
        out[r] = (float)d * (S[r] * x_scale) + (B ? B[r] : 0.0f);
    }
}
#elif defined(__AVX2__)
#include <immintrin.h>
static inline int32_t hsum256_epi32(__m256i v) {
    __m128i lo = _mm256_castsi256_si128(v);
    __m128i hi = _mm256_extracti128_si256(v, 1);
    __m128i s = _mm_add_epi32(lo, hi);
    s = _mm_add_epi32(s, _mm_shuffle_epi32(s, _MM_SHUFFLE(1, 0, 3, 2)));
    s = _mm_add_epi32(s, _mm_shuffle_epi32(s, _MM_SHUFFLE(2, 3, 0, 1)));
    return _mm_cvtsi128_si32(s);
}
static void matvec_i8_4row(const int8_t *W, const float *S, const float *B,
                           const int8_t *xq, float x_scale, float *out, int rows, int cols) {
    int r = 0;
    for (; r + 4 <= rows; r += 4) {
        const int8_t *w0 = W + (size_t)(r + 0) * cols;
        const int8_t *w1 = W + (size_t)(r + 1) * cols;
        const int8_t *w2 = W + (size_t)(r + 2) * cols;
        const int8_t *w3 = W + (size_t)(r + 3) * cols;
        __m256i a0 = _mm256_setzero_si256(), a1 = _mm256_setzero_si256();
        __m256i a2 = _mm256_setzero_si256(), a3 = _mm256_setzero_si256();
        int c = 0;
        for (; c + 16 <= cols; c += 16) {
            __m256i vx = _mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(xq + c)));
            a0 = _mm256_add_epi32(a0, _mm256_madd_epi16(_mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(w0 + c))), vx));
            a1 = _mm256_add_epi32(a1, _mm256_madd_epi16(_mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(w1 + c))), vx));
            a2 = _mm256_add_epi32(a2, _mm256_madd_epi16(_mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(w2 + c))), vx));
            a3 = _mm256_add_epi32(a3, _mm256_madd_epi16(_mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(w3 + c))), vx));
        }
        int32_t d0 = hsum256_epi32(a0), d1 = hsum256_epi32(a1);
        int32_t d2 = hsum256_epi32(a2), d3 = hsum256_epi32(a3);
        for (; c < cols; c++) {
            int32_t xv = (int32_t)xq[c];
            d0 += (int32_t)w0[c] * xv; d1 += (int32_t)w1[c] * xv;
            d2 += (int32_t)w2[c] * xv; d3 += (int32_t)w3[c] * xv;
        }
        out[r + 0] = (float)d0 * (S[r + 0] * x_scale) + (B ? B[r + 0] : 0.0f);
        out[r + 1] = (float)d1 * (S[r + 1] * x_scale) + (B ? B[r + 1] : 0.0f);
        out[r + 2] = (float)d2 * (S[r + 2] * x_scale) + (B ? B[r + 2] : 0.0f);
        out[r + 3] = (float)d3 * (S[r + 3] * x_scale) + (B ? B[r + 3] : 0.0f);
    }
    for (; r < rows; r++) {
        const int8_t *w = W + (size_t)r * cols;
        __m256i a = _mm256_setzero_si256();
        int c = 0;
        for (; c + 16 <= cols; c += 16) {
            __m256i vx = _mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(xq + c)));
            a = _mm256_add_epi32(a, _mm256_madd_epi16(_mm256_cvtepi8_epi16(_mm_loadu_si128((const __m128i *)(w + c))), vx));
        }
        int32_t d = hsum256_epi32(a);
        for (; c < cols; c++) d += (int32_t)w[c] * (int32_t)xq[c];
        out[r] = (float)d * (S[r] * x_scale) + (B ? B[r] : 0.0f);
    }
}
#else
static void matvec_i8_4row(const int8_t *W, const float *S, const float *B,
                           const int8_t *xq, float x_scale, float *out, int rows, int cols) {
    for (int r = 0; r < rows; r++) {
        const int8_t *w = W + (size_t)r * cols;
        int32_t d = 0;
        for (int c = 0; c < cols; c++) d += (int32_t)w[c] * (int32_t)xq[c];
        out[r] = (float)d * (S[r] * x_scale) + (B ? B[r] : 0.0f);
    }
}
#endif

static void matvec_i8(const int8_t *W, const float *S, const float *B,
                      const float *x, int8_t *xq, float *out, int rows, int cols) {
    float xs = quantize_f32_to_i8(x, xq, cols);
    if (xs == 0.0f) {
        if (B) memcpy(out, B, (size_t)rows * sizeof(float));
        else memset(out, 0, (size_t)rows * sizeof(float));
        return;
    }
    matvec_i8_4row(W, S, B, xq, xs, out, rows, cols);
}

static void layer_norm(const float *x, const float *w, const float *b, float *out, int n) {
    float sum = 0.0f;
    for (int i = 0; i < n; i++) sum += x[i];
    float mean = sum / (float)n;
    float var = 0.0f;
    for (int i = 0; i < n; i++) {
        float d = x[i] - mean;
        var += d * d;
    }
    float inv = 1.0f / sqrtf(var / (float)n + LN_EPS);
    for (int i = 0; i < n; i++) {
        out[i] = (x[i] - mean) * inv * w[i] + b[i];
    }
}

static int step_hidden(LmHandle *m, int tok_id, int pos, int64_t deadline_ns) {
    const int D = m->n_embd;
    float *x = m->x;
    const int8_t *tw = m->tok_w + (size_t)tok_id * D;
    float ts = m->tok_s[tok_id];
    const float *pw = m->pos_w + (size_t)pos * D;
    for (int i = 0; i < D; i++) x[i] = (float)tw[i] * ts + pw[i];

    const float inv_sqrt_hd = 1.0f / sqrtf((float)m->head_dim);
    float scores[64];

    for (int l = 0; l < m->n_layer; l++) {
        if (deadline_ns > 0 && now_ns() > deadline_ns) return 0;
        const Block *b = &m->blocks[l];
        layer_norm(x, b->ln1_w, b->ln1_b, m->norm, D);
        matvec_i8(b->qkv_w, b->qkv_s, b->qkv_b, m->norm, m->xq, m->qkv, D * 3, D);

        size_t layer_base = (size_t)l * m->max_ctx * D;
        float *k_cur = m->k_cache + layer_base + (size_t)pos * D;
        float *v_cur = m->v_cache + layer_base + (size_t)pos * D;
        memcpy(k_cur, m->qkv + D, (size_t)D * sizeof(float));
        memcpy(v_cur, m->qkv + 2 * D, (size_t)D * sizeof(float));

        memset(m->attn_out, 0, (size_t)D * sizeof(float));
        for (int h = 0; h < m->n_head; h++) {
            int hoff = h * m->head_dim;
            const float *qh = m->qkv + hoff;
            float max_s = -1e30f;
            for (int t = 0; t <= pos; t++) {
                const float *kt = m->k_cache + layer_base + (size_t)t * D + hoff;
                float dot = 0.0f;
                for (int d = 0; d < m->head_dim; d++) dot += qh[d] * kt[d];
                float s = dot * inv_sqrt_hd;
                scores[t] = s;
                if (s > max_s) max_s = s;
            }
            float sum_exp = 0.0f;
            for (int t = 0; t <= pos; t++) {
                float e = expf(scores[t] - max_s);
                scores[t] = e;
                sum_exp += e;
            }
            float inv_sum = 1.0f / sum_exp;
            float *ao = m->attn_out + hoff;
            for (int t = 0; t <= pos; t++) {
                float w = scores[t] * inv_sum;
                const float *vt = m->v_cache + layer_base + (size_t)t * D + hoff;
                for (int d = 0; d < m->head_dim; d++) ao[d] += w * vt[d];
            }
        }

        matvec_i8(b->proj_w, b->proj_s, b->proj_b, m->attn_out, m->xq, m->proj_out, D, D);
        for (int i = 0; i < D; i++) x[i] += m->proj_out[i];

        layer_norm(x, b->ln2_w, b->ln2_b, m->norm, D);
        matvec_i8(b->fc_w, b->fc_s, b->fc_b, m->norm, m->xq, m->ffn_mid, m->ffn_dim, D);
        for (int i = 0; i < m->ffn_dim; i++) {
            float v = m->ffn_mid[i];
            float c = 0.7978845608f * (v + 0.044715f * v * v * v);
            m->ffn_mid[i] = 0.5f * v * (1.0f + tanhf(c));
        }
        matvec_i8(b->out_w, b->out_s, b->out_b, m->ffn_mid, m->xq, m->ffn_out, D, m->ffn_dim);
        for (int i = 0; i < D; i++) x[i] += m->ffn_out[i];
    }
    layer_norm(x, m->ln_f_w, m->ln_f_b, m->norm, D);
    return 1;
}

static int compute_log_probs(LmHandle *m, const int *query_ids, int q_count,
                             float *out_lp, int64_t deadline_ns) {
    float xs = quantize_f32_to_i8(m->norm, m->xq, m->n_embd);
    if (xs == 0.0f) {
        memset(m->logits, 0, (size_t)m->vocab * sizeof(float));
    } else {
        const int chunk = 1024;
        for (int r0 = 0; r0 < m->vocab; r0 += chunk) {
            if (deadline_ns > 0 && now_ns() > deadline_ns) return 0;
            int rows = m->vocab - r0;
            if (rows > chunk) rows = chunk;
            matvec_i8_4row(m->tok_w + (size_t)r0 * m->n_embd, m->tok_s + r0, NULL,
                           m->xq, xs, m->logits + r0, rows, m->n_embd);
        }
    }
    if (deadline_ns > 0 && now_ns() > deadline_ns) return 0;
    float max_l = -1e30f;
    for (int v = 0; v < m->vocab; v++) {
        if (m->logits[v] > max_l) max_l = m->logits[v];
    }
    double sum_exp = 0.0;
    for (int v = 0; v < m->vocab; v++) {
        sum_exp += (double)expf(m->logits[v] - max_l);
    }
    float lse = max_l + (float)log(sum_exp);
    for (int i = 0; i < q_count; i++) {
        out_lp[i] = m->logits[query_ids[i]] - lse;
    }
    return (deadline_ns > 0 && now_ns() > deadline_ns) ? 0 : 1;
}

/* Compact candidate Trie allocated in a flat arena for zero-leak DFS */
typedef struct {
    int tok_id;
    int first_child;
    int next_sibling;
    int cand_head; /* linked list of candidate indices ending at this node */
} TrieNode;

typedef struct {
    int cand_idx;
    int next;
} CandLink;

typedef struct {
    TrieNode *nodes;
    int node_cap, node_len;
    CandLink *links;
    int link_cap, link_len;
} TrieArena;

static int trie_new_node(TrieArena *a, int tok) {
    if (a->node_len >= a->node_cap) {
        a->node_cap = a->node_cap ? a->node_cap * 2 : 64;
        a->nodes = (TrieNode *)realloc(a->nodes, (size_t)a->node_cap * sizeof(TrieNode));
    }
    int idx = a->node_len++;
    a->nodes[idx].tok_id = tok;
    a->nodes[idx].first_child = -1;
    a->nodes[idx].next_sibling = -1;
    a->nodes[idx].cand_head = -1;
    return idx;
}

static int trie_get_or_add(TrieArena *a, int parent, int tok) {
    int ch = a->nodes[parent].first_child;
    while (ch >= 0) {
        if (a->nodes[ch].tok_id == tok) return ch;
        ch = a->nodes[ch].next_sibling;
    }
    int n = trie_new_node(a, tok);
    a->nodes[n].next_sibling = a->nodes[parent].first_child;
    a->nodes[parent].first_child = n;
    return n;
}

static void trie_add_cand(TrieArena *a, int node, int cand_idx) {
    if (a->link_len >= a->link_cap) {
        a->link_cap = a->link_cap ? a->link_cap * 2 : 32;
        a->links = (CandLink *)realloc(a->links, (size_t)a->link_cap * sizeof(CandLink));
    }
    int l = a->link_len++;
    a->links[l].cand_idx = cand_idx;
    a->links[l].next = a->nodes[node].cand_head;
    a->nodes[node].cand_head = l;
}

static int dfs_score(LmHandle *m, const TrieArena *a, int node, int pos,
                     double acc, double *scores, int64_t deadline_ns) {
    for (int l = a->nodes[node].cand_head; l >= 0; l = a->links[l].next) {
        scores[a->links[l].cand_idx] = acc;
    }
    int first = a->nodes[node].first_child;
    if (first < 0 || pos >= m->max_ctx) return 1;
    if (deadline_ns > 0 && now_ns() > deadline_ns) return 0;

    int child_nodes[32];
    int child_toks[32];
    float child_lps[32];
    int count = 0;
    for (int ch = first; ch >= 0 && count < 32; ch = a->nodes[ch].next_sibling) {
        child_nodes[count] = ch;
        child_toks[count] = a->nodes[ch].tok_id;
        count++;
    }
    if (!compute_log_probs(m, child_toks, count, child_lps, deadline_ns)) return 0;

    for (int i = 0; i < count; i++) {
        int ch = child_nodes[i];
        double next_acc = acc + (double)child_lps[i];
        if (a->nodes[ch].first_child < 0) {
            for (int l = a->nodes[ch].cand_head; l >= 0; l = a->links[l].next) {
                scores[a->links[l].cand_idx] = next_acc;
            }
        } else {
            if (!step_hidden(m, child_toks[i], pos, deadline_ns)) return 0;
            if (!dfs_score(m, a, ch, pos + 1, next_acc, scores, deadline_ns)) return 0;
        }
    }
    return (deadline_ns > 0 && now_ns() > deadline_ns) ? 0 : 1;
}

static void free_handle(LmHandle *m) {
    if (!m) return;
    free(m->blob);
    free(m->blocks);
    free(m->k_cache); free(m->v_cache);
    free(m->x); free(m->norm); free(m->qkv); free(m->attn_out);
    free(m->proj_out); free(m->ffn_mid); free(m->ffn_out);
    free(m->logits); free(m->xq);
    free(m);
}

/*
 * tensorOffsets layout (all byte offsets relative to tensor data section):
 *   0: tok.weight, 1: tok.weight.scale, 2: pos.weight, 3: ln_f.weight, 4: ln_f.bias
 *   Per layer l (base = 5 + l * 16):
 *     0: ln1.w, 1: ln1.b, 2: ln2.w, 3: ln2.b,
 *     4: qkv.w, 5: qkv.s, 6: qkv.b,
 *     7: proj.w, 8: proj.s, 9: proj.b,
 *     10: fc.w, 11: fc.s, 12: fc.b,
 *     13: out.w, 14: out.s, 15: out.b
 */
static jlong JNICALL
lm_create(
        JNIEnv *env, jclass clazz,
        jbyteArray jData, jint dataBase, jint dataLen,
        jint vocab, jint nLayer, jint nHead, jint nEmbd, jint maxCtx,
        jintArray jOffsets) {
    (void)clazz;
    if (nLayer <= 0 || nHead <= 0 || nEmbd <= 0 || maxCtx <= 0 || maxCtx > 64 || dataLen <= 0) {
        return 0;
    }
    LmHandle *m = (LmHandle *)calloc(1, sizeof(LmHandle));
    if (!m) return 0;
    m->vocab = vocab;
    m->n_layer = nLayer;
    m->n_head = nHead;
    m->n_embd = nEmbd;
    m->head_dim = nEmbd / nHead;
    m->max_ctx = maxCtx;
    m->ffn_dim = nEmbd * 4;

    /* Allocate 16-byte aligned copy of tensor data */
    if (posix_memalign((void **)&m->blob, 16, (size_t)dataLen) != 0) {
        free_handle(m);
        return 0;
    }
    m->blob_len = (size_t)dataLen;
    (*env)->GetByteArrayRegion(env, jData, dataBase, dataLen, (jbyte *)m->blob);

    int expectedOffs = 5 + nLayer * 16;
    if ((*env)->GetArrayLength(env, jOffsets) < expectedOffs) {
        free_handle(m);
        return 0;
    }
    jint *offs = (*env)->GetIntArrayElements(env, jOffsets, NULL);
    if (!offs) {
        free_handle(m);
        return 0;
    }

    m->tok_w  = (int8_t *)(m->blob + offs[0]);
    m->tok_s  = (float  *)(m->blob + offs[1]);
    m->pos_w  = (float  *)(m->blob + offs[2]);
    m->ln_f_w = (float  *)(m->blob + offs[3]);
    m->ln_f_b = (float  *)(m->blob + offs[4]);

    m->blocks = (Block *)calloc((size_t)nLayer, sizeof(Block));
    for (int l = 0; l < nLayer; l++) {
        int b = 5 + l * 16;
        m->blocks[l].ln1_w  = (float  *)(m->blob + offs[b + 0]);
        m->blocks[l].ln1_b  = (float  *)(m->blob + offs[b + 1]);
        m->blocks[l].ln2_w  = (float  *)(m->blob + offs[b + 2]);
        m->blocks[l].ln2_b  = (float  *)(m->blob + offs[b + 3]);
        m->blocks[l].qkv_w  = (int8_t *)(m->blob + offs[b + 4]);
        m->blocks[l].qkv_s  = (float  *)(m->blob + offs[b + 5]);
        m->blocks[l].qkv_b  = (float  *)(m->blob + offs[b + 6]);
        m->blocks[l].proj_w = (int8_t *)(m->blob + offs[b + 7]);
        m->blocks[l].proj_s = (float  *)(m->blob + offs[b + 8]);
        m->blocks[l].proj_b = (float  *)(m->blob + offs[b + 9]);
        m->blocks[l].fc_w   = (int8_t *)(m->blob + offs[b + 10]);
        m->blocks[l].fc_s   = (float  *)(m->blob + offs[b + 11]);
        m->blocks[l].fc_b   = (float  *)(m->blob + offs[b + 12]);
        m->blocks[l].out_w  = (int8_t *)(m->blob + offs[b + 13]);
        m->blocks[l].out_s  = (float  *)(m->blob + offs[b + 14]);
        m->blocks[l].out_b  = (float  *)(m->blob + offs[b + 15]);
    }
    (*env)->ReleaseIntArrayElements(env, jOffsets, offs, JNI_ABORT);

    size_t kv_sz = (size_t)nLayer * maxCtx * nEmbd * sizeof(float);
    m->k_cache  = (float *)calloc(1, kv_sz);
    m->v_cache  = (float *)calloc(1, kv_sz);
    m->x        = (float *)calloc((size_t)nEmbd, sizeof(float));
    m->norm     = (float *)calloc((size_t)nEmbd, sizeof(float));
    m->qkv      = (float *)calloc((size_t)(nEmbd * 3), sizeof(float));
    m->attn_out = (float *)calloc((size_t)nEmbd, sizeof(float));
    m->proj_out = (float *)calloc((size_t)nEmbd, sizeof(float));
    m->ffn_mid  = (float *)calloc((size_t)m->ffn_dim, sizeof(float));
    m->ffn_out  = (float *)calloc((size_t)nEmbd, sizeof(float));
    m->logits   = (float *)calloc((size_t)vocab, sizeof(float));
    m->xq       = (int8_t *)calloc((size_t)m->ffn_dim, 1);

    if (!m->blocks || !m->k_cache || !m->v_cache || !m->x || !m->logits || !m->xq) {
        free_handle(m);
        return 0;
    }
    return (jlong)(uintptr_t)m;
}

static void JNICALL
lm_destroy(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env; (void)clazz;
    free_handle((LmHandle *)(uintptr_t)handle);
}

static jboolean JNICALL
lm_has_neon(JNIEnv *env, jclass clazz) {
    (void)env; (void)clazz;
    return HAS_NEON ? JNI_TRUE : JNI_FALSE;
}

static jdoubleArray JNICALL
lm_score_batch(
        JNIEnv *env, jclass clazz, jlong handle,
        jintArray jCtx, jintArray jFlat, jintArray jCandOffs, jlong budgetMs) {
    (void)clazz;
    LmHandle *m = (LmHandle *)(uintptr_t)handle;
    if (!m) return NULL;

    int ctx_len = (*env)->GetArrayLength(env, jCtx);
    int n_cands = (*env)->GetArrayLength(env, jCandOffs) - 1;
    if (n_cands <= 0) return NULL;

    jint *ctx = (*env)->GetIntArrayElements(env, jCtx, NULL);
    jint *flat = (*env)->GetIntArrayElements(env, jFlat, NULL);
    jint *coffs = (*env)->GetIntArrayElements(env, jCandOffs, NULL);

    int64_t deadline = budgetMs > 0 ? (now_ns() + (int64_t)budgetMs * 1000000LL) : 0;

    int pos = 0;
    int aborted = !step_hidden(m, BOS_ID, pos++, deadline);
    for (int i = 0; !aborted && i < ctx_len && pos < m->max_ctx; i++) {
        int tid = ctx[i];
        if (tid < 0 || tid >= m->vocab) tid = 1;
        if (!step_hidden(m, tid, pos++, deadline)) { aborted = 1; break; }
    }

    jdoubleArray jOut = NULL;
    if (!aborted) {
        TrieArena arena = {0};
        int root = trie_new_node(&arena, -1);
        int max_cand = m->max_ctx - pos;
        for (int idx = 0; idx < n_cands; idx++) {
            int s = coffs[idx], e = coffs[idx + 1];
            int lim = e - s;
            if (lim > max_cand) lim = max_cand;
            int cur = root;
            for (int i = 0; i < lim; i++) {
                int tid = flat[s + i];
                if (tid < 0 || tid >= m->vocab) tid = 1;
                cur = trie_get_or_add(&arena, cur, tid);
            }
            trie_add_cand(&arena, cur, idx);
        }

        double *scores = (double *)malloc((size_t)n_cands * sizeof(double));
        for (int i = 0; i < n_cands; i++) scores[i] = NAN;
        int ok = dfs_score(m, &arena, root, pos, 0.0, scores, deadline);
        if (ok) {
            jOut = (*env)->NewDoubleArray(env, n_cands);
            if (jOut) (*env)->SetDoubleArrayRegion(env, jOut, 0, n_cands, scores);
        }
        free(scores);
        free(arena.nodes);
        free(arena.links);
    }

    (*env)->ReleaseIntArrayElements(env, jCtx, ctx, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, jFlat, flat, JNI_ABORT);
    (*env)->ReleaseIntArrayElements(env, jCandOffs, coffs, JNI_ABORT);
    return jOut;
}

#include "menc_seal.h"

#ifndef MINIIME_CERT_MASK
#define MINIIME_CERT_MASK 0x5Au
#endif

/*
 * Optimized native APK release anti-repackaging check:
 *   - Debug / Fork / JVM builds (MINIIME_CERT_BYTES undefined): returns JNI_TRUE.
 *   - Release builds (MINIIME_CERT_BYTES defined by build_apk.sh from RELEASE_KEYSTORE):
 *       * Definite package-name mismatch -> JNI_FALSE (stopSelf).
 *       * At least 1 signing cert read and NONE matches release cert -> JNI_FALSE (stopSelf).
 *       * Rare ROM/multi-app sandbox PackageManager API exception (0 certs readable) -> JNI_TRUE
 *         so typing is never false-killed (MENC-Seal v2 still fails closed on proprietary assets).
 */
static jboolean JNICALL
lm_verify_app(JNIEnv *env, jclass clazz, jobject context) {
    (void)clazz;
#ifndef MINIIME_CERT_BYTES
    (void)env; (void)context;
    return JNI_TRUE;
#else
    static const uint8_t expected_cert[32] = { MINIIME_CERT_BYTES };
#ifdef MINIIME_PKG_PRO
    static const uint8_t pkg_enc[] = {
        MENC_E('c',0,0x37), MENC_E('o',1,0x37), MENC_E('m',2,0x37), MENC_E('.',3,0x37),
        MENC_E('m',4,0x37), MENC_E('i',5,0x37), MENC_E('n',6,0x37), MENC_E('i',7,0x37),
        MENC_E('m',8,0x37), MENC_E('e',9,0x37), MENC_E('.',10,0x37), MENC_E('i',11,0x37),
        MENC_E('m',12,0x37), MENC_E('e',13,0x37), MENC_E('.',14,0x37), MENC_E('p',15,0x37),
        MENC_E('r',16,0x37), MENC_E('o',17,0x37)
    };
#else
    static const uint8_t pkg_enc[] = {
        MENC_E('c',0,0x37), MENC_E('o',1,0x37), MENC_E('m',2,0x37), MENC_E('.',3,0x37),
        MENC_E('m',4,0x37), MENC_E('i',5,0x37), MENC_E('n',6,0x37), MENC_E('i',7,0x37),
        MENC_E('m',8,0x37), MENC_E('e',9,0x37), MENC_E('.',10,0x37), MENC_E('i',11,0x37),
        MENC_E('m',12,0x37), MENC_E('e',13,0x37)
    };
#endif
    char expected_pkg[sizeof(pkg_enc) + 1];
    menc_unmask_str(expected_pkg, pkg_enc, sizeof(pkg_enc), 0x37);

    int matched = 0;
    int status = menc_jni_read_certs(
            env, context, expected_pkg,
            expected_cert, (uint8_t)MINIIME_CERT_MASK,
            NULL, &matched);
    menc_bzero(expected_pkg, sizeof(expected_pkg));

    if (status == MENC_CERT_PKG_MISMATCH) return JNI_FALSE;
    if (status == MENC_CERT_OK) return matched ? JNI_TRUE : JNI_FALSE;
    /* MENC_CERT_API_ERROR: avoid false-killing IME on exotic ROMs/sandboxes */
    return JNI_TRUE;
#endif
}

__attribute__((visibility("default")))
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    static const uint8_t cls_enc[] = {
        MENC_E('c',0,0x53), MENC_E('o',1,0x53), MENC_E('m',2,0x53), MENC_E('/',3,0x53),
        MENC_E('m',4,0x53), MENC_E('i',5,0x53), MENC_E('n',6,0x53), MENC_E('i',7,0x53),
        MENC_E('m',8,0x53), MENC_E('e',9,0x53), MENC_E('/',10,0x53), MENC_E('i',11,0x53),
        MENC_E('m',12,0x53), MENC_E('e',13,0x53), MENC_E('/',14,0x53), MENC_E('N',15,0x53),
        MENC_E('e',16,0x53), MENC_E('u',17,0x53), MENC_E('r',18,0x53), MENC_E('a',19,0x53),
        MENC_E('l',20,0x53), MENC_E('R',21,0x53), MENC_E('e',22,0x53), MENC_E('r',23,0x53),
        MENC_E('a',24,0x53), MENC_E('n',25,0x53), MENC_E('k',26,0x53), MENC_E('e',27,0x53),
        MENC_E('r',28,0x53)
    };
    char cls_name[sizeof(cls_enc) + 1];
    menc_unmask_str(cls_name, cls_enc, sizeof(cls_enc), 0x53);

    jclass cls = (*env)->FindClass(env, cls_name);
    menc_bzero(cls_name, sizeof(cls_name));
    if (!cls) return JNI_ERR;

    static const JNINativeMethod methods[] = {
        { "nativeCreate", "([BIIIIIII[I)J", (void *)lm_create },
        { "nativeDestroy", "(J)V", (void *)lm_destroy },
        { "nativeHasNeon", "()Z", (void *)lm_has_neon },
        { "nativeScoreBatch", "(J[I[I[IJ)[D", (void *)lm_score_batch },
        { "nativeVerifyApp", "(Ljava/lang/Object;)Z", (void *)lm_verify_app },
        { "nativeMencOpen", "(Ljava/lang/Object;[BLjava/lang/String;)J", (void *)lm_menc_open },
        { "nativeMencDecryptChunk", "(JI[BI[BZ)I", (void *)lm_menc_decrypt_chunk },
        { "nativeMencClose", "(J)V", (void *)lm_menc_close }
    };
    if ((*env)->RegisterNatives(env, cls, methods, (jint)(sizeof(methods) / sizeof(methods[0]))) != JNI_OK) {
        return JNI_ERR;
    }
#ifdef MINIIME_HOST_TEST
    static const JNINativeMethod host_methods[] = {
        { "nativeHostSetTestEnv", "([BLjava/lang/String;)V", (void *)lm_host_set_test_env },
        { "nativeHostSelftestCrypto", "()I", (void *)lm_host_selftest_crypto }
    };
    if ((*env)->RegisterNatives(env, cls, host_methods, (jint)(sizeof(host_methods) / sizeof(host_methods[0]))) != JNI_OK) {
        return JNI_ERR;
    }
#endif
    return JNI_VERSION_1_6;
}
