/* SPDX-License-Identifier: Apache-2.0
 * Fast paths for computers and phones: x86-64 (SSE2, or AVX2 when the processor has it) and 64-bit ARM (NEON, with the dot product instruction when it is there).
 * kt.c takes them by itself on these processors; -DKT_NO_FAST keeps the portable C. Microcontrollers and -DKT_CHIP never see this file.
 * The samples are the same to the last bit. Costs about 0.9 MB of RAM, most of it for the weights, unpacked once in the order the matrix loop reads them.
 *
 * Speed ideas from Kanti Blood by fspecii (https://github.com/fspecii/kanti-blood, Apache-2.0): several rows of input against one 16-wide tile
 * of weights, weights stored in reading order, and sines and cosines in one row per FFT stage. No code was copied. */
#if KT_CTX != 3 || KT_F != 8 || NFFT != 1024 || NB != 513 || KT_NC % 8 || KT_DP != 128 || KT_DA % 8 || KT_DD % 8 || KT_NPH > 176
#error "Check the sizes in kt_fast.inc for this model"
#endif
#define KF_NB 528
#ifdef __clang__
#define KF_SHUF(I, a, b, ...) __builtin_shufflevector(a, b, __VA_ARGS__)
#else
#define KF_SHUF(I, a, b, ...) __builtin_shuffle(a, b, (I){__VA_ARGS__})
#endif
typedef float kf_v4 __attribute__((vector_size(16), aligned(4), may_alias));
typedef int32_t kf_i4 __attribute__((vector_size(16)));
/* w: weights, 16 outputs by 4 inputs (SSE2: by 2) at a time; s, b: scale and offset per output; block: how many steps fit in 16-bit sums */
typedef struct { const kt_lin *src; const uint8_t *w; float *s, *b; int in, out, bias, block; } kt_flin;
typedef struct { const kt_pass *src; float w[7][DMAX], ts[DMAX], g[DMAX], b[DMAX], re[DMAX]; } kt_fpass;
static kt_flin kf_lins[16]; static kt_fpass kf_passes[16]; static float kf_stack[3][DMAX];
static uint8_t kf_w[560000] __attribute__((aligned(64))); static float kf_sb[8192];
static float kf_tw[6 * (4 + 16 + 64 + 256)], kf_bscale[KT_NC], kf_mean[4][KF_NB], kf_hop[HOP + 8]; static uint16_t kf_rev[NFFT / 4];
static int8_t kf_xq[(KW + 3) * EMAX] __attribute__((aligned(16))); static float kf_sx[KW]; static int32_t kf_sum[KW];

static inline const kt_flin *kf_find(const kt_lin *l) { const kt_flin *f = kf_lins; while (f->src != l) f++; return f; }
static inline double kf_pair(const float *p) { double d; memcpy(&d, p, sizeof d); return d; }
/* columns of four rows */
static inline __attribute__((always_inline)) void kf_turn4(kf_v4 *o, const kf_v4 *r) {
    const kf_v4 a = KF_SHUF(kf_i4, r[0], r[1], 0, 4, 1, 5), b = KF_SHUF(kf_i4, r[0], r[1], 2, 6, 3, 7), c = KF_SHUF(kf_i4, r[2], r[3], 0, 4, 1, 5), d = KF_SHUF(kf_i4, r[2], r[3], 2, 6, 3, 7);
    o[0] = KF_SHUF(kf_i4, a, c, 0, 1, 4, 5); o[1] = KF_SHUF(kf_i4, a, c, 2, 3, 6, 7); o[2] = KF_SHUF(kf_i4, b, d, 0, 1, 4, 5); o[3] = KF_SHUF(kf_i4, b, d, 2, 3, 6, 7);
}
static inline __attribute__((always_inline)) void kf_turn(kf_v4 *o, const float *const *p, int i) {
    kf_v4 r[4]; for (int k = 0; k < 4; k++) r[k] = *(const kf_v4 *)(const void *)(p[k] + i);
    kf_turn4(o, r);
}
/* source frame j out of its ring, reflected at both ends; 0 if silent */
static int kf_take(const int16_t *r, int j, int16_t *dst) {
    const int t = j * HOP - WIN / 2, u = t & KT_SRC_MASK; int any = 0;
    if (t >= 0 && t + WIN <= Q.n) { const int n = MX(0, u + WIN - KT_SRC_MASK - 1); memcpy(dst, r + u, (size_t)(WIN - n) * 2); memcpy(dst + WIN - n, r, (size_t)n * 2); }
    else for (int i = 0; i < WIN; i++) { int s = t + i; if (s < 0) s = -s; if (s >= Q.n) s = 2 * (Q.n - 1) - s; if (s < 0) s = 0; dst[i] = r[s & KT_SRC_MASK]; }
    for (int i = 0; i < WIN; i++) any |= dst[i];
    return any;
}

/* ---- dot products: n steps of 16 outputs against four rows of kf_xq, at places x0 to x0 + x3, into d[row][output] */
#ifdef __aarch64__
#include <arm_neon.h>
typedef int32x4_t kf_m4;
#define KF_PLACES(i, v) const vi i = v
#define KF_BIAS 0                                                       /* signed weights */
#define KF_STEP 4
#define KF_WIDEN(n) (void)0
static int kf_sdot;
static inline void kf4_narrow(int8_t *q, int32x4_t a, int32x4_t b, int32x4_t c, int32x4_t d) { vst1q_s8(q, vcombine_s8(vmovn_s16(vcombine_s16(vmovn_s32(a), vmovn_s32(b))), vmovn_s16(vcombine_s16(vmovn_s32(c), vmovn_s32(d))))); }
#define EACH4(M) M(0) M(1) M(2) M(3)
static void kf4_dot(const uint8_t *w8, int x0, int x1, int x2, int x3, int n, int block, int32_t (*d)[16]) {
    const int8_t *w = (const int8_t *)w8, *x = kf_xq + x0;
    if (kf_sdot) {                                                       /* clang forgets .arch_extension after each asm, so every one brings its own */
#define VARS(r) int32x4_t a##r = vdupq_n_s32(0), b##r = a##r, c##r = a##r, e##r = a##r;
#define DOT(a, w, v, l) __asm__(".arch_extension dotprod\n\tsdot %0.4s, %1.16b, %2.4b[" #l "]" : "+w"(a) : "w"(w), "w"(v));
#define ROW(r, l) DOT(a##r, wa, v##r, l) DOT(b##r, wb, v##r, l) DOT(c##r, wc, v##r, l) DOT(e##r, wd, v##r, l)
#define STEP(l) { const int8x16_t wa = vld1q_s8(w), wb = vld1q_s8(w + 16), wc = vld1q_s8(w + 32), wd = vld1q_s8(w + 48); w += 64; ROW(0, l) ROW(1, l) ROW(2, l) ROW(3, l) }
#define ROWS(x) const int8x16_t v0 = vld1q_s8(x), v1 = vld1q_s8(x + x1), v2 = vld1q_s8(x + x2), v3 = vld1q_s8(x + x3);
#define OUT(r) vst1q_s32(d[r], a##r); vst1q_s32(d[r] + 4, b##r); vst1q_s32(d[r] + 8, c##r); vst1q_s32(d[r] + 12, e##r);
        EACH4(VARS)
        for (; n > 3; n -= 4, x += 16) { ROWS(x) STEP(0) STEP(1) STEP(2) STEP(3) }
        if (n) { ROWS(x) STEP(0) if (n > 1) STEP(1) if (n > 2) STEP(2) }
        EACH4(OUT)
#undef VARS
#undef ROW
#undef ROWS
#undef STEP
#undef DOT
#undef OUT
        return;
    }
    const int r4[4] = {0, x1, x2, x3}; memset(d, 0, 64 * sizeof(int32_t));
    for (int e; n > 0; n -= e, w += 64 * e, x += 4 * e) {
        e = n < block ? n : block;
        for (int o = 0; o < 16; o += 8) for (int r = 0; r < 4; r += 2) {                        /* 8 outputs, 2 rows */
#define VARS(r) int16x8_t a##r = vdupq_n_s16(0), b##r = a##r, c##r = a##r, e##r = a##r;
#define ROW(r) { const int8x16_t v = vreinterpretq_s8_s32(vld1q_dup_s32((const int32_t *)(const void *)(x + r4[r##_] + 4 * i))); \
        a##r = vmlal_s8(a##r, vget_low_s8(wa), vget_low_s8(v)); b##r = vmlal_high_s8(b##r, wa, v); c##r = vmlal_s8(c##r, vget_low_s8(wb), vget_low_s8(v)); e##r = vmlal_high_s8(e##r, wb, v); }
#define OUT(r) { int32_t *y = d[r##_] + o; vst1q_s32(y, vaddq_s32(vld1q_s32(y), vpaddq_s32(vpaddlq_s16(a##r), vpaddlq_s16(b##r)))); vst1q_s32(y + 4, vaddq_s32(vld1q_s32(y + 4), vpaddq_s32(vpaddlq_s16(c##r), vpaddlq_s16(e##r)))); }
            const int p_ = r, q_ = r + 1; VARS(p) VARS(q)
            for (int i = 0; i < e; i++) { const int8x16_t wa = vld1q_s8(w + 64 * i + 2 * o * 2), wb = vld1q_s8(w + 64 * i + 2 * o * 2 + 16); ROW(p) ROW(q) }
            OUT(p) OUT(q)
#undef VARS
#undef ROW
#undef OUT
        }
    }
}
#define KF_W 4
#define KF_TARGET
#include "kt_simd.inc"
#undef KF_TARGET
#undef KF_W
#define KF(f, ...) kf4_##f(__VA_ARGS__)
#if defined(__linux__) && !defined(__ARM_FEATURE_DOTPROD)
#include <sys/auxv.h>
#elif defined(__APPLE__) && !defined(__ARM_FEATURE_DOTPROD)
#include <sys/types.h>
#include <sys/sysctl.h>
#endif
static void kf_cpu(void) {
#if defined(KT_FAST_BASE)                                                  /* for tests: as on the oldest processors */
    kf_sdot = 0;
#elif defined(__ARM_FEATURE_DOTPROD)
    kf_sdot = 1;
#elif defined(__linux__)
    kf_sdot = (getauxval(16) >> 20) & 1;                                    /* AT_HWCAP, HWCAP_ASIMDDP */
#elif defined(__APPLE__)
    int v = 0; size_t n = sizeof v; kf_sdot = !sysctlbyname("hw.optional.arm.FEAT_DotProd", &v, &n, NULL, 0) && v;
#endif
}
#elif defined(__wasm__)
#include <wasm_simd128.h>
typedef v128_t kf_m4;
#define KF_PLACES(i, v) const vi i = v
#define KF_BIAS 0
#define KF_STEP 2
static int16_t kf_xw[(KW + 3) * EMAX] __attribute__((aligned(16)));
static inline void kf4_narrow(int8_t *q, v128_t a, v128_t b, v128_t c, v128_t d) { wasm_v128_store(q, wasm_i8x16_narrow_i16x8(wasm_i16x8_narrow_i32x4(a, b), wasm_i16x8_narrow_i32x4(c, d))); }
static inline void kf4_widen(int n) { for (int i = 0; i < n; i += 8) wasm_v128_store(kf_xw + i, wasm_i16x8_load8x8(kf_xq + i)); }
static void kf4_dot(const uint8_t *w, int x0, int x1, int x2, int x3, int n, int block, int32_t (*d)[16]) {
    const int16_t *x = kf_xw + x0; (void)block; x0 = 0;
    for (int o = 0; o < 16; o += 8) {
#define VARS(r) v128_t a##r = wasm_i32x4_splat(0), b##r = a##r;
#define ROW(r) { const v128_t v = wasm_v128_load32_splat(x + x##r + 2 * i); a##r = wasm_i32x4_add(a##r, wasm_i32x4_dot_i16x8(wa, v)); b##r = wasm_i32x4_add(b##r, wasm_i32x4_dot_i16x8(wb, v)); }
#define OUT(r) wasm_v128_store(d[r] + o, a##r); wasm_v128_store(d[r] + o + 4, b##r);
        VARS(0) VARS(1) VARS(2) VARS(3)
        for (int i = 0; i < 2 * n; i++) { const v128_t v8 = wasm_v128_load(w + 32 * i + 2 * o), wa = wasm_i16x8_extend_low_i8x16(v8), wb = wasm_i16x8_extend_high_i8x16(v8); ROW(0) ROW(1) ROW(2) ROW(3) }
        OUT(0) OUT(1) OUT(2) OUT(3)
#undef VARS
#undef ROW
#undef OUT
    }
}
#define KF_W 4
#define KF_TARGET
#define KF_WIDEN(n) kf4_widen(n)
#include "kt_simd.inc"
#undef KF_WIDEN
#undef KF_TARGET
#undef KF_W
#define KF(f, ...) kf4_##f(__VA_ARGS__)
static void kf_cpu(void) {}
#else
#include <immintrin.h>
#include <cpuid.h>
typedef __m128i kf_m4;
/* through memory: loads are cheaper here than taking a vector apart */
#define KF_PLACES(i, v) int32_t i[KF_W] __attribute__((aligned(32))); *(vi *)(void *)i = v; __asm__("" : "+m"(i))
#define KF_BIAS 1                                                       /* weights plus 4 or 8, so that they are unsigned; the sum of the inputs takes it out again */
static int kf_avx2;
#define KF_STEP (kf_avx2 ? 4 : 2)
static int16_t kf_xw[(KW + 3) * EMAX] __attribute__((aligned(16)));
static inline void kf4_narrow(int8_t *q, __m128i a, __m128i b, __m128i c, __m128i d) { _mm_storeu_si128((__m128i *)(void *)q, _mm_packs_epi16(_mm_packs_epi32(a, b), _mm_packs_epi32(c, d))); }
static inline void kf4_widen(int n) { for (int i = 0; i < n; i += 16) { const __m128i x = _mm_load_si128((const __m128i *)(const void *)(kf_xq + i)), s = _mm_cmpgt_epi8(_mm_setzero_si128(), x); _mm_store_si128((__m128i *)(void *)(kf_xw + i), _mm_unpacklo_epi8(x, s)); _mm_store_si128((__m128i *)(void *)(kf_xw + i + 8), _mm_unpackhi_epi8(x, s)); } }
/* SSE2: two inputs a step, 32 bytes of weights */
static void kf4_dot(const uint8_t *w, int x0, int x1, int x2, int x3, int n, int block, int32_t (*d)[16]) {
    const int16_t *x = kf_xw + x0; const __m128i zero = _mm_setzero_si128(); (void)block;
    for (int o = 0; o < 16; o += 8) {
#define VARS(r) __m128i a##r = zero, b##r = zero;
#define ROW(r) { int32_t t; memcpy(&t, x + x##r + 2 * i, 4); const __m128i v = _mm_shuffle_epi32(_mm_cvtsi32_si128(t), 0); a##r = _mm_add_epi32(a##r, _mm_madd_epi16(wa, v)); b##r = _mm_add_epi32(b##r, _mm_madd_epi16(wb, v)); }
#define OUT(r) _mm_store_si128((__m128i *)(void *)(d[r] + o), a##r); _mm_store_si128((__m128i *)(void *)(d[r] + o + 4), b##r);
        x0 = 0; VARS(0) VARS(1) VARS(2) VARS(3)
        for (int i = 0; i < 2 * n; i++) { const __m128i v8 = _mm_load_si128((const __m128i *)(const void *)(w + 32 * i + 2 * o)), wa = _mm_unpacklo_epi8(v8, zero), wb = _mm_unpackhi_epi8(v8, zero); ROW(0) ROW(1) ROW(2) ROW(3) }
        OUT(0) OUT(1) OUT(2) OUT(3)
#undef VARS
#undef ROW
#undef OUT
    }
}
/* AVX2: four inputs a step, 64 bytes of weights; sums of pairs fit in 16 bits for a block of steps. The empty asm keeps gcc from moving the rows into each other, which costs it a register too many */
__attribute__((target("avx2"))) static inline void kf8_narrow(int8_t *q, __m256i a, __m256i b) { const __m256i s = _mm256_permute4x64_epi64(_mm256_packs_epi32(a, b), 0xD8); _mm_storeu_si128((__m128i *)(void *)q, _mm_packs_epi16(_mm256_castsi256_si128(s), _mm256_extracti128_si256(s, 1))); }
__attribute__((target("avx2"))) static void kf8_dot(const uint8_t *w, int x0, int x1, int x2, int x3, int n, int block, int32_t (*d)[16]) {
    const int8_t *x = kf_xq + x0; const __m256i one = _mm256_set1_epi16(1), zero = _mm256_setzero_si256();
#define SUMS(r) __m256i s##r = zero, t##r = zero;
#define VARS(r) __m256i a##r = zero, b##r = zero;
#define ROW(r) { int32_t t; memcpy(&t, x + x##r, 4); const __m256i v = _mm256_set1_epi32(t); a##r = _mm256_add_epi16(a##r, _mm256_maddubs_epi16(wa, v)); b##r = _mm256_add_epi16(b##r, _mm256_maddubs_epi16(wb, v)); __asm__("" : "+x"(a##r), "+x"(b##r)); }
#define ADD(r) s##r = _mm256_add_epi32(s##r, _mm256_madd_epi16(a##r, one)); t##r = _mm256_add_epi32(t##r, _mm256_madd_epi16(b##r, one));
#define OUT(r) _mm256_store_si256((__m256i *)(void *)d[r], s##r); _mm256_store_si256((__m256i *)(void *)(d[r] + 8), t##r);
    x0 = 0; SUMS(0) SUMS(1) SUMS(2) SUMS(3)
    while (n > 0) {
        VARS(0) VARS(1) VARS(2) VARS(3)
        for (int e = n < block ? n : block; e--; w += 64, x += 4) { const __m256i wa = _mm256_load_si256((const __m256i *)(const void *)w), wb = _mm256_load_si256((const __m256i *)(const void *)(w + 32)); ROW(0) ROW(1) ROW(2) ROW(3) }
        ADD(0) ADD(1) ADD(2) ADD(3) n -= block;
    }
    OUT(0) OUT(1) OUT(2) OUT(3)
#undef SUMS
#undef VARS
#undef ROW
#undef ADD
#undef OUT
}
#define KF_W 4
#define KF_TARGET
#define KF_WIDEN(n) kf4_widen(n)
#include "kt_simd.inc"
#undef KF_TARGET
#undef KF_W
#undef KF_WIDEN
#define KF_W 8
#define KF_TARGET __attribute__((target("avx2")))
#define KF_WIDEN(n) (void)0
#include "kt_simd.inc"
#undef KF_TARGET
#undef KF_W
#define KF(f, ...) (kf_avx2 ? kf8_##f(__VA_ARGS__) : kf4_##f(__VA_ARGS__))
static void kf_cpu(void) {
#if !defined(KT_FAST_BASE) && !(defined(_WIN32) && !defined(__clang__))    /* KT_FAST_BASE, for tests: as on the oldest processors. gcc for Windows does not keep the stack straight for AVX (bug 54412) */
    unsigned a, b, c, d, lo, hi;
    if (!__get_cpuid(1, &a, &b, &c, &d) || !(c >> 27 & 1)) return;         /* the system saves the wide registers */
    __asm__ volatile("xgetbv" : "=a"(lo), "=d"(hi) : "c"(0)); (void)hi;
    if ((lo & 6) == 6 && __get_cpuid_count(7, 0, &a, &b, &c, &d)) kf_avx2 = b >> 5 & 1;
#endif
}
#endif

/* ---- tables, once. The stream is the one of unpack_all() in kt.c, with the coder's state in registers and no branch on the decoded bit, because nobody can predict it.
 * Weights of the matrices go straight to their place in kf_w; kt_ram gets the rest */
typedef struct { const uint8_t *p; uint32_t r, c; } kf_zs;
static inline __attribute__((always_inline)) int kf_sym(kf_zs *z, int bits, uint16_t *t) {
    uint32_t n = 1, r = z->r, c = z->c; const uint8_t *p = z->p;
    for (int i = 0; i < bits; i++) {
        uint16_t *q = t + 2 * n; const uint32_t a = q[0], b = q[1], x = (r >> 16) * ((a + b) >> 1), one = 0u - (uint32_t)(c >= x), up = ~one & 65535;
        q[0] = (uint16_t)(a + (((a ^ up) >> 5 ^ one) - one)); q[1] = (uint16_t)(b + (((b ^ up) >> 7 ^ one) - one));
        c -= x & one; r = x + ((r - 2 * x) & one); n = 2 * n - one;
        while (r < 1u << 24) { r <<= 8; c = c << 8 | *p++; }
    }
    z->r = r; z->c = c; z->p = p; return (int)n - (1 << bits);
}
static void kf_row(kf_zs *from, int bits, uint16_t *t, int8_t *o, int n, int off) {
    kf_zs z = *from;                                                     /* a copy of its own, or every byte written to o would send it back to memory */
    if (bits == 3) for (int i = 0; i < n; i++) o[i] = (int8_t)(kf_sym(&z, 3, t) - off);
    else if (bits == 4) for (int i = 0; i < n; i++) o[i] = (int8_t)(kf_sym(&z, 4, t) - off);
    else for (int i = 0; i < n; i++) o[i] = (int8_t)(kf_sym(&z, bits, t) - off);
    *from = z;
}
static void kf_unpack(void) {
    static const kt_lin *const all[] = {&kt_d_up[0], &kt_d_dn[0], &kt_BH, &kt_BN, &kt_BP, &kt_out, &kt_cin, &kt_a_up[0], &kt_a_dn[0], &kt_fin, &kt_enc_up[0], &kt_enc_up[1], &kt_enc_dn[0], &kt_enc_dn[1]};
    static uint16_t t[1024]; kt_flin *f = kf_lins; uint8_t *at = kf_w; kf_zs z = {kt_z + 4, 0xFFFFFFFFu, (uint32_t)kt_z[0] << 24 | (uint32_t)kt_z[1] << 16 | (uint32_t)kt_z[2] << 8 | kt_z[3]};
    kf_cpu();
    for (size_t i = 0; i < sizeof all / sizeof *all; i++, f++) { f->src = all[i]; f->w = at; f->in = f->src->in; f->out = f->src->out; f->bias = f->src->bits == 3 ? 4 : 8; f->block = f->src->bits == 3 ? 16 : 8; at += P16(f->out) * ((f->in + 3) & ~3); }
    if (at > kf_w + sizeof kf_w) __builtin_trap();
    for (const kt_seg *s = kt_segs; s->bits; s++) {
        const int step = KF_STEP; int8_t row[MX(EMAX, 768) + 16] = {0}; if (s->fresh) for (int i = 0; i < 1024; i++) t[i] = 32768;
        for (f = kf_lins; f->src && !(s->bits < 5 && f->src->w == s->at); f++) {}
        for (int o = 0; o < s->out; o++) {
            if (f->src) {
                const int cols = (s->in + 3) & ~3; uint8_t *p = kf_w + (f->w - kf_w) + (o & ~15) * cols + (o & 15) * step; kf_row(&z, s->bits, t, row, s->in, KF_BIAS ? 0 : f->bias);
                for (int i = 0; i < cols; i += step, p += 16 * step) memcpy(p, row + i, (size_t)step);
            } else if (s->bits > 4) kf_row(&z, s->bits, t, (int8_t *)kt_ram + s->at + o * s->in, s->in, 1 << (s->bits - 1));
            else {                                                              /* the symbols' encodings, three bits, as planes() wants them */
                uint8_t *b = kt_ram + s->at + o * s->in / 128 * 48; kf_row(&z, 3, t, row, s->in, 0);
                for (int i = 0; i < s->in; i++) { const int a = i & 15, g = i >> 4 & 7; b[(i >> 7) * 48 + (g >> 2) * 16 + a] |= (uint8_t)((row[i] & 3) << (2 * (g & 3))); b[(i >> 7) * 48 + 32 + a] |= (uint8_t)((row[i] >> 2) << g); }
            }
        }
    }
}
static void kf_stack_init(const kt_stack *S, int at, int D) {
    static kt_fpass *f = kf_passes; const int8_t *sg = (const int8_t *)kt_ram + S->g; for (int i = 0; i < D; i++) kf_stack[at][i] = (float)sg[i] * S->gs;
    for (const kt_pass *p = S->p; p < S->p + S->n; p++, f++) {
        const int8_t *g = (const int8_t *)kt_ram + p->t + D, *b = g + D, *re = b + D, *w = re + D; f->src = p;
        for (int i = 0; i < D; i++) { f->ts[i] = scale(p->t, i) * p->dss; f->g[i] = (float)g[i] * p->gs; f->b[i] = (float)b[i] * p->bs; f->re[i] = (float)re[i] * p->rs; for (int n = 0; n < p->k; n++) f->w[n][i] = (float)w[i * p->k + n]; }
    }
}
static void kf_init(void) {
    float *sb = kf_sb;
    for (kt_flin *f = kf_lins; f->src; f++) {
        const kt_lin *l = f->src; f->s = sb; f->b = sb += P16(l->out); sb += P16(l->out); if (sb > kf_sb + sizeof kf_sb / sizeof *kf_sb) __builtin_trap();
        for (int o = 0; o < l->out; o++) { f->s[o] = l->s == 0xFFFF ? l->ss : scale(l->s, o) * l->ss; f->b[o] = l->bs != 0.0f ? (float)(int8_t)kt_ram[l->b + o] * l->bs : 0.0f; }
    }
    kf_stack_init(&kt_d, 0, KT_DD); kf_stack_init(&kt_a, 1, KT_DA); kf_stack_init(&kt_enc, 2, KT_DP);
    for (int k = 0; k < KT_NC; k++) kf_bscale[k] = scale(KT_BSCALE, k);
    const int8_t *mt = (const int8_t *)kt_ram + KT_MEANS;
#ifdef __APPLE__
    __asm__("" : "+r"(mt));                                              /* hides the address: Zig 0.14 cannot link the one-byte load that clang makes of it */
#endif
    const float ms[4] = {kt_mHs, kt_mNs, kt_pas, kt_pbs}; for (int m = 0; m < 4; m++) for (int b = 0; b < NB; b++) kf_mean[m][b] = (float)mt[m * NB + b] * ms[m];
    for (int i = 0; i < HOP; i++) kf_hop[i] = (float)i * (1.0f / HOP);
    for (int i = 0; i < NFFT / 4; i++) { int j = 0, v = i; for (int d = 0; d < 5; d++) { j = j << 2 | (v & 3); v >>= 2; } kf_rev[i] = (uint16_t)j; }
    float *w = kf_tw; for (int q = 4; q < NFFT; w += 6 * q, q *= 4) for (int k = 0; k < q; k++) for (int m = 0; m < 3; m++) { const int a = (m + 1) * k * (NFFT / 4 / q); w[2 * m * q + k] = g_sin[a + 256]; w[(2 * m + 1) * q + k] = -g_sin[a]; }
}
