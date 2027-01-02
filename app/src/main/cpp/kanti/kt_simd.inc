/* SPDX-License-Identifier: Apache-2.0
 * kt_fast.inc, once per vector width: KF_W floats at a time. Names become kf4_... or kf8_...
 * Every sum runs in the order of kt.c and no multiply is fused with an add, so the samples are the same to the last bit. */
#define F_(w, n) kf##w##_##n
#define FW(w, n) F_(w, n)
#define F(n) FW(KF_W, n)
#define vf F(vf)
#define vi F(vi)
#define vm F(vm)
#define vd F(vd)
#define vs F(vs)
#define FN KF_TARGET static
#define FI KF_TARGET static inline __attribute__((always_inline, unused))
typedef float vf __attribute__((vector_size(4 * KF_W), aligned(4), may_alias));
typedef int32_t vi __attribute__((vector_size(4 * KF_W), aligned(4), may_alias));
typedef uint32_t vm __attribute__((vector_size(4 * KF_W), aligned(4), may_alias));
typedef double vd __attribute__((vector_size(4 * KF_W)));
typedef int16_t vs __attribute__((vector_size(2 * KF_W), aligned(2), may_alias));
#define VF(p) (*(const vf *)(const void *)(p))
#define PUT(p, v) (*(vf *)(void *)(p) = (v))
#if KF_W == 8
#define ALL(x) {x, x, x, x, x, x, x, x}
#define REV(a) KF_SHUF(vi, a, a, 7, 6, 5, 4, 3, 2, 1, 0)
#else
#define ALL(x) {x, x, x, x}
#define REV(a) KF_SHUF(vi, a, a, 3, 2, 1, 0)
#endif

FI vf F(all)(float x) { const vf v = ALL(x); return v; }
FI vi F(alli)(int32_t x) { const vi v = ALL(x); return v; }
FI vf F(pick)(vi mask, vf a, vf b) { return (vf)((mask & (vi)a) | (~mask & (vi)b)); }
FI vf F(max)(vf a, vf b) { return F(pick)(a > b, a, b); }
FI vf F(min)(vf a, vf b) { return F(pick)(a < b, a, b); }
FI vf F(abs)(vf a) { return (vf)((vi)a & F(alli)(0x7FFFFFFF)); }
FI vf F(flt)(vi a) { return __builtin_convertvector(a, vf); }
FI vi F(round)(vf x) { return (vi)(x + F(all)(12582912.0f)) - F(alli)(0x4B400000); }
FI float F(top)(vf v) { float m = v[0]; for (int i = 1; i < KF_W; i++) if (v[i] > m) m = v[i]; return m; }
FI vf F(exp)(vf x) {
    const vf kf = x * F(all)(1.44269504f); const vi k = F(round)(kf); const vf r = (kf - F(flt)(k)) * F(all)(0.693147182f), one = F(all)(1.0f);
    const vf p = one + r * (one + r * (F(all)(0.5f) + r * (F(all)(0.166666672f) + r * (F(all)(0.0416666679f) + r * F(all)(0.00833333377f)))));
    return p * (vf)((k + F(alli)(127)) << 23);
}
/* a + frac * (b - a) with a = t[i], b = t[i + 1] */
FI vf F(between)(const float *t, vi at, vf frac) {
    KF_PLACES(i, at);
#define AT(n) kf_pair(t + i[n])
#if KF_W == 8
    const vd p = {AT(0), AT(1), AT(4), AT(5)}, q = {AT(2), AT(3), AT(6), AT(7)};
    const vf a = KF_SHUF(vi, (vf)p, (vf)q, 0, 2, 8, 10, 4, 6, 12, 14), b = KF_SHUF(vi, (vf)p, (vf)q, 1, 3, 9, 11, 5, 7, 13, 15);
#else
    const vd p = {AT(0), AT(1)}, q = {AT(2), AT(3)};
    const vf a = KF_SHUF(vi, (vf)p, (vf)q, 0, 2, 4, 6), b = KF_SHUF(vi, (vf)p, (vf)q, 1, 3, 5, 7);
#endif
#undef AT
    return a + (b - a) * frac;
}
FI vf F(s32)(vi p) { return F(between)(g_sin, (p >> 22) & F(alli)(1023), F(flt)(p & F(alli)(0x3FFFFF)) * F(all)(2.38418579e-7f)); }
FI vf F(gelu)(vf u) {
    const vf six = F(all)(6.0f), t = (F(min)(F(max)(u, -six), six) + six) * F(all)(64.0f); const vi i = __builtin_convertvector(t, vi);
    return F(pick)(u >= six, u, (vf)((vi)F(between)(g_gelu, i, t - F(flt)(i)) & (u > -six)));
}

/* ---- matrix products: four rows of eight-bit inputs times 16 outputs at once.
 * tops: the largest absolute value of each input row, if the step before already knows it; with gelu the same for the output goes back in it */
FN void F(quant)(const float *X, int J, int n, int xs, const float *tops) {
    const int st = P16(n);
    for (int j = 0; j < J; j++) {
        const float *x = X + j * xs; int8_t *q = kf_xq + j * st; vf top = F(all)(1e-20f); float m; int i = 0; int32_t sum = 0;
        if (tops) { m = tops[j]; } else {
        for (; i + KF_W <= n; i += KF_W) top = F(max)(F(abs)(VF(x + i)), top);
        for (m = F(top)(top); i < n; i++) { const float a = f_abs(x[i]); if (a > m) m = a; } }
        const float inv = 127.0f * f_recip(m); const vf vinv = F(all)(inv); vi s = F(alli)(0);
#define Q(k) F(round)(VF(x + i + KF_W * (k)) * vinv)
        for (i = 0; i + 16 <= n; i += 16) {
#if KF_W == 8
            const vi a = Q(0), b = Q(1); s += a + b; kf8_narrow(q + i, (__m256i)a, (__m256i)b);
#else
            const vi a = Q(0), b = Q(1), c = Q(2), d = Q(3); s += a + b + (c + d); kf4_narrow(q + i, (kf_m4)a, (kf_m4)b, (kf_m4)c, (kf_m4)d);
#endif
        }
#undef Q
        for (int k = 0; k < KF_W; k++) sum += s[k];
        for (; i < n; i++) { q[i] = (int8_t)f_round(x[i] * inv); sum += q[i]; }
        for (; i < st; i++) q[i] = 0;
        kf_sx[j] = m * (1.0f / 127.0f); kf_sum[j] = sum;
    }
}
FN void F(lin)(const kt_lin *src, const float *X, int J, int xs, float *Y, int ys, int gelu, float *tops) {
    const kt_flin *l = kf_find(src); const int st = P16(l->in), n = (l->in + 3) / 4; int32_t d[4][16] __attribute__((aligned(32))); float t[16];
    F(quant)(X, J, l->in, xs, tops); vf high[KW]; for (int j = 0; j < J; j++) high[j] = F(all)(1e-20f);
    KF_WIDEN(J * st);
    for (int o = 0; o < l->out; o += 16) for (int j = 0; j < J; j += 4) {
        const int k = J - j < 4 ? J - j : 4;
        F(dot)(l->w + o * n * 4, j * st, k > 1 ? st : 0, k > 2 ? 2 * st : 0, k > 3 ? 3 * st : 0, n, l->block, d);
        for (int r = 0; r < k; r++) {
            const vf sx = F(all)(kf_sx[j + r]); const vi off = F(alli)(KF_BIAS * l->bias * kf_sum[j + r]); float *y = o + 16 <= l->out ? Y + (j + r) * ys + o : t;
            for (int i = 0; i < 16; i += KF_W) { vf v = F(flt)(*(const vi *)(const void *)(d[r] + i) - off) * (sx * VF(l->s + o + i)) + VF(l->b + o + i); if (gelu) { v = F(gelu)(v); high[j + r] = F(max)(F(abs)(v), high[j + r]); } PUT(y + i, v); }
            if (y == t) memcpy(Y + (j + r) * ys + o, t, (size_t)(l->out - o) * sizeof *t);
        }
    }
    if (gelu) for (int j = 0; j < J; j++) tops[j] = F(top)(high[j]);
}

/* ---- the passes. Layer norm of J rows, then x * g + b (b may be NULL); eight rows are summed side by side, each in its own order */
FI void F(norm8)(float *x, int J, int D, const float *g, const float *b, float *tops) {
    const float rD = f_recip((float)D); kf_v4 mu[2], va[2]; const float *p[8]; for (int r = 0; r < 8; r++) p[r] = x + (r < J ? r : 0) * D;
    const kf_v4 zero = {0, 0, 0, 0}, r4 = {rD, rD, rD, rD}, e4 = {1e-6f, 1e-6f, 1e-6f, 1e-6f}; mu[0] = mu[1] = va[0] = va[1] = zero;
    kf_v4 c[4], e[4];
    for (int i = 0; i < D; i += 4) { kf_turn(c, p, i); kf_turn(e, p + 4, i); for (int k = 0; k < 4; k++) { mu[0] += c[k]; mu[1] += e[k]; } }
    mu[0] *= r4; mu[1] *= r4;
    for (int i = 0; i < D; i += 4) { kf_turn(c, p, i); kf_turn(e, p + 4, i); for (int k = 0; k < 4; k++) { const kf_v4 u = c[k] - mu[0], w = e[k] - mu[1]; va[0] += u * u; va[1] += w * w; } }
    va[0] = va[0] * r4 + e4; va[1] = va[1] * r4 + e4;
    for (int r = 0; r < J; r++) {
        float *y = x + r * D; const vf m = F(all)(mu[r >> 2][r & 3]), s = F(all)(f_rsqrt(va[r >> 2][r & 3])); vf high = F(all)(1e-20f);
        for (int i = 0; i < D; i += KF_W) { vf v = (VF(y + i) - m) * s * VF(g + i); if (b) { v += VF(b + i); high = F(max)(F(abs)(v), high); } PUT(y + i, v); } if (b) tops[r] = F(top)(high);
    }
}
FN void F(norm)(float *x, int J, int D, const float *g, const float *b, float *tops) { for (int j = 0; j < J; j += 8) F(norm8)(x + j * D, J - j < 8 ? J - j : 8, D, g, b, tops + j); }
FN void F(pass)(const kt_stack *S, const kt_pass *p, const float *x, float *y, int J, int D) {
    const kt_fpass *q = kf_passes; while (q->src != p) q++;
    const int k = p->k, dD = p->d * D, E = S->up[p->u].out;
    for (int j = 0; j < J; j++) {
        const float *r = x + j * D - k / 2 * dD; float *t = g_t + j * D;
        for (int i = 0; i < D; i += KF_W) { vf v = VF(q->w[0] + i) * VF(r + i); for (int n = 1; n < k; n++) v += VF(q->w[n] + i) * VF(r + n * dD + i); PUT(t + i, v * VF(q->ts + i)); }
    }
    float tops[KW]; F(norm)(g_t, J, D, q->g, q->b, tops);
    F(lin)(S->up + p->u, g_t, J, D, g_h, E, 1, tops);
    F(lin)(S->dn + p->u, g_h, J, E, g_t, D, 0, tops);
    for (int j = 0; j < J * D; j += D) for (int i = 0; i < D; i += KF_W) PUT(y + j + i, VF(x + j + i) + VF(g_t + j + i) * VF(q->re + i));
}

/* ---- the sound half. FFT as in kt_math.inc, from (sr, si) to (re, im): the first stage turns four columns at a time, which also sorts the input;
 * sines and cosines of a stage lie in six rows, in the order they are read */
#define FLY(V, W) for (int k = 0; k < q; k += W) { \
        float *pr = re + b + k, *pi = im + b + k; \
        const V a0r = V##_(pr), a0i = V##_(pi), x1r = V##_(pr + q), x1i = V##_(pi + q), x2r = V##_(pr + 2 * q), x2i = V##_(pi + 2 * q), x3r = V##_(pr + 3 * q), x3i = V##_(pi + 3 * q); \
        const V w1r = V##_(w + k), w1i = V##_(w + q + k), w2r = V##_(w + 2 * q + k), w2i = V##_(w + 3 * q + k), w3r = V##_(w + 4 * q + k), w3i = V##_(w + 5 * q + k); \
        const V b1r = x1r * w1r - x1i * w1i, b1i = x1r * w1i + x1i * w1r, b2r = x2r * w2r - x2i * w2i, b2i = x2r * w2i + x2i * w2r, b3r = x3r * w3r - x3i * w3i, b3i = x3r * w3i + x3i * w3r; \
        const V t0r = a0r + b2r, t0i = a0i + b2i, t1r = a0r - b2r, t1i = a0i - b2i, t2r = b1r + b3r, t2i = b1i + b3i, t3r = b1r - b3r, t3i = b1i - b3i; \
        V##_(pr) = t0r + t2r; V##_(pi) = t0i + t2i; V##_(pr + 2 * q) = t0r - t2r; V##_(pi + 2 * q) = t0i - t2i; V##_(pr + q) = t1r + t3i; V##_(pi + q) = t1i - t3r; V##_(pr + 3 * q) = t1r - t3i; V##_(pi + 3 * q) = t1i + t3r; }
#define kf_v4_(p) (*(kf_v4 *)(void *)(p))
#define vf_(p) (*(vf *)(void *)(p))
FN void F(fft)(float *sr, float *si, float *re, float *im) {
    enum { N4 = NFFT / 4 };
    for (int k = 0; k < N4; k += 4) {
        const kf_v4 a0r = kf_v4_(sr + k), a0i = kf_v4_(si + k), b1r = kf_v4_(sr + k + N4), b1i = kf_v4_(si + k + N4), b2r = kf_v4_(sr + k + 2 * N4), b2i = kf_v4_(si + k + 2 * N4), b3r = kf_v4_(sr + k + 3 * N4), b3i = kf_v4_(si + k + 3 * N4);
        const kf_v4 t0r = a0r + b2r, t0i = a0i + b2i, t1r = a0r - b2r, t1i = a0i - b2i, t2r = b1r + b3r, t2i = b1i + b3i, t3r = b1r - b3r, t3i = b1i - b3i;
        kf_v4 cr[4], ci[4], o[4]; cr[0] = t0r + t2r; cr[1] = t1r + t3i; cr[2] = t0r - t2r; cr[3] = t1r - t3i; ci[0] = t0i + t2i; ci[1] = t1i - t3r; ci[2] = t0i - t2i; ci[3] = t1i + t3r;
        kf_turn4(o, cr); for (int l = 0; l < 4; l++) kf_v4_(re + kf_rev[k + l]) = o[l];
        kf_turn4(o, ci); for (int l = 0; l < 4; l++) kf_v4_(im + kf_rev[k + l]) = o[l];
    }
    const float *w = kf_tw; int q = 4;
    for (int b = 0; b < NFFT; b += 16) FLY(kf_v4, 4)
    for (w += 24, q = 16; q < NFFT; w += 6 * q, q *= 4) for (int b = 0; b < NFFT; b += 4 * q) FLY(vf, KF_W)
}
/* the spectra A, B (NB places, padded) of two real frames -> one complex input; imaginary parts NULL: real, even spectra */
FI void F(join)(const float *Ar, const float *Ai, const float *Br, const float *Bi, float *re, float *im) {
    re[0] = Ar[0]; im[0] = Br[0];
    for (int k = 1; k < NB; k += KF_W) {
        const vf ar = VF(Ar + k), br = VF(Br + k); const int m = NFFT - k - KF_W + 1;
        if (Ai) { const vf ai = VF(Ai + k), bi = VF(Bi + k), p = ar - bi, q = ai + br, r = ar + bi, s = br - ai; PUT(re + m, REV(r)); PUT(im + m, REV(s)); PUT(re + k, p); PUT(im + k, q); }
        else { PUT(re + m, REV(ar)); PUT(im + m, REV(br)); PUT(re + k, ar); PUT(im + k, br); }
    }
    re[NFFT / 2] = Ar[NFFT / 2]; im[NFFT / 2] = Br[NFFT / 2];
}
/* one hop of source, as source() in kt.c */
FN void F(source)(int i0, int i1, int s0, int s1) {
    const float f0 = hz[i0 & 255], f1 = hz[i1 & 255]; const int u0 = vu[i0 & 255], u1 = vu[i1 & 255], n = s1 - s0, at = (s0 + HOP / 2) % HOP;
    float f[HOP + 8]; int32_t ph[HOP + 8]; int16_t sh[HOP + 8];
    for (int i = 0; i < n; i += KF_W) { const vf v = F(all)(f0) + F(all)(f1 - f0) * VF(kf_hop + at + i), lo = F(all)(40.0f), x = F(pick)(v < lo, lo, v); PUT(f + i, x); *(vi *)(void *)(ph + i) = F(round)(x * F(all)(2796.20264f)) << 6; }
    uint32_t p = Q.ph, rs = Q.rs;
    for (int i = 0; i < n; i++) { p += (uint32_t)ph[i]; ph[i] = (int32_t)p; rs = rs * 1664525u + 1013904223u; r_sn[(s0 + i) & KT_SRC_MASK] = (int16_t)((int32_t)rs >> 16); }
    Q.ph = p; Q.rs = rs;
    if (!(u0 | u1)) { for (int i = 0; i < n; i++) r_sh[(s0 + i) & KT_SRC_MASK] = 0; return; }
    /* K, the highest harmonic up to 11 kHz, only falls while the pitch rises: count from the lowest K of this hop */
    float a = f[0], b = f[n - 1]; if (a > b) { const float t = a; a = b; b = t; }
    int lo = 1, hi; while (lo < 120 && b * (float)(lo + 1) <= 11000.0f) lo++;
    hi = lo; while (hi < 120 && a * (float)(hi + 1) <= 11000.0f) hi++;
    for (int i = 0; i < n; i += KF_W) {
        const vf x = VF(f + i), w = VF(kf_hop + at + i); const vi P = *(const vi *)(const void *)(ph + i), h = (P >> 1) & F(alli)(0x7FFFFFFF);
        vi K = F(alli)(lo); for (int k = lo + 1; k <= hi; k++) K -= (vi)(x * F(all)((float)k) <= F(all)(11000.0f));
        const vf fK = F(flt)(K), half = F(all)(0.5f) * fK, c = F(all)(1.5f); vf y = (vf)(F(alli)(0x5F3759DF) - (((vi)fK >> 1) & F(alli)(0x7FFFFFFF)));
        for (int k = 0; k < 3; k++) y = y * (c - half * y * y);
        const vf d = F(s32)(h), two = F(all)(2.0f); vf q = (vf)(F(alli)(0x7EF311C7) - (vi)d); for (int k = 0; k < 3; k++) q = q * (two - d * q);
        const vm hK = (vm)h * (vm)K; const vf main = F(s32)((vi)hK) * F(s32)((vi)(hK + (vm)h)) * q,     /* wraps round, as in kt.c */
                 small = F(flt)(P) * F(all)(1.46291804e-9f) * F(flt)((K * (K + 1)) >> 1);
        vf v = F(pick)(d > F(all)(1e-3f), main, small); v *= y * F(all)(SRC) * (F(all)((float)u0) + F(all)((float)(u1 - u0)) * w);
        *(vs *)(void *)(sh + i) = __builtin_convertvector(F(round)(v * F(all)(0.5f)), vs);
    }
    for (int i = 0; i < n; i++) r_sh[(s0 + i) & KT_SRC_MASK] = sh[i];
}
/* windowed source frame */
FI void F(fill)(const int16_t *s, float g, float *dst) {
    for (int i = 0; i < WIN; i += KF_W) PUT(dst + i, __builtin_convertvector(*(const vs *)(const void *)(s + i), vf) * F(all)(g) * VF(g_win + i));
}
FN void F(emit)(int j) {
    const int s = j * HOP - WIN / 2; if (j < 4 || j > Q.T || s + HOP > Q.n - Q.rest) { emit(j); return; }
    int16_t pcm[HOP];
    for (int i = 0; i < HOP; i += KF_W) {
        vi c = F(round)(VF(g_ola + i) * F(all)(1.0f / 1.5f) * F(all)(KT_GAIN * 32768.0f)); const vi hi = F(alli)(32767), lo = F(alli)(-32768);
        c = (vi)F(pick)(c > hi, (vf)hi, (vf)c); c = (vi)F(pick)(c < lo, (vf)lo, (vf)c); *(vs *)(void *)(pcm + i) = __builtin_convertvector(c, vs);
    }
    Q.out(pcm, HOP, Q.user); Q.done += HOP;
    memmove(g_ola, g_ola + HOP, (WIN - HOP) * sizeof(float)); memset(g_ola + WIN - HOP, 0, HOP * sizeof(float));
}
FN void F(sound)(int j0, int n, int last, const float *C) {
    static float x[8 * KT_NC], aH[8][KF_NB], aN[8][KF_NB], rp[8][KF_NB], ph[2][KF_NB], Y[4][KF_NB], re[NFFT], im[NFFT]; static int16_t sh[8][WIN], sn[WIN]; int v[9] = {0}, any = 0;
    int need = (j0 + n - 1) * HOP + WIN / 2; if (need > Q.n || last) need = Q.n;
    while (Q.src < need) { int i0 = Q.src < HOP / 2 ? 0 : (Q.src - HOP / 2) / HOP, i1 = i0 + 1 < Q.T ? i0 + 1 : Q.T - 1, e = (i0 + 1) * HOP + HOP / 2; if (Q.src < HOP / 2) { i1 = 0; e = HOP / 2; } if (e > need) e = need; F(source)(i0, i1, Q.src, e); Q.src = e; }
    for (int r = 0; r < n; r++) {
        any |= v[r] = kf_take(r_sh, j0 + r, sh[r]);
        for (int k = 0; k < KT_NC; k += KF_W) PUT(x + r * KT_NC + k, VF(C + r * KT_NC + k) * VF(kf_bscale + k) * F(all)(kt_bss));
    }
    const vf six = F(all)(6.0f), low = F(all)(-12.0f);
    F(lin)(&kt_BN, x + KT_RH, n, KT_NC, aN[0], KF_NB, 0, NULL);
    for (int r = 0; r < n; r++) for (int b = 0; b < NB; b += KF_W) PUT(aN[r] + b, F(min)(VF(aN[r] + b) + VF(kf_mean[1] + b), six));
    if (any) {
        F(lin)(&kt_BH, x, n, KT_NC, aH[0], KF_NB, 0, NULL); F(lin)(&kt_BP, x + KT_RH + KT_RN, n, KT_NC, rp[0], KF_NB, 0, NULL);
        for (int r = 0; r < n; r++) for (int b = 0; b < NB; b += KF_W) PUT(aH[r] + b, F(max)(F(min)(VF(aH[r] + b) + VF(kf_mean[0] + b), six), low));
        if (n & 1) memset(aH[n], 0, sizeof aH[n]);
    }
    for (int p = 0; p < n; p += 2) {
        const int nr = p + 1 < n ? 2 : 1;
        if (v[p] | v[p + 1]) {                                                             /* phase, as in frames2() */
            F(join)(aH[p], NULL, aH[p + 1], NULL, re, im); F(fft)(im, re, g_fi, g_fr);
            for (int i = 0; i < NFFT / 2; i += KF_W) { const vf w = F(all)(2.0f / NFFT); PUT(g_fr + i, VF(g_fr + i) * w); PUT(g_fi + i, VF(g_fi + i) * w); }
            g_fr[0] *= 0.5f; g_fi[0] *= 0.5f; g_fr[NFFT / 2] *= 1.0f / NFFT; g_fi[NFFT / 2] *= 1.0f / NFFT;
            memset(g_fr + NFFT / 2 + 1, 0, (NFFT / 2 - 1) * sizeof(float)); memset(g_fi + NFFT / 2 + 1, 0, (NFFT / 2 - 1) * sizeof(float));
            F(fft)(g_fr, g_fi, re, im);
            ph[0][0] = ph[1][0] = 0.0f;
            for (int k = 1; k < NB; k += KF_W) {
                const int m = NFFT - k - KF_W + 1; const vf zr = VF(re + k), zi = VF(im + k), cr = REV(VF(re + m)), ci = -REV(VF(im + m));
                PUT(ph[0] + k, F(all)(0.5f) * (zi + ci)); PUT(ph[1] + k, F(all)(-0.5f) * (zr - cr));
            }
            for (int r = 0; r < nr; r++) for (int b = 0; b < NB; b += KF_W) { vf t = VF(ph[r] + b) * VF(kf_mean[2] + b) + VF(kf_mean[3] + b); if (b < KT_NPH) t += VF(rp[p + r] + b); PUT(ph[r] + b, t); }
        }
        for (int r = 0; r < nr; r++) {
            const int on = v[p + r]; enum { PAD = (NFFT - WIN) / 2 };
            memset(g_fr, 0, sizeof g_fr); memset(g_fi, 0, PAD * sizeof(float)); memset(g_fi + NFFT - PAD, 0, PAD * sizeof(float));
            if (on) F(fill)(sh[p + r], 2.0f / (SRC * 256.0f), g_fr + PAD);
            kf_take(r_sn, j0 + p + r, sn); F(fill)(sn, 1.0f / (32768.0f * 256.0f), g_fi + PAD); F(fft)(g_fr, g_fi, re, im);
            /* place 0 stands alone, 1 to 512 go in vectors together with their mirror places */
            for (int k = 1 - KF_W; k < NB; k += KF_W) {
                vf zr, zi, cr, ci; const int e = k < 0, at = e ? 0 : k;
                if (e) { zr = cr = F(all)(re[0]); zi = F(all)(im[0]); ci = -zi; } else { const int m = NFFT - k - KF_W + 1; zr = VF(re + k); zi = VF(im + k); cr = REV(VF(re + m)); ci = -REV(VF(im + m)); }
                const vf h = F(all)(0.5f), g = F(exp)(VF(aN[p + r] + at)); vf yr = g * (h * (zi - ci)), yi = g * (F(all)(-0.5f) * (zr - cr));
                if (on) {
                    const vm a = (vm)F(round)(VF(ph[r] + at) * F(all)(10430.3784f)) << 16; const vf m = F(exp)(VF(aH[p + r] + at)), s = F(s32)((vi)a) * m, c = F(s32)((vi)(a + (vm)F(alli)(0x40000000))) * m, hr = h * (zr + cr), hi = h * (zi + ci);
                    yr += c * hr - s * hi; yi += c * hi + s * hr;
                }
                if (e) { Y[2 * r][0] = yr[0]; Y[2 * r + 1][0] = yi[0]; } else { PUT(Y[2 * r] + k, yr); PUT(Y[2 * r + 1] + k, yi); }
            }
        }
        if (nr == 1) memset(Y[2], 0, 2 * sizeof Y[0]);
        F(join)(Y[0], Y[1], Y[2], Y[3], re, im); F(fft)(im, re, g_fi, g_fr);
        for (int r = 0; r < nr; r++) {
            const float *y = (r ? g_fi : g_fr) + (NFFT - WIN) / 2;
            for (int i = 0; i < WIN; i += KF_W) PUT(g_ola + i, VF(g_ola + i) + VF(y + i) * VF(g_win + i) * F(all)(1.0f / NFFT));
            F(emit)(j0 + p + r);
        }
    }
    if (last) { emit(j0 + n); emit(j0 + n + 1); }
}
#undef ALL
#undef REV
#undef VF
#undef PUT
#undef FLY
#undef vf_
#undef vf
#undef vi
#undef vm
#undef vd
#undef vs
#undef FN
#undef FI
#undef F
#undef FW
#undef F_
