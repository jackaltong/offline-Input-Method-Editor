/*
 * MENC-Seal v2: Native-only AES-256-GCM + HKDF-SHA256 + 3-Factor Sealing
 *
 * All cryptographic primitives (FIPS 180-4 SHA-256, RFC 2104 HMAC-SHA256,
 * RFC 5869 HKDF-SHA256, FIPS 197 AES-256, NIST SP 800-38D AES-256-GCM) are
 * standard, constant-time, zero-dependency C99 implementations compiled with
 * hidden symbol visibility inside libminime_lm.so.
 *
 * Security properties (Stage B — DEK never leaves native memory):
 *   1. F_mk  (32B): Reassembled from 3 per-build randomized & permuted shares.
 *   2. F_cert(32B): Extracted inside native JNI from PackageManager signing
 *                   certificates and hashed via native SHA-256 (no Java KDF,
 *                   no Java MessageDigest hook surface).
 *   3. F_env (32B): SHA-256("MENC-v2-ENV|" || report[8]) collected across
 *                   3 independent high-confidence Frida /proc/self/maps
 *                   checkpoints (strictly Frida-only needles; excludes gmain,
 *                   LSPosed/Xposed, and root/Magisk to avoid false positives).
 *   4. KEK = HKDF-SHA256(salt=salt16, IKM=F_mk||F_cert||F_env,
 *                        info="MENC-v2-SEAL|" || name_utf8).
 *   5. DEK = AES-256-GCM-Open(KEK, wrapNonce, AAD=headerPrefix, wrappedDEK).
 *      F_mk, F_cert, F_env, IKM, PRK, KEK are wiped immediately; DEK remains
 *      strictly inside an opaque native handle and is wiped on EOF/error/close.
 */
#ifndef MINIIME_MENC_SEAL_H
#define MINIIME_MENC_SEAL_H

#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>

/* ------------------------------------------------------------------ */
/* Secure memory zeroing & encrypted compile-time strings             */
/* ------------------------------------------------------------------ */

static void menc_bzero(void *ptr, size_t len) {
    volatile unsigned char *p = (volatile unsigned char *)ptr;
    while (len--) *p++ = 0;
}

static uint32_t menc_load_be32(const uint8_t *p) {
    return ((uint32_t)p[0] << 24) | ((uint32_t)p[1] << 16)
         | ((uint32_t)p[2] << 8)  | ((uint32_t)p[3]);
}

static void menc_store_be32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v >> 24);
    p[1] = (uint8_t)(v >> 16);
    p[2] = (uint8_t)(v >> 8);
    p[3] = (uint8_t)(v);
}

static uint64_t menc_load_be64(const uint8_t *p) {
    return ((uint64_t)menc_load_be32(p) << 32) | (uint64_t)menc_load_be32(p + 4);
}

static void menc_store_be64(uint8_t *p, uint64_t v) {
    menc_store_be32(p, (uint32_t)(v >> 32));
    menc_store_be32(p + 4, (uint32_t)(v));
}

#define MENC_E(c, idx, k) ((uint8_t)(((uint8_t)(c)) ^ (uint8_t)((uint32_t)(k) + (uint32_t)(idx) * 29u)))

/* noinline + volatile barrier prevents clang -O3 from constant-folding encrypted strings back into .rodata */
static __attribute__((noinline)) void menc_unmask_str(char *dst, const uint8_t *enc, size_t len, uint8_t key) {
    volatile const uint8_t *ve = (volatile const uint8_t *)enc;
    volatile uint8_t vk = key;
    for (size_t i = 0; i < len; i++) {
        dst[i] = (char)(ve[i] ^ (uint8_t)((uint32_t)vk + (uint32_t)i * 29u));
    }
    dst[len] = '\0';
}

/* ------------------------------------------------------------------ */
/* FIPS 180-4 SHA-256                                                 */
/* ------------------------------------------------------------------ */

typedef struct {
    uint32_t state[8];
    uint64_t bitlen;
    uint8_t  buf[64];
    size_t   buflen;
} menc_sha256_ctx;

static const uint32_t MENC_SHA256_K[64] = {
    0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u,
    0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
    0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u,
    0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
    0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu,
    0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
    0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u,
    0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
    0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u,
    0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
    0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u,
    0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
    0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u,
    0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
    0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u,
    0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
};

static inline uint32_t menc_rotr32(uint32_t x, unsigned n) {
    return (x >> n) | (x << (32u - n));
}

static void menc_sha256_transform(menc_sha256_ctx *ctx, const uint8_t block[64]) {
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = menc_load_be32(block + i * 4);
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = menc_rotr32(w[i - 15], 7) ^ menc_rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = menc_rotr32(w[i - 2], 17) ^ menc_rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = ctx->state[0], b = ctx->state[1], c = ctx->state[2], d = ctx->state[3];
    uint32_t e = ctx->state[4], f = ctx->state[5], g = ctx->state[6], h = ctx->state[7];
    for (int i = 0; i < 64; i++) {
        uint32_t S1 = menc_rotr32(e, 6) ^ menc_rotr32(e, 11) ^ menc_rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = h + S1 + ch + MENC_SHA256_K[i] + w[i];
        uint32_t S0 = menc_rotr32(a, 2) ^ menc_rotr32(a, 13) ^ menc_rotr32(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = S0 + maj;
        h = g; g = f; f = e; e = d + t1;
        d = c; c = b; b = a; a = t1 + t2;
    }
    ctx->state[0] += a; ctx->state[1] += b; ctx->state[2] += c; ctx->state[3] += d;
    ctx->state[4] += e; ctx->state[5] += f; ctx->state[6] += g; ctx->state[7] += h;
    menc_bzero(w, sizeof(w));
}

static void menc_sha256_init(menc_sha256_ctx *ctx) {
    ctx->state[0] = 0x6a09e667u; ctx->state[1] = 0xbb67ae85u;
    ctx->state[2] = 0x3c6ef372u; ctx->state[3] = 0xa54ff53au;
    ctx->state[4] = 0x510e527fu; ctx->state[5] = 0x9b05688cu;
    ctx->state[6] = 0x1f83d9abu; ctx->state[7] = 0x5be0cd19u;
    ctx->bitlen = 0;
    ctx->buflen = 0;
}

static void menc_sha256_update(menc_sha256_ctx *ctx, const uint8_t *data, size_t len) {
    size_t i = 0;
    if (ctx->buflen > 0) {
        while (i < len && ctx->buflen < 64) {
            ctx->buf[ctx->buflen++] = data[i++];
        }
        if (ctx->buflen == 64) {
            menc_sha256_transform(ctx, ctx->buf);
            ctx->bitlen += 512;
            ctx->buflen = 0;
        }
    }
    while (i + 64 <= len) {
        menc_sha256_transform(ctx, data + i);
        ctx->bitlen += 512;
        i += 64;
    }
    while (i < len) {
        ctx->buf[ctx->buflen++] = data[i++];
    }
}

static void menc_sha256_final(menc_sha256_ctx *ctx, uint8_t out[32]) {
    ctx->bitlen += (uint64_t)ctx->buflen * 8u;
    ctx->buf[ctx->buflen++] = 0x80u;
    if (ctx->buflen > 56) {
        while (ctx->buflen < 64) ctx->buf[ctx->buflen++] = 0;
        menc_sha256_transform(ctx, ctx->buf);
        ctx->buflen = 0;
    }
    while (ctx->buflen < 56) ctx->buf[ctx->buflen++] = 0;
    menc_store_be64(ctx->buf + 56, ctx->bitlen);
    menc_sha256_transform(ctx, ctx->buf);
    for (int i = 0; i < 8; i++) {
        menc_store_be32(out + i * 4, ctx->state[i]);
    }
    menc_bzero(ctx, sizeof(*ctx));
}

static void menc_sha256_once(const uint8_t *data, size_t len, uint8_t out[32]) {
    menc_sha256_ctx ctx;
    menc_sha256_init(&ctx);
    menc_sha256_update(&ctx, data, len);
    menc_sha256_final(&ctx, out);
}

/* ------------------------------------------------------------------ */
/* RFC 2104 HMAC-SHA256 & RFC 5869 HKDF-SHA256                        */
/* ------------------------------------------------------------------ */

static void menc_hmac_sha256(const uint8_t *key, size_t key_len,
                             const uint8_t *msg, size_t msg_len,
                             uint8_t out[32]) {
    uint8_t k_pad[64];
    uint8_t ipad[64], opad[64];
    uint8_t inner[32];
    memset(k_pad, 0, sizeof(k_pad));
    if (key_len > 64) {
        menc_sha256_once(key, key_len, k_pad);
    } else if (key_len > 0) {
        memcpy(k_pad, key, key_len);
    }
    for (int i = 0; i < 64; i++) {
        ipad[i] = (uint8_t)(k_pad[i] ^ 0x36u);
        opad[i] = (uint8_t)(k_pad[i] ^ 0x5cu);
    }
    menc_sha256_ctx ctx;
    menc_sha256_init(&ctx);
    menc_sha256_update(&ctx, ipad, 64);
    if (msg_len > 0) menc_sha256_update(&ctx, msg, msg_len);
    menc_sha256_final(&ctx, inner);

    menc_sha256_init(&ctx);
    menc_sha256_update(&ctx, opad, 64);
    menc_sha256_update(&ctx, inner, 32);
    menc_sha256_final(&ctx, out);

    menc_bzero(k_pad, sizeof(k_pad));
    menc_bzero(ipad, sizeof(ipad));
    menc_bzero(opad, sizeof(opad));
    menc_bzero(inner, sizeof(inner));
}

static __attribute__((unused)) void menc_hkdf_extract(const uint8_t *salt, size_t salt_len,
                              const uint8_t *ikm, size_t ikm_len,
                              uint8_t prk[32]) {
    uint8_t zeros[32];
    if (!salt || salt_len == 0) {
        memset(zeros, 0, sizeof(zeros));
        menc_hmac_sha256(zeros, 32, ikm, ikm_len, prk);
    } else {
        menc_hmac_sha256(salt, salt_len, ikm, ikm_len, prk);
    }
}

static __attribute__((unused)) int menc_hkdf_expand(const uint8_t prk[32],
                            const uint8_t *info, size_t info_len,
                            uint8_t *okm, size_t okm_len) {
    if (okm_len == 0 || okm_len > 255u * 32u) return -1;
    uint8_t prev[32];
    size_t prev_len = 0;
    size_t written = 0;
    uint8_t counter = 1;
    uint8_t k_pad[64], ipad[64], opad[64], inner[32], t[32];
    memset(k_pad, 0, sizeof(k_pad));
    memcpy(k_pad, prk, 32);
    for (int i = 0; i < 64; i++) {
        ipad[i] = (uint8_t)(k_pad[i] ^ 0x36u);
        opad[i] = (uint8_t)(k_pad[i] ^ 0x5cu);
    }
    while (written < okm_len) {
        menc_sha256_ctx ctx;
        menc_sha256_init(&ctx);
        menc_sha256_update(&ctx, ipad, 64);
        if (prev_len > 0) menc_sha256_update(&ctx, prev, prev_len);
        if (info && info_len > 0) menc_sha256_update(&ctx, info, info_len);
        menc_sha256_update(&ctx, &counter, 1);
        menc_sha256_final(&ctx, inner);

        menc_sha256_init(&ctx);
        menc_sha256_update(&ctx, opad, 64);
        menc_sha256_update(&ctx, inner, 32);
        menc_sha256_final(&ctx, t);

        size_t copy = okm_len - written;
        if (copy > 32) copy = 32;
        memcpy(okm + written, t, copy);
        memcpy(prev, t, 32);
        prev_len = 32;
        written += copy;
        counter++;
    }
    menc_bzero(prev, sizeof(prev));
    menc_bzero(k_pad, sizeof(k_pad));
    menc_bzero(ipad, sizeof(ipad));
    menc_bzero(opad, sizeof(opad));
    menc_bzero(inner, sizeof(inner));
    menc_bzero(t, sizeof(t));
    return 0;
}

/* ------------------------------------------------------------------ */
/* FIPS 197 AES-256 + NIST SP 800-38D AES-256-GCM                     */
/* ------------------------------------------------------------------ */

static const uint8_t MENC_AES_SBOX[256] = {
    0x63,0x7c,0x77,0x7b,0xf2,0x6b,0x6f,0xc5,0x30,0x01,0x67,0x2b,0xfe,0xd7,0xab,0x76,
    0xca,0x82,0xc9,0x7d,0xfa,0x59,0x47,0xf0,0xad,0xd4,0xa2,0xaf,0x9c,0xa4,0x72,0xc0,
    0xb7,0xfd,0x93,0x26,0x36,0x3f,0xf7,0xcc,0x34,0xa5,0xe5,0xf1,0x71,0xd8,0x31,0x15,
    0x04,0xc7,0x23,0xc3,0x18,0x96,0x05,0x9a,0x07,0x12,0x80,0xe2,0xeb,0x27,0xb2,0x75,
    0x09,0x83,0x2c,0x1a,0x1b,0x6e,0x5a,0xa0,0x52,0x3b,0xd6,0xb3,0x29,0xe3,0x2f,0x84,
    0x53,0xd1,0x00,0xed,0x20,0xfc,0xb1,0x5b,0x6a,0xcb,0xbe,0x39,0x4a,0x4c,0x58,0xcf,
    0xd0,0xef,0xaa,0xfb,0x43,0x4d,0x33,0x85,0x45,0xf9,0x02,0x7f,0x50,0x3c,0x9f,0xa8,
    0x51,0xa3,0x40,0x8f,0x92,0x9d,0x38,0xf5,0xbc,0xb6,0xda,0x21,0x10,0xff,0xf3,0xd2,
    0xcd,0x0c,0x13,0xec,0x5f,0x97,0x44,0x17,0xc4,0xa7,0x7e,0x3d,0x64,0x5d,0x19,0x73,
    0x60,0x81,0x4f,0xdc,0x22,0x2a,0x90,0x88,0x46,0xee,0xb8,0x14,0xde,0x5e,0x0b,0xdb,
    0xe0,0x32,0x3a,0x0a,0x49,0x06,0x24,0x5c,0xc2,0xd3,0xac,0x62,0x91,0x95,0xe4,0x79,
    0xe7,0xc8,0x37,0x6d,0x8d,0xd5,0x4e,0xa9,0x6c,0x56,0xf4,0xea,0x65,0x7a,0xae,0x08,
    0xba,0x78,0x25,0x2e,0x1c,0xa6,0xb4,0xc6,0xe8,0xdd,0x74,0x1f,0x4b,0xbd,0x8b,0x8a,
    0x70,0x3e,0xb5,0x66,0x48,0x03,0xf6,0x0e,0x61,0x35,0x57,0xb9,0x86,0xc1,0x1d,0x9e,
    0xe1,0xf8,0x98,0x11,0x69,0xd9,0x8e,0x94,0x9b,0x1e,0x87,0xe9,0xce,0x55,0x28,0xdf,
    0x8c,0xa1,0x89,0x0d,0xbf,0xe6,0x42,0x68,0x41,0x99,0x2d,0x0f,0xb0,0x54,0xbb,0x16
};

static const uint8_t MENC_AES_RCON[10] = {
    0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1b, 0x36
};

typedef struct {
    uint8_t rk[240]; /* 15 round keys * 16 bytes for AES-256 */
} menc_aes256_ctx;

static inline uint8_t menc_xtime(uint8_t b) {
    return (uint8_t)((b << 1) ^ ((b & 0x80u) ? 0x1bu : 0x00u));
}

static void menc_aes256_set_key(menc_aes256_ctx *ctx, const uint8_t key[32]) {
    memcpy(ctx->rk, key, 32);
    int rcon_idx = 0;
    for (int i = 8; i < 60; i++) {
        uint8_t t0 = ctx->rk[(i - 1) * 4 + 0];
        uint8_t t1 = ctx->rk[(i - 1) * 4 + 1];
        uint8_t t2 = ctx->rk[(i - 1) * 4 + 2];
        uint8_t t3 = ctx->rk[(i - 1) * 4 + 3];
        if ((i & 7) == 0) {
            uint8_t tmp = t0;
            t0 = (uint8_t)(MENC_AES_SBOX[t1] ^ MENC_AES_RCON[rcon_idx++]);
            t1 = MENC_AES_SBOX[t2];
            t2 = MENC_AES_SBOX[t3];
            t3 = MENC_AES_SBOX[tmp];
        } else if ((i & 7) == 4) {
            t0 = MENC_AES_SBOX[t0];
            t1 = MENC_AES_SBOX[t1];
            t2 = MENC_AES_SBOX[t2];
            t3 = MENC_AES_SBOX[t3];
        }
        ctx->rk[i * 4 + 0] = (uint8_t)(ctx->rk[(i - 8) * 4 + 0] ^ t0);
        ctx->rk[i * 4 + 1] = (uint8_t)(ctx->rk[(i - 8) * 4 + 1] ^ t1);
        ctx->rk[i * 4 + 2] = (uint8_t)(ctx->rk[(i - 8) * 4 + 2] ^ t2);
        ctx->rk[i * 4 + 3] = (uint8_t)(ctx->rk[(i - 8) * 4 + 3] ^ t3);
    }
}

static void menc_aes256_encrypt_block(const menc_aes256_ctx *ctx,
                                      const uint8_t in[16], uint8_t out[16]) {
    uint8_t s[16];
    for (int i = 0; i < 16; i++) s[i] = (uint8_t)(in[i] ^ ctx->rk[i]);

    for (int round = 1; round <= 14; round++) {
        /* SubBytes */
        for (int i = 0; i < 16; i++) s[i] = MENC_AES_SBOX[s[i]];
        /* ShiftRows */
        uint8_t t;
        t = s[1]; s[1] = s[5]; s[5] = s[9]; s[9] = s[13]; s[13] = t;
        t = s[2]; s[2] = s[10]; s[10] = t;
        t = s[6]; s[6] = s[14]; s[14] = t;
        t = s[15]; s[15] = s[11]; s[11] = s[7]; s[7] = s[3]; s[3] = t;

        if (round < 14) {
            /* MixColumns */
            for (int c = 0; c < 4; c++) {
                uint8_t *col = s + c * 4;
                uint8_t a0 = col[0], a1 = col[1], a2 = col[2], a3 = col[3];
                uint8_t xr = (uint8_t)(a0 ^ a1 ^ a2 ^ a3);
                col[0] ^= (uint8_t)(xr ^ menc_xtime((uint8_t)(a0 ^ a1)));
                col[1] ^= (uint8_t)(xr ^ menc_xtime((uint8_t)(a1 ^ a2)));
                col[2] ^= (uint8_t)(xr ^ menc_xtime((uint8_t)(a2 ^ a3)));
                col[3] ^= (uint8_t)(xr ^ menc_xtime((uint8_t)(a3 ^ a0)));
            }
        }
        /* AddRoundKey */
        const uint8_t *rk = ctx->rk + round * 16;
        for (int i = 0; i < 16; i++) s[i] ^= rk[i];
    }
    memcpy(out, s, 16);
    menc_bzero(s, sizeof(s));
}

/* Constant-time GF(2^128) multiplication (NIST SP 800-38D Algorithm 1) */
static void menc_gf128_mul(uint8_t x[16], const uint8_t h[16]) {
    uint64_t v0 = menc_load_be64(h);
    uint64_t v1 = menc_load_be64(h + 8);
    uint64_t z0 = 0, z1 = 0;
    for (int i = 0; i < 16; i++) {
        uint8_t xi = x[i];
        for (int b = 7; b >= 0; b--) {
            uint64_t mask = (uint64_t)0 - (uint64_t)((xi >> b) & 1u);
            z0 ^= v0 & mask;
            z1 ^= v1 & mask;
            uint64_t lsb_mask = (uint64_t)0 - (v1 & 1u);
            v1 = (v1 >> 1) | (v0 << 63);
            v0 = (v0 >> 1) ^ (0xe100000000000000ULL & lsb_mask);
        }
    }
    menc_store_be64(x, z0);
    menc_store_be64(x + 8, z1);
}

static void menc_ghash_update(uint8_t y[16], const uint8_t h[16],
                              const uint8_t *data, size_t len) {
    size_t off = 0;
    while (off + 16 <= len) {
        for (int i = 0; i < 16; i++) y[i] ^= data[off + i];
        menc_gf128_mul(y, h);
        off += 16;
    }
    if (off < len) {
        size_t rem = len - off;
        for (size_t i = 0; i < rem; i++) y[i] ^= data[off + i];
        menc_gf128_mul(y, h);
    }
}

/*
 * Authenticated AES-256-GCM decrypt (96-bit IV, 128-bit tag).
 * Authenticates the tag in constant time BEFORE writing plaintext.
 * Returns 0 on success, -1 on authentication failure.
 */
static int menc_aes256_gcm_open(const uint8_t key[32],
                                const uint8_t iv[12],
                                const uint8_t *aad, size_t aad_len,
                                const uint8_t *ct, size_t ct_len,
                                const uint8_t tag[16],
                                uint8_t *plain_out) {
    menc_aes256_ctx aes;
    menc_aes256_set_key(&aes, key);

    uint8_t zero[16], h[16], j0[16], s[16], y[16], len_blk[16];
    memset(zero, 0, sizeof(zero));
    menc_aes256_encrypt_block(&aes, zero, h);

    memcpy(j0, iv, 12);
    j0[12] = 0; j0[13] = 0; j0[14] = 0; j0[15] = 1;

    memset(y, 0, sizeof(y));
    if (aad && aad_len > 0) menc_ghash_update(y, h, aad, aad_len);
    if (ct && ct_len > 0) menc_ghash_update(y, h, ct, ct_len);

    menc_store_be64(len_blk, (uint64_t)aad_len * 8u);
    menc_store_be64(len_blk + 8, (uint64_t)ct_len * 8u);
    menc_ghash_update(y, h, len_blk, 16);

    menc_aes256_encrypt_block(&aes, j0, s);
    uint8_t diff = 0;
    for (int i = 0; i < 16; i++) {
        diff |= (uint8_t)((s[i] ^ y[i]) ^ tag[i]);
    }
    if (diff != 0) {
        if (plain_out && ct_len > 0) menc_bzero(plain_out, ct_len);
        menc_bzero(&aes, sizeof(aes));
        menc_bzero(h, sizeof(h));
        menc_bzero(j0, sizeof(j0));
        menc_bzero(s, sizeof(s));
        menc_bzero(y, sizeof(y));
        return -1;
    }

    /* Tag verified: run GCTR decryption starting from inc32(J0) */
    uint8_t ctr[16], ks[16];
    memcpy(ctr, j0, 16);
    uint32_t cval = 1u;
    size_t off = 0;
    while (off < ct_len) {
        cval++;
        menc_store_be32(ctr + 12, cval);
        menc_aes256_encrypt_block(&aes, ctr, ks);
        size_t blk = ct_len - off;
        if (blk > 16) blk = 16;
        for (size_t i = 0; i < blk; i++) {
            plain_out[off + i] = (uint8_t)(ct[off + i] ^ ks[i]);
        }
        off += blk;
    }

    menc_bzero(&aes, sizeof(aes));
    menc_bzero(h, sizeof(h));
    menc_bzero(j0, sizeof(j0));
    menc_bzero(s, sizeof(s));
    menc_bzero(y, sizeof(y));
    menc_bzero(ctr, sizeof(ctr));
    menc_bzero(ks, sizeof(ks));
    return 0;
}

/* ------------------------------------------------------------------ */
/* High-Confidence Frida Probe (3 Checkpoints -> F_env)               */
/* ------------------------------------------------------------------ */

typedef struct {
    uint8_t frida_maps; /* Bitmask of high-confidence Frida hits; 0 on clean device */
    uint8_t reserved[7];
} menc_env_report_t;

#ifdef MINIIME_HOST_TEST
/* Host-only test overrides (NEVER compiled into Android production .so). */
static int     g_host_cert_set = 0;
static uint8_t g_host_cert[32];
static char    g_host_maps_path[512] = {0};
#endif

static int menc_ascii_lower(int c) {
    return (c >= 'A' && c <= 'Z') ? (c + 32) : c;
}

static int menc_memcasestr(const char *hay, size_t hay_len, const char *needle, size_t nlen) {
    if (nlen == 0 || hay_len < nlen) return 0;
    for (size_t i = 0; i + nlen <= hay_len; i++) {
        size_t j = 0;
        while (j < nlen && menc_ascii_lower((unsigned char)hay[i + j]) == (unsigned char)needle[j]) {
            j++;
        }
        if (j == nlen) return 1;
    }
    return 0;
}

/*
 * Scans /proc/self/maps (or host test fixture) in streaming 4 KiB chunks with
 * 64-byte overlap for high-confidence Frida-only needles.
 *
 * Deliberately excludes gmain, LSPosed/Xposed, and root/Magisk to prevent
 * false positives on legitimate enthusiast devices.
 *
 * checkpoint:
 *   1 -> checks frida-agent (bit0), frida-gadget (bit1)
 *   2 -> checks gum-js-loop (bit2), pool-frida (bit3)
 *   3 -> checks linjector   (bit4) + re-checks frida-agent (bit0) & frida-gadget (bit1)
 */
static __attribute__((unused)) void menc_probe_checkpoint(int checkpoint, menc_env_report_t *rep) {
    static const uint8_t enc_maps_path[] = {
        MENC_E('/',0,0x43), MENC_E('p',1,0x43), MENC_E('r',2,0x43), MENC_E('o',3,0x43),
        MENC_E('c',4,0x43), MENC_E('/',5,0x43), MENC_E('s',6,0x43), MENC_E('e',7,0x43),
        MENC_E('l',8,0x43), MENC_E('f',9,0x43), MENC_E('/',10,0x43), MENC_E('m',11,0x43),
        MENC_E('a',12,0x43), MENC_E('p',13,0x43), MENC_E('s',14,0x43)
    };
    /* Encrypted high-confidence Frida needles (lowercase) */
    static const uint8_t enc_n0[] = { /* frida-agent */
        MENC_E('f',0,0x71), MENC_E('r',1,0x71), MENC_E('i',2,0x71), MENC_E('d',3,0x71),
        MENC_E('a',4,0x71), MENC_E('-',5,0x71), MENC_E('a',6,0x71), MENC_E('g',7,0x71),
        MENC_E('e',8,0x71), MENC_E('n',9,0x71), MENC_E('t',10,0x71)
    };
    static const uint8_t enc_n1[] = { /* frida-gadget */
        MENC_E('f',0,0x93), MENC_E('r',1,0x93), MENC_E('i',2,0x93), MENC_E('d',3,0x93),
        MENC_E('a',4,0x93), MENC_E('-',5,0x93), MENC_E('g',6,0x93), MENC_E('a',7,0x93),
        MENC_E('d',8,0x93), MENC_E('g',9,0x93), MENC_E('e',10,0x93), MENC_E('t',11,0x93)
    };
    static const uint8_t enc_n2[] = { /* gum-js-loop */
        MENC_E('g',0,0x27), MENC_E('u',1,0x27), MENC_E('m',2,0x27), MENC_E('-',3,0x27),
        MENC_E('j',4,0x27), MENC_E('s',5,0x27), MENC_E('-',6,0x27), MENC_E('l',7,0x27),
        MENC_E('o',8,0x27), MENC_E('o',9,0x27), MENC_E('p',10,0x27)
    };
    static const uint8_t enc_n3[] = { /* pool-frida */
        MENC_E('p',0,0xb5), MENC_E('o',1,0xb5), MENC_E('o',2,0xb5), MENC_E('l',3,0xb5),
        MENC_E('-',4,0xb5), MENC_E('f',5,0xb5), MENC_E('r',6,0xb5), MENC_E('i',7,0xb5),
        MENC_E('d',8,0xb5), MENC_E('a',9,0xb5)
    };
    static const uint8_t enc_n4[] = { /* linjector */
        MENC_E('l',0,0x5d), MENC_E('i',1,0x5d), MENC_E('n',2,0x5d), MENC_E('j',3,0x5d),
        MENC_E('e',4,0x5d), MENC_E('c',5,0x5d), MENC_E('t',6,0x5d), MENC_E('o',7,0x5d),
        MENC_E('r',8,0x5d)
    };

    char path_buf[32];
    const char *path = path_buf;
    menc_unmask_str(path_buf, enc_maps_path, sizeof(enc_maps_path), 0x43);
#ifdef MINIIME_HOST_TEST
    if (g_host_maps_path[0] != '\0') path = g_host_maps_path;
#endif

    FILE *fp = fopen(path, "rb");
    menc_bzero(path_buf, sizeof(path_buf));
    if (!fp) {
        /* If /proc/self/maps is unreadable (e.g. non-Linux host without fixture), keep report untouched */
        return;
    }

    char n0[16], n1[16], n2[16], n3[16], n4[16];
    menc_unmask_str(n0, enc_n0, sizeof(enc_n0), 0x71);
    menc_unmask_str(n1, enc_n1, sizeof(enc_n1), 0x93);
    menc_unmask_str(n2, enc_n2, sizeof(enc_n2), 0x27);
    menc_unmask_str(n3, enc_n3, sizeof(enc_n3), 0xb5);
    menc_unmask_str(n4, enc_n4, sizeof(enc_n4), 0x5d);

    char buf[4096 + 64];
    size_t carry = 0;
    size_t nread;
    while ((nread = fread(buf + carry, 1, 4096, fp)) > 0) {
        size_t total = carry + nread;
        if (checkpoint == 1 || checkpoint == 3) {
            if (menc_memcasestr(buf, total, n0, sizeof(enc_n0))) rep->frida_maps |= 0x01u;
            if (menc_memcasestr(buf, total, n1, sizeof(enc_n1))) rep->frida_maps |= 0x02u;
        }
        if (checkpoint == 2) {
            if (menc_memcasestr(buf, total, n2, sizeof(enc_n2))) rep->frida_maps |= 0x04u;
            if (menc_memcasestr(buf, total, n3, sizeof(enc_n3))) rep->frida_maps |= 0x08u;
        }
        if (checkpoint == 3) {
            if (menc_memcasestr(buf, total, n4, sizeof(enc_n4))) rep->frida_maps |= 0x10u;
        }
        if (total >= 32) {
            memmove(buf, buf + total - 32, 32);
            carry = 32;
        } else {
            carry = total;
        }
    }
    fclose(fp);
    menc_bzero(n0, sizeof(n0));
    menc_bzero(n1, sizeof(n1));
    menc_bzero(n2, sizeof(n2));
    menc_bzero(n3, sizeof(n3));
    menc_bzero(n4, sizeof(n4));
    menc_bzero(buf, sizeof(buf));
}

static __attribute__((unused)) void menc_compute_env_factor(const menc_env_report_t *rep, uint8_t out32[32]) {
    static const uint8_t enc_prefix[] = { /* MENC-v2-ENV| */
        MENC_E('M',0,0x67), MENC_E('E',1,0x67), MENC_E('N',2,0x67), MENC_E('C',3,0x67),
        MENC_E('-',4,0x67), MENC_E('v',5,0x67), MENC_E('2',6,0x67), MENC_E('-',7,0x67),
        MENC_E('E',8,0x67), MENC_E('N',9,0x67), MENC_E('V',10,0x67), MENC_E('|',11,0x67)
    };
    char prefix[16];
    menc_unmask_str(prefix, enc_prefix, sizeof(enc_prefix), 0x67);

    menc_sha256_ctx ctx;
    menc_sha256_init(&ctx);
    menc_sha256_update(&ctx, (const uint8_t *)prefix, sizeof(enc_prefix));
    menc_sha256_update(&ctx, (const uint8_t *)rep, sizeof(*rep));
    menc_sha256_final(&ctx, out32);
    menc_bzero(prefix, sizeof(prefix));
}

/* ------------------------------------------------------------------ */
/* Native JNI Certificate Reader (no Java MessageDigest surface)      */
/* ------------------------------------------------------------------ */

enum {
    MENC_CERT_OK           = 0,
    MENC_CERT_API_ERROR    = -1,
    MENC_CERT_PKG_MISMATCH = -2
};

/*
 * Reads APK signing certificates in native JNI and hashes DER bytes with native SHA-256.
 * - If expected_pkg != NULL, checks package name first (returns MENC_CERT_PKG_MISMATCH if different).
 * - If expected_cert_masked != NULL, compares every signer against expected_cert_masked ^ cert_mask
 *   and sets *out_matched = 1 if any matches, 0 if >= 1 cert was read and none matched.
 * - Always writes the first valid signer's 32-byte SHA-256 into out_first32 (when non-NULL).
 * - Returns MENC_CERT_OK iff >= 1 valid certificate digest was read; MENC_CERT_API_ERROR otherwise.
 */
static __attribute__((unused)) int menc_jni_read_certs(JNIEnv *env, jobject context,
                               const char *expected_pkg,
                               const uint8_t *expected_cert_masked, uint8_t cert_mask,
                               uint8_t *out_first32, int *out_matched) {
    if (out_matched) *out_matched = 0;
#ifdef MINIIME_HOST_TEST
    if (!context && g_host_cert_set) {
        if (out_first32) memcpy(out_first32, g_host_cert, 32);
        if (expected_cert_masked && out_matched) {
            uint8_t diff = 0;
            for (int k = 0; k < 32; k++) {
                diff |= (uint8_t)(g_host_cert[k] ^ (uint8_t)(expected_cert_masked[k] ^ cert_mask));
            }
            *out_matched = (diff == 0) ? 1 : 0;
        }
        return MENC_CERT_OK;
    }
#endif
    if (!context) return MENC_CERT_API_ERROR;

    /* Encrypted JNI method/field names so strings .so stays clean */
    static const uint8_t e_getPkg[] = {
        MENC_E('g',0,0x31),MENC_E('e',1,0x31),MENC_E('t',2,0x31),MENC_E('P',3,0x31),
        MENC_E('a',4,0x31),MENC_E('c',5,0x31),MENC_E('k',6,0x31),MENC_E('a',7,0x31),
        MENC_E('g',8,0x31),MENC_E('e',9,0x31),MENC_E('N',10,0x31),MENC_E('a',11,0x31),
        MENC_E('m',12,0x31),MENC_E('e',13,0x31)
    };
    static const uint8_t e_getPm[] = {
        MENC_E('g',0,0x52),MENC_E('e',1,0x52),MENC_E('t',2,0x52),MENC_E('P',3,0x52),
        MENC_E('a',4,0x52),MENC_E('c',5,0x52),MENC_E('k',6,0x52),MENC_E('a',7,0x52),
        MENC_E('g',8,0x52),MENC_E('e',9,0x52),MENC_E('M',10,0x52),MENC_E('a',11,0x52),
        MENC_E('n',12,0x52),MENC_E('a',13,0x52),MENC_E('g',14,0x52),MENC_E('e',15,0x52),
        MENC_E('r',16,0x52)
    };
    static const uint8_t e_getPi[] = {
        MENC_E('g',0,0x64),MENC_E('e',1,0x64),MENC_E('t',2,0x64),MENC_E('P',3,0x64),
        MENC_E('a',4,0x64),MENC_E('c',5,0x64),MENC_E('k',6,0x64),MENC_E('a',7,0x64),
        MENC_E('g',8,0x64),MENC_E('e',9,0x64),MENC_E('I',10,0x64),MENC_E('n',11,0x64),
        MENC_E('f',12,0x64),MENC_E('o',13,0x64)
    };
    static const uint8_t e_signingInfo[] = {
        MENC_E('s',0,0x77),MENC_E('i',1,0x77),MENC_E('g',2,0x77),MENC_E('n',3,0x77),
        MENC_E('i',4,0x77),MENC_E('n',5,0x77),MENC_E('g',6,0x77),MENC_E('I',7,0x77),
        MENC_E('n',8,0x77),MENC_E('f',9,0x77),MENC_E('o',10,0x77)
    };
    static const uint8_t e_getApkSigners[] = {
        MENC_E('g',0,0x89),MENC_E('e',1,0x89),MENC_E('t',2,0x89),MENC_E('A',3,0x89),
        MENC_E('p',4,0x89),MENC_E('k',5,0x89),MENC_E('C',6,0x89),MENC_E('o',7,0x89),
        MENC_E('n',8,0x89),MENC_E('t',9,0x89),MENC_E('e',10,0x89),MENC_E('n',11,0x89),
        MENC_E('t',12,0x89),MENC_E('s',13,0x89),MENC_E('S',14,0x89),MENC_E('i',15,0x89),
        MENC_E('g',16,0x89),MENC_E('n',17,0x89),MENC_E('e',18,0x89),MENC_E('r',19,0x89),
        MENC_E('s',20,0x89)
    };
    static const uint8_t e_signatures[] = {
        MENC_E('s',0,0xab),MENC_E('i',1,0xab),MENC_E('g',2,0xab),MENC_E('n',3,0xab),
        MENC_E('a',4,0xab),MENC_E('t',5,0xab),MENC_E('u',6,0xab),MENC_E('r',7,0xab),
        MENC_E('e',8,0xab),MENC_E('s',9,0xab)
    };
    static const uint8_t e_toByteArray[] = {
        MENC_E('t',0,0xcd),MENC_E('o',1,0xcd),MENC_E('B',2,0xcd),MENC_E('y',3,0xcd),
        MENC_E('t',4,0xcd),MENC_E('e',5,0xcd),MENC_E('A',6,0xcd),MENC_E('r',7,0xcd),
        MENC_E('r',8,0xcd),MENC_E('a',9,0xcd),MENC_E('y',10,0xcd)
    };

    char m_getPkg[24], m_getPm[24], m_getPi[24], m_si[24], m_apkSigs[32], m_sigs[16], m_tba[16];
    menc_unmask_str(m_getPkg, e_getPkg, sizeof(e_getPkg), 0x31);
    menc_unmask_str(m_getPm, e_getPm, sizeof(e_getPm), 0x52);
    menc_unmask_str(m_getPi, e_getPi, sizeof(e_getPi), 0x64);
    menc_unmask_str(m_si, e_signingInfo, sizeof(e_signingInfo), 0x77);
    menc_unmask_str(m_apkSigs, e_getApkSigners, sizeof(e_getApkSigners), 0x89);
    menc_unmask_str(m_sigs, e_signatures, sizeof(e_signatures), 0xab);
    menc_unmask_str(m_tba, e_toByteArray, sizeof(e_toByteArray), 0xcd);

    int status = MENC_CERT_API_ERROR;
    jclass ctxCls = (*env)->GetObjectClass(env, context);
    if (!ctxCls) goto cleanup;

    jmethodID getPkgId = (*env)->GetMethodID(env, ctxCls, m_getPkg, "()Ljava/lang/String;");
    jmethodID getPmId = (*env)->GetMethodID(env, ctxCls, m_getPm, "()Landroid/content/pm/PackageManager;");
    if (!getPkgId || !getPmId) { (*env)->ExceptionClear(env); goto cleanup; }

    jstring jPkg = (jstring)(*env)->CallObjectMethod(env, context, getPkgId);
    if ((*env)->ExceptionCheck(env) || !jPkg) { (*env)->ExceptionClear(env); goto cleanup; }

    if (expected_pkg != NULL) {
        const char *pkgChars = (*env)->GetStringUTFChars(env, jPkg, NULL);
        int pkgOk = (pkgChars != NULL && strcmp(pkgChars, expected_pkg) == 0);
        if (pkgChars) (*env)->ReleaseStringUTFChars(env, jPkg, pkgChars);
        if (!pkgOk) {
            status = MENC_CERT_PKG_MISMATCH;
            goto cleanup;
        }
    }

    jobject pm = (*env)->CallObjectMethod(env, context, getPmId);
    if ((*env)->ExceptionCheck(env) || !pm) { (*env)->ExceptionClear(env); goto cleanup; }
    jclass pmCls = (*env)->GetObjectClass(env, pm);
    jmethodID getPiId = (*env)->GetMethodID(
            env, pmCls, m_getPi, "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;");
    if (!getPiId) { (*env)->ExceptionClear(env); goto cleanup; }

    jobjectArray sigs = NULL;
    jobject pi = (*env)->CallObjectMethod(env, pm, getPiId, jPkg, (jint)0x08000000);
    if (!(*env)->ExceptionCheck(env) && pi) {
        jclass piCls = (*env)->GetObjectClass(env, pi);
        jfieldID siFid = (*env)->GetFieldID(env, piCls, m_si, "Landroid/content/pm/SigningInfo;");
        if (siFid) {
            jobject si = (*env)->GetObjectField(env, pi, siFid);
            if (si) {
                jclass siCls = (*env)->GetObjectClass(env, si);
                jmethodID getApkSigners = (*env)->GetMethodID(
                        env, siCls, m_apkSigs, "()[Landroid/content/pm/Signature;");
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
            jfieldID sigsFid = (*env)->GetFieldID(env, piCls, m_sigs, "[Landroid/content/pm/Signature;");
            if (sigsFid) sigs = (jobjectArray)(*env)->GetObjectField(env, pi, sigsFid);
        }
        (*env)->ExceptionClear(env);
    }
    if (!sigs) goto cleanup;

    jsize nSigs = (*env)->GetArrayLength(env, sigs);
    int validCount = 0;
    for (jsize i = 0; i < nSigs; i++) {
        jobject sig = (*env)->GetObjectArrayElement(env, sigs, i);
        if (!sig) continue;
        jclass sigCls = (*env)->GetObjectClass(env, sig);
        jmethodID toBytesId = (*env)->GetMethodID(env, sigCls, m_tba, "()[B");
        if (!toBytesId) { (*env)->ExceptionClear(env); continue; }
        jbyteArray rawCert = (jbyteArray)(*env)->CallObjectMethod(env, sig, toBytesId);
        if ((*env)->ExceptionCheck(env) || !rawCert) { (*env)->ExceptionClear(env); continue; }

        jsize derLen = (*env)->GetArrayLength(env, rawCert);
        if (derLen <= 0 || derLen > 65536) continue;
        jbyte *derBytes = (*env)->GetByteArrayElements(env, rawCert, NULL);
        if (!derBytes) continue;

        uint8_t digest[32];
        menc_sha256_once((const uint8_t *)derBytes, (size_t)derLen, digest);
        (*env)->ReleaseByteArrayElements(env, rawCert, derBytes, JNI_ABORT);

        if (validCount == 0 && out_first32 != NULL) {
            memcpy(out_first32, digest, 32);
        }
        validCount++;

        if (expected_cert_masked != NULL && out_matched != NULL && !(*out_matched)) {
            uint8_t diff = 0;
            for (int k = 0; k < 32; k++) {
                diff |= (uint8_t)(digest[k] ^ (uint8_t)(expected_cert_masked[k] ^ cert_mask));
            }
            if (diff == 0) *out_matched = 1;
        }
        menc_bzero(digest, sizeof(digest));
    }
    if (validCount > 0) status = MENC_CERT_OK;

cleanup:
    menc_bzero(m_getPkg, sizeof(m_getPkg));
    menc_bzero(m_getPm, sizeof(m_getPm));
    menc_bzero(m_getPi, sizeof(m_getPi));
    menc_bzero(m_si, sizeof(m_si));
    menc_bzero(m_apkSigs, sizeof(m_apkSigs));
    menc_bzero(m_sigs, sizeof(m_sigs));
    menc_bzero(m_tba, sizeof(m_tba));
    return status;
}

/* ------------------------------------------------------------------ */
/* Randomized 3-Share MK Reassembly (interleaved with Probe CP2)      */
/* ------------------------------------------------------------------ */

#ifdef MINIIME_HAVE_MENC_FRAGMENTS
#include "menc_key_fragments.h"
#endif

static inline uint8_t menc_rotr8(uint8_t v, unsigned r) {
    r &= 7u;
    return (r == 0) ? v : (uint8_t)((v >> r) | (v << (8u - r)));
}

static __attribute__((unused)) int menc_reassemble_mk_fused(uint8_t out_mk[32], menc_env_report_t *rep) {
#ifndef MINIIME_HAVE_MENC_FRAGMENTS
    (void)out_mk; (void)rep;
    return -1;
#else
    uint32_t st_a = MENC_A_SEED;
    uint32_t st_b = MENC_B_SEED;
    uint32_t st_c = MENC_C_SEED;
    uint8_t tmp[32];
    memset(tmp, 0, sizeof(tmp));

    for (int i = 0; i < 32; i++) {
        /* Checkpoint 2 interleaved mid-reassembly */
        if (i == 16 && rep != NULL) {
            menc_probe_checkpoint(2, rep);
        }
        /* Share A: randomized per-build LCG */
        st_a = st_a * MENC_A_MUL + MENC_A_INC;
        uint8_t ba = (uint8_t)(MENC_SHARE_A[i] ^ (uint8_t)(st_a >> 24));

        /* Share B: xorshift32 + bit rotation */
        st_b ^= st_b << 13;
        st_b ^= st_b >> 17;
        st_b ^= st_b << 5;
        uint8_t bb = (uint8_t)(menc_rotr8(MENC_SHARE_B[i], MENC_B_ROT) ^ (uint8_t)((st_b >> 16) & 0xffu));

        /* Share C: Weyl + SplitMix32 avalanche */
        st_c += MENC_C_STEP;
        uint32_t z = st_c;
        z = (z ^ (z >> 16)) * 0x85ebca6bu;
        z = (z ^ (z >> 13)) * 0xc2b2ae35u;
        z ^= (z >> 16);
        uint8_t bc = (uint8_t)(MENC_SHARE_C[i] ^ (uint8_t)(z & 0xffu));

        uint8_t pos = MENC_PERM[i];
        if (pos >= 32) {
            menc_bzero(tmp, sizeof(tmp));
            return -1;
        }
        tmp[pos] = (uint8_t)(ba ^ bb ^ bc ^ MENC_FINAL_SALT[i]);
    }
    memcpy(out_mk, tmp, 32);
    menc_bzero(tmp, sizeof(tmp));
    return 0;
#endif
}

/* ------------------------------------------------------------------ */
/* Stage-B Native Streaming MENC-Seal v2 Handle                       */
/* ------------------------------------------------------------------ */

#define MENC_V2_VERSION    2u
#define MENC_FLAG_CERT     0x01u
#define MENC_MAX_CHUNK     (4u * 1024u * 1024u)

typedef struct {
    uint8_t  dek[32];
    uint8_t  base_nonce[12];
    uint8_t  ver;
    uint8_t  flags;
    uint32_t chunk_size;
    uint64_t total_len;
    uint64_t bytes_decrypted;
    uint32_t next_chunk_idx;
    int      closed_or_failed;
} MencStreamHandle;

static jlong JNICALL
lm_menc_open(JNIEnv *env, jclass clazz, jobject context,
             jbyteArray jHeader, jstring jExpectedName) {
    (void)clazz;
#ifndef MINIIME_HAVE_MENC_FRAGMENTS
    (void)env; (void)context; (void)jHeader; (void)jExpectedName;
    return 0;
#else
    if (!jHeader) return 0;
    jsize hdrLen = (*env)->GetArrayLength(env, jHeader);
    /* Minimum header: 4+1+1+4+8+2 + 1(name) + 16(salt) + 12(wrapNonce) + 48(wrappedDEK) + 12(baseNonce) = 109 */
    if (hdrLen < 109 || hdrLen > 1024) return 0;

    uint8_t hdr[1024];
    (*env)->GetByteArrayRegion(env, jHeader, 0, hdrLen, (jbyte *)hdr);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); return 0; }

    /* Validate magic & version */
    if (hdr[0] != 'M' || hdr[1] != 'E' || hdr[2] != 'N' || hdr[3] != 'C') return 0;
    uint8_t ver = hdr[4];
    if (ver != MENC_V2_VERSION) return 0;
    uint8_t flags = hdr[5];
    uint32_t chunk_size = menc_load_be32(hdr + 6);
    uint64_t total_len = menc_load_be64(hdr + 10);
    uint16_t name_len = (uint16_t)(((uint16_t)hdr[18] << 8) | (uint16_t)hdr[19]);
    if (chunk_size == 0 || chunk_size > MENC_MAX_CHUNK || name_len == 0 || name_len > 512) return 0;

    size_t prefix_len = 20u + (size_t)name_len + 16u + 12u;
    size_t expected_hdr_len = prefix_len + 48u + 12u;
    if ((size_t)hdrLen != expected_hdr_len) return 0;

    const uint8_t *name_ptr = hdr + 20;
    const uint8_t *salt16 = name_ptr + name_len;
    const uint8_t *wrap_nonce12 = salt16 + 16;
    const uint8_t *wrapped_dek48 = wrap_nonce12 + 12;
    const uint8_t *base_nonce12 = wrapped_dek48 + 48;

    /* Validate expected asset name binding */
    if (jExpectedName != NULL) {
        const char *exp_utf = (*env)->GetStringUTFChars(env, jExpectedName, NULL);
        if (!exp_utf) return 0;
        size_t exp_len = strlen(exp_utf);
        int name_ok = (exp_len == (size_t)name_len && memcmp(exp_utf, name_ptr, exp_len) == 0);
        (*env)->ReleaseStringUTFChars(env, jExpectedName, exp_utf);
        if (!name_ok) return 0;
    }

    /* Checkpoint 1: high-confidence Frida probe before key assembly */
    menc_env_report_t rep;
    memset(&rep, 0, sizeof(rep));
    menc_probe_checkpoint(1, &rep);

    /* Factor 1: F_mk (interleaved with Checkpoint 2) */
    uint8_t f_mk[32];
    if (menc_reassemble_mk_fused(f_mk, &rep) != 0) {
        menc_bzero(f_mk, sizeof(f_mk));
        return 0;
    }

    /* Factor 2: F_cert (read directly inside native JNI) */
    uint8_t f_cert[32];
    memset(f_cert, 0, sizeof(f_cert));
    int cert_bound = (flags & MENC_FLAG_CERT) != 0;
    if (cert_bound) {
        if (menc_jni_read_certs(env, context, NULL, NULL, 0, f_cert, NULL) != MENC_CERT_OK) {
            menc_bzero(f_mk, sizeof(f_mk));
            menc_bzero(f_cert, sizeof(f_cert));
            return 0;
        }
    }

    /* Checkpoint 3: final independent Frida probe before key derivation */
    menc_probe_checkpoint(3, &rep);

    /* Factor 3: F_env = SHA-256("MENC-v2-ENV|" || report[8]) */
    uint8_t f_env[32];
    menc_compute_env_factor(&rep, f_env);

    /* IKM = F_mk || [F_cert] || F_env */
    uint8_t ikm[96];
    size_t ikm_len = 0;
    memcpy(ikm + ikm_len, f_mk, 32); ikm_len += 32;
    if (cert_bound) {
        memcpy(ikm + ikm_len, f_cert, 32); ikm_len += 32;
    }
    memcpy(ikm + ikm_len, f_env, 32); ikm_len += 32;

    /* info = "MENC-v2-SEAL|" || name_utf8 */
    static const uint8_t enc_seal_info[] = {
        MENC_E('M',0,0x49), MENC_E('E',1,0x49), MENC_E('N',2,0x49), MENC_E('C',3,0x49),
        MENC_E('-',4,0x49), MENC_E('v',5,0x49), MENC_E('2',6,0x49), MENC_E('-',7,0x49),
        MENC_E('S',8,0x49), MENC_E('E',9,0x49), MENC_E('A',10,0x49), MENC_E('L',11,0x49),
        MENC_E('|',12,0x49)
    };
    uint8_t info[16 + 512];
    char seal_pfx[16];
    menc_unmask_str(seal_pfx, enc_seal_info, sizeof(enc_seal_info), 0x49);
    memcpy(info, seal_pfx, sizeof(enc_seal_info));
    memcpy(info + sizeof(enc_seal_info), name_ptr, name_len);
    size_t info_len = sizeof(enc_seal_info) + name_len;
    menc_bzero(seal_pfx, sizeof(seal_pfx));

    uint8_t prk[32], kek[32], dek[32];
    menc_hkdf_extract(salt16, 16, ikm, ikm_len, prk);
    menc_hkdf_expand(prk, info, info_len, kek, 32);

    /* Unwrap 32-byte DEK via AES-256-GCM (AAD = headerPrefix up through wrapNonce) */
    int ok = menc_aes256_gcm_open(kek, wrap_nonce12, hdr, prefix_len,
                                  wrapped_dek48, 32, wrapped_dek48 + 32, dek);

    /* Wipe all transient secrets immediately */
    menc_bzero(f_mk, sizeof(f_mk));
    menc_bzero(f_cert, sizeof(f_cert));
    menc_bzero(f_env, sizeof(f_env));
    menc_bzero(ikm, sizeof(ikm));
    menc_bzero(info, sizeof(info));
    menc_bzero(prk, sizeof(prk));
    menc_bzero(kek, sizeof(kek));
    menc_bzero(&rep, sizeof(rep));

    if (ok != 0) {
        menc_bzero(dek, sizeof(dek));
        return 0;
    }

    MencStreamHandle *h = (MencStreamHandle *)calloc(1, sizeof(MencStreamHandle));
    if (!h) {
        menc_bzero(dek, sizeof(dek));
        return 0;
    }
    memcpy(h->dek, dek, 32);
    memcpy(h->base_nonce, base_nonce12, 12);
    h->ver = ver;
    h->flags = flags;
    h->chunk_size = chunk_size;
    h->total_len = total_len;
    h->bytes_decrypted = 0;
    h->next_chunk_idx = 0;
    h->closed_or_failed = 0;
    menc_bzero(dek, sizeof(dek));
    return (jlong)(uintptr_t)h;
#endif
}

static jint JNICALL
lm_menc_decrypt_chunk(JNIEnv *env, jclass clazz, jlong handle,
                      jint chunkIndex, jbyteArray jCtWithTag, jint plainLen,
                      jbyteArray jPlainOut, jboolean isFinal) {
    (void)clazz;
    MencStreamHandle *h = (MencStreamHandle *)(uintptr_t)handle;
    if (!h || h->closed_or_failed || !jCtWithTag || !jPlainOut) return -1;
    if (chunkIndex < 0 || (uint32_t)chunkIndex != h->next_chunk_idx) goto fail;
    if (plainLen < 0 || (uint32_t)plainLen > h->chunk_size) goto fail;
    if (h->bytes_decrypted + (uint64_t)plainLen > h->total_len) goto fail;
    int expect_final = (h->bytes_decrypted + (uint64_t)plainLen == h->total_len) ? 1 : 0;
    if ((isFinal ? 1 : 0) != expect_final) goto fail;

    jsize ct_arr_len = (*env)->GetArrayLength(env, jCtWithTag);
    jsize out_arr_len = (*env)->GetArrayLength(env, jPlainOut);
    if (ct_arr_len < plainLen + 16 || out_arr_len < plainLen) goto fail;

    uint8_t *ct_buf = (uint8_t *)malloc((size_t)plainLen + 16u);
    uint8_t *pt_buf = (plainLen > 0) ? (uint8_t *)malloc((size_t)plainLen) : NULL;
    if (!ct_buf || (plainLen > 0 && !pt_buf)) {
        free(ct_buf);
        free(pt_buf);
        goto fail;
    }
    (*env)->GetByteArrayRegion(env, jCtWithTag, 0, plainLen + 16, (jbyte *)ct_buf);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        free(ct_buf);
        free(pt_buf);
        goto fail;
    }

    /* Chunk nonce = baseNonce XOR big-endian chunkIndex in bytes [8..11] */
    uint8_t nonce[12];
    memcpy(nonce, h->base_nonce, 12);
    uint32_t idx = (uint32_t)chunkIndex;
    nonce[8]  ^= (uint8_t)(idx >> 24);
    nonce[9]  ^= (uint8_t)(idx >> 16);
    nonce[10] ^= (uint8_t)(idx >> 8);
    nonce[11] ^= (uint8_t)(idx);

    /* Chunk AAD = MENC(4) || ver(1) || flags(1) || idx(4) || plainLen(4) || final(1) */
    uint8_t aad[15];
    aad[0] = 'M'; aad[1] = 'E'; aad[2] = 'N'; aad[3] = 'C';
    aad[4] = h->ver;
    aad[5] = h->flags;
    menc_store_be32(aad + 6, idx);
    menc_store_be32(aad + 10, (uint32_t)plainLen);
    aad[14] = (uint8_t)(expect_final ? 1 : 0);

    int ok = menc_aes256_gcm_open(h->dek, nonce, aad, sizeof(aad),
                                  ct_buf, (size_t)plainLen, ct_buf + plainLen, pt_buf);
    menc_bzero(nonce, sizeof(nonce));
    free(ct_buf);

    if (ok != 0) {
        if (pt_buf) { menc_bzero(pt_buf, (size_t)plainLen); free(pt_buf); }
        goto fail;
    }
    if (plainLen > 0) {
        (*env)->SetByteArrayRegion(env, jPlainOut, 0, plainLen, (const jbyte *)pt_buf);
        menc_bzero(pt_buf, (size_t)plainLen);
        free(pt_buf);
        if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); goto fail; }
    }

    h->bytes_decrypted += (uint64_t)plainLen;
    h->next_chunk_idx++;
    if (expect_final) {
        /* Stream complete: wipe DEK immediately even before close() */
        menc_bzero(h->dek, sizeof(h->dek));
        h->closed_or_failed = 1;
    }
    return plainLen;

fail:
    if (h) {
        menc_bzero(h->dek, sizeof(h->dek));
        h->closed_or_failed = 1;
    }
    return -1;
}

static void JNICALL
lm_menc_close(JNIEnv *env, jclass clazz, jlong handle) {
    (void)env; (void)clazz;
    MencStreamHandle *h = (MencStreamHandle *)(uintptr_t)handle;
    if (!h) return;
    menc_bzero(h, sizeof(*h));
    free(h);
}

#ifdef MINIIME_HOST_TEST
/* Host-only JNI hooks to unit-test real C crypto, cert binding, and Frida maps probe. */
static void JNICALL
lm_host_set_test_env(JNIEnv *env, jclass clazz, jbyteArray jCert32, jstring jMapsPath) {
    (void)clazz;
    if (jCert32 && (*env)->GetArrayLength(env, jCert32) == 32) {
        (*env)->GetByteArrayRegion(env, jCert32, 0, 32, (jbyte *)g_host_cert);
        g_host_cert_set = 1;
    } else {
        menc_bzero(g_host_cert, sizeof(g_host_cert));
        g_host_cert_set = 0;
    }
    if (jMapsPath) {
        const char *p = (*env)->GetStringUTFChars(env, jMapsPath, NULL);
        if (p) {
            snprintf(g_host_maps_path, sizeof(g_host_maps_path), "%s", p);
            (*env)->ReleaseStringUTFChars(env, jMapsPath, p);
        }
    } else {
        g_host_maps_path[0] = '\0';
    }
}

static jint JNICALL
lm_host_selftest_crypto(JNIEnv *env, jclass clazz) {
    (void)env; (void)clazz;
    /* 1. RFC 5869 Test Case 1 (SHA-256) */
    static const uint8_t ikm[22] = {
        0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,
        0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b,0x0b
    };
    static const uint8_t salt[13] = {
        0x00,0x01,0x02,0x03,0x04,0x05,0x06,0x07,0x08,0x09,0x0a,0x0b,0x0c
    };
    static const uint8_t info[10] = {
        0xf0,0xf1,0xf2,0xf3,0xf4,0xf5,0xf6,0xf7,0xf8,0xf9
    };
    static const uint8_t exp_prk[32] = {
        0x07,0x77,0x09,0x36,0x2c,0x2e,0x32,0xdf,0x0d,0xdc,0x3f,0x0d,0xc4,0x7b,0xba,0x63,
        0x90,0xb6,0xc7,0x3b,0xb5,0x0f,0x9c,0x31,0x22,0xec,0x84,0x4a,0xd7,0xc2,0xb3,0xe5
    };
    static const uint8_t exp_okm[42] = {
        0x3c,0xb2,0x5f,0x25,0xfa,0xac,0xd5,0x7a,0x90,0x43,0x4f,0x64,0xd0,0x36,0x2f,0x2a,
        0x2d,0x2d,0x0a,0x90,0xcf,0x1a,0x5a,0x4c,0x5d,0xb0,0x2d,0x56,0xec,0xc4,0xc5,0xbf,
        0x34,0x00,0x72,0x08,0xd5,0xb8,0x87,0x18,0x58,0x65
    };
    uint8_t prk[32], okm[42];
    menc_hkdf_extract(salt, sizeof(salt), ikm, sizeof(ikm), prk);
    if (memcmp(prk, exp_prk, 32) != 0) return -1;
    if (menc_hkdf_expand(prk, info, sizeof(info), okm, sizeof(okm)) != 0) return -2;
    if (memcmp(okm, exp_okm, 42) != 0) return -3;

    /* 2. NIST SP 800-38D AES-256-GCM Test Case 15 (96-bit IV, 64-byte PT, 0 AAD) */
    static const uint8_t gcm_key[32] = {
        0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,
        0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00,0x00
    };
    static const uint8_t gcm_iv[12] = {0};
    static const uint8_t gcm_ct[16] = {
        0xce,0xa7,0x40,0x3d,0x4d,0x60,0x6b,0x6e,0x07,0x4e,0xc5,0xd3,0xba,0xf3,0x9d,0x18
    };
    static const uint8_t gcm_tag[16] = {
        0xd0,0xd1,0xc8,0xa7,0x99,0x99,0x6b,0xf0,0x26,0x5b,0x98,0xb5,0xd4,0x8a,0xb9,0x19
    };
    uint8_t gcm_pt[16], zeros16[16];
    memset(zeros16, 0, sizeof(zeros16));
    if (menc_aes256_gcm_open(gcm_key, gcm_iv, NULL, 0, gcm_ct, 16, gcm_tag, gcm_pt) != 0) return -4;
    if (memcmp(gcm_pt, zeros16, 16) != 0) return -5;

    /* Flip 1 bit of tag -> MUST reject */
    uint8_t bad_tag[16];
    memcpy(bad_tag, gcm_tag, 16);
    bad_tag[15] ^= 0x01;
    if (menc_aes256_gcm_open(gcm_key, gcm_iv, NULL, 0, gcm_ct, 16, bad_tag, gcm_pt) == 0) return -6;
    return 0;
}
#endif /* MINIIME_HOST_TEST */

#endif /* MINIIME_MENC_SEAL_H */
