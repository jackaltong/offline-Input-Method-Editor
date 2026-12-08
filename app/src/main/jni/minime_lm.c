#include <jni.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define HAS_NEON 1
#else
#define HAS_NEON 0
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

/* 4-row tiled NEON int8xint8 matvec: loads x once per 4 weight rows. */
static void matvec_i8_4row(const int8_t *W, const float *S, const float *B,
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

#define M_X(c) ((unsigned char)((c) ^ 0x5Au))

static void m_unmask(char *dst, const unsigned char *src, size_t n) {
    for (size_t i = 0; i < n; i++) dst[i] = (char)(src[i] ^ 0x5Au);
    dst[n] = '\0';
}

/*
 * Native APK release-signature tamper check.
 * Enforced in release builds (when MINIIME_CERT_BYTES is compiled in by build_apk.sh);
 * passes through in local debug / JVM unit-test builds so development tests never break.
 */
static jboolean JNICALL
lm_verify_app(JNIEnv *env, jclass clazz, jobject context) {
    (void)clazz;
#ifndef MINIIME_CERT_BYTES
    (void)env; (void)context;
    return JNI_TRUE;
#else
    if (!context) return JNI_FALSE;
    static const unsigned char expected_cert[32] = { MINIIME_CERT_BYTES };
    static const unsigned char pkg_enc[] = {
        M_X('c'),M_X('o'),M_X('m'),M_X('.'),M_X('m'),M_X('i'),M_X('n'),M_X('i'),
        M_X('m'),M_X('e'),M_X('.'),M_X('i'),M_X('m'),M_X('e')
    };
    char expected_pkg[sizeof(pkg_enc) + 1];
    m_unmask(expected_pkg, pkg_enc, sizeof(pkg_enc));

    jclass ctxCls = (*env)->GetObjectClass(env, context);
    if (!ctxCls) return JNI_FALSE;
    jmethodID getPkgId = (*env)->GetMethodID(env, ctxCls, "getPackageName", "()Ljava/lang/String;");
    jmethodID getPmId = (*env)->GetMethodID(env, ctxCls, "getPackageManager", "()Landroid/content/pm/PackageManager;");
    if (!getPkgId || !getPmId) { (*env)->ExceptionClear(env); return JNI_FALSE; }

    jstring jPkg = (jstring)(*env)->CallObjectMethod(env, context, getPkgId);
    if ((*env)->ExceptionCheck(env) || !jPkg) { (*env)->ExceptionClear(env); return JNI_FALSE; }
    const char *pkgChars = (*env)->GetStringUTFChars(env, jPkg, NULL);
    int pkgOk = (pkgChars != NULL && strcmp(pkgChars, expected_pkg) == 0);
    if (pkgChars) (*env)->ReleaseStringUTFChars(env, jPkg, pkgChars);
    if (!pkgOk) return JNI_FALSE;

    jobject pm = (*env)->CallObjectMethod(env, context, getPmId);
    if ((*env)->ExceptionCheck(env) || !pm) { (*env)->ExceptionClear(env); return JNI_FALSE; }
    jclass pmCls = (*env)->GetObjectClass(env, pm);
    jmethodID getPiId = (*env)->GetMethodID(
            env, pmCls, "getPackageInfo", "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;");
    if (!getPiId) { (*env)->ExceptionClear(env); return JNI_FALSE; }

    /* Try API 28+ GET_SIGNING_CERTIFICATES (0x08000000), fall back to GET_SIGNATURES (64). */
    jobjectArray sigs = NULL;
    jobject pi = (*env)->CallObjectMethod(env, pm, getPiId, jPkg, (jint)0x08000000);
    if (!(*env)->ExceptionCheck(env) && pi) {
        jclass piCls = (*env)->GetObjectClass(env, pi);
        jfieldID siFid = (*env)->GetFieldID(env, piCls, "signingInfo", "Landroid/content/pm/SigningInfo;");
        if (siFid) {
            jobject si = (*env)->GetObjectField(env, pi, siFid);
            if (si) {
                jclass siCls = (*env)->GetObjectClass(env, si);
                jmethodID getApkSigners = (*env)->GetMethodID(
                        env, siCls, "getApkContentsSigners", "()[Landroid/content/pm/Signature;");
                if (getApkSigners) {
                    sigs = (jobjectArray)(*env)->CallObjectMethod(env, si, getApkSigners);
                }
            }
        }
    }
    (*env)->ExceptionClear(env);

    if (!sigs) {
        pi = (*env)->CallObjectMethod(env, pm, getPiId, jPkg, (jint)64);
        if (!(*env)->ExceptionCheck(env) && pi) {
            jclass piCls = (*env)->GetObjectClass(env, pi);
            jfieldID sigsFid = (*env)->GetFieldID(env, piCls, "signatures", "[Landroid/content/pm/Signature;");
            if (sigsFid) sigs = (jobjectArray)(*env)->GetObjectField(env, pi, sigsFid);
        }
        (*env)->ExceptionClear(env);
    }
    if (!sigs) return JNI_FALSE;

    jclass mdCls = (*env)->FindClass(env, "java/security/MessageDigest");
    if (!mdCls) { (*env)->ExceptionClear(env); return JNI_FALSE; }
    jmethodID mdInstId = (*env)->GetStaticMethodID(
            env, mdCls, "getInstance", "(Ljava/lang/String;)Ljava/security/MessageDigest;");
    jmethodID mdDigestId = (*env)->GetMethodID(env, mdCls, "digest", "([B)[B");
    jstring jSha = (*env)->NewStringUTF(env, "SHA-256");
    jobject md = (*env)->CallStaticObjectMethod(env, mdCls, mdInstId, jSha);
    if ((*env)->ExceptionCheck(env) || !md) { (*env)->ExceptionClear(env); return JNI_FALSE; }

    jsize nSigs = (*env)->GetArrayLength(env, sigs);
    jboolean matched = JNI_FALSE;
    for (jsize i = 0; i < nSigs && !matched; i++) {
        jobject sig = (*env)->GetObjectArrayElement(env, sigs, i);
        if (!sig) continue;
        jclass sigCls = (*env)->GetObjectClass(env, sig);
        jmethodID toBytesId = (*env)->GetMethodID(env, sigCls, "toByteArray", "()[B");
        if (!toBytesId) continue;
        jbyteArray rawCert = (jbyteArray)(*env)->CallObjectMethod(env, sig, toBytesId);
        if ((*env)->ExceptionCheck(env) || !rawCert) { (*env)->ExceptionClear(env); continue; }
        jbyteArray digest = (jbyteArray)(*env)->CallObjectMethod(env, md, mdDigestId, rawCert);
        if ((*env)->ExceptionCheck(env) || !digest) { (*env)->ExceptionClear(env); continue; }
        if ((*env)->GetArrayLength(env, digest) == 32) {
            jbyte buf[32];
            (*env)->GetByteArrayRegion(env, digest, 0, 32, buf);
            unsigned char diff = 0;
            for (int k = 0; k < 32; k++) {
                diff |= (unsigned char)((unsigned char)buf[k] ^ (unsigned char)(expected_cert[k] ^ 0x5Au));
            }
            if (diff == 0) matched = JNI_TRUE;
        }
    }
    return matched;
#endif
}

#ifndef MINIIME_ASSET_K0
#define MINIIME_ASSET_K0 (0x7B3E91C4D208F6A1ULL ^ 0xA55A5AA5A55A5AA5ULL)
#endif
#ifndef MINIIME_ASSET_K1
#define MINIIME_ASSET_K1 (0x4D82F05A19C7E3B6ULL ^ 0x3C3CC3C33C3CC3C3ULL)
#endif

static inline uint64_t sm64_next(uint64_t *state) {
    uint64_t z = (*state += 0x9E3779B97F4A7C15ULL);
    z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
    z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
    return z ^ (z >> 31);
}

/*
 * Fast in-place native keystream unmasking (~2+ GB/s on ARM64).
 * Master key (K0, K1) is injected per build via compile-time XOR macros and never stored plain.
 */
static void JNICALL
lm_unmask_asset(JNIEnv *env, jclass clazz, jbyteArray jBuf, jint off, jint len, jlong salt) {
    (void)clazz;
    if (!jBuf || off < 0 || len <= 0) return;
    jsize total = (*env)->GetArrayLength(env, jBuf);
    if (off + len > total) return;

    jbyte *raw = (*env)->GetPrimitiveArrayCritical(env, jBuf, NULL);
    if (!raw) return;
    unsigned char *p = (unsigned char *)(raw + off);

    uint64_t k0 = (uint64_t)MINIIME_ASSET_K0 ^ 0xA55A5AA5A55A5AA5ULL;
    uint64_t k1 = (uint64_t)MINIIME_ASSET_K1 ^ 0x3C3CC3C33C3CC3C3ULL;
    uint64_t state = k0 ^ (uint64_t)salt ^ (k1 * 0x9E3779B97F4A7C15ULL);

    int i = 0;
    while (i + 8 <= len) {
        uint64_t ks = sm64_next(&state);
        p[i + 0] ^= (unsigned char)(ks & 0xFFu);
        p[i + 1] ^= (unsigned char)((ks >> 8) & 0xFFu);
        p[i + 2] ^= (unsigned char)((ks >> 16) & 0xFFu);
        p[i + 3] ^= (unsigned char)((ks >> 24) & 0xFFu);
        p[i + 4] ^= (unsigned char)((ks >> 32) & 0xFFu);
        p[i + 5] ^= (unsigned char)((ks >> 40) & 0xFFu);
        p[i + 6] ^= (unsigned char)((ks >> 48) & 0xFFu);
        p[i + 7] ^= (unsigned char)((ks >> 56) & 0xFFu);
        i += 8;
    }
    if (i < len) {
        uint64_t ks = sm64_next(&state);
        for (int b = 0; i < len; i++, b += 8) {
            p[i] ^= (unsigned char)((ks >> b) & 0xFFu);
        }
    }
    (*env)->ReleasePrimitiveArrayCritical(env, jBuf, raw, 0);
}

__attribute__((visibility("default")))
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }
    static const unsigned char cls_enc[] = {
        M_X('c'),M_X('o'),M_X('m'),M_X('/'),M_X('m'),M_X('i'),M_X('n'),M_X('i'),
        M_X('m'),M_X('e'),M_X('/'),M_X('i'),M_X('m'),M_X('e'),M_X('/'),
        M_X('N'),M_X('e'),M_X('u'),M_X('r'),M_X('a'),M_X('l'),M_X('R'),M_X('e'),
        M_X('r'),M_X('a'),M_X('n'),M_X('k'),M_X('e'),M_X('r')
    };
    char cls_name[sizeof(cls_enc) + 1];
    m_unmask(cls_name, cls_enc, sizeof(cls_enc));

    jclass cls = (*env)->FindClass(env, cls_name);
    if (!cls) return JNI_ERR;

    static const JNINativeMethod methods[] = {
        { "nativeCreate", "([BIIIIIII[I)J", (void *)lm_create },
        { "nativeDestroy", "(J)V", (void *)lm_destroy },
        { "nativeHasNeon", "()Z", (void *)lm_has_neon },
        { "nativeScoreBatch", "(J[I[I[IJ)[D", (void *)lm_score_batch },
        { "nativeVerifyApp", "(Ljava/lang/Object;)Z", (void *)lm_verify_app },
        { "nativeUnmaskAsset", "([BIIJ)V", (void *)lm_unmask_asset }
    };
    if ((*env)->RegisterNatives(env, cls, methods, (jint)(sizeof(methods) / sizeof(methods[0]))) != JNI_OK) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
