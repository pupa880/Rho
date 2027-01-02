// Adapted from di404/zhima-tts (src/zhima_g2p.cpp).
// Source code licensed under MIT; see LICENSE and MODEL_LICENSE.md in this directory.
#pragma once

#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>

namespace zhima {

#include "zhima_pinyin_table.h"

static constexpr int CDF_TOT = 16384;
static constexpr int MAX_CANDS = 3;

template <typename T>
struct Vec {
    T* d = nullptr;
    int n = 0, cap = 0;

    ~Vec() { std::free(d); }
    Vec() = default;
    Vec(const Vec&) = delete;
    Vec& operator=(const Vec&) = delete;

    void clear() {
        std::free(d);
        d = nullptr;
        n = 0;
        cap = 0;
    }

    void reserve(int c) {
        if (c > cap) {
            int nc = cap ? cap * 2 : 64;
            while (nc < c) nc *= 2;
            d = static_cast<T*>(std::realloc(d, static_cast<size_t>(nc) * sizeof(T)));
            cap = nc;
        }
    }

    void resize(int m) {
        reserve(m);
        if (m > n) std::memset(static_cast<void*>(d + n), 0, static_cast<size_t>(m - n) * sizeof(T));
        n = m;
    }

    void push(T v) {
        if (n == cap) reserve(n + 1);
        d[n++] = v;
    }

    T& operator[](int i) { return d[i]; }
    const T& operator[](int i) const { return d[i]; }
};

static void utf8_to_cp(const char* s, Vec<uint32_t>& out) {
    const uint8_t* p = reinterpret_cast<const uint8_t*>(s);
    while (*p) {
        uint32_t c = *p;
        if (c < 0x80) { out.push(c); p++; }
        else if ((c & 0xE0) == 0xC0 && p[1]) { out.push(((c & 0x1F) << 6) | (p[1] & 0x3F)); p += 2; }
        else if ((c & 0xF0) == 0xE0 && p[1] && p[2]) { out.push(((c & 0x0F) << 12) | ((p[1] & 0x3F) << 6) | (p[2] & 0x3F)); p += 3; }
        else if ((c & 0xF8) == 0xF0 && p[1] && p[2] && p[3]) { out.push(((c & 0x07) << 18) | ((p[1] & 0x3F) << 12) | ((p[2] & 0x3F) << 6) | (p[3] & 0x3F)); p += 4; }
        else p++;
    }
}

static bool is_hanzi(uint32_t c) { return c >= 0x4E00 && c <= 0x9FFF; }
static bool is_digit(uint32_t c) { return c >= '0' && c <= '9'; }
static bool is_alpha(uint32_t c) { return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'); }

static uint32_t ctx_hash16(uint64_t tag, uint32_t cp_p, uint32_t cp_c, uint32_t cp_n) {
    uint64_t h = tag * 0x9E3779B97F4A7C15ULL
               + (static_cast<uint64_t>(cp_p) + 1ULL) * 0xBF58476D1CE4E5B9ULL
               + (static_cast<uint64_t>(cp_c) + 1ULL) * 0x94D049BB133111EBULL
               + (static_cast<uint64_t>(cp_n) + 1ULL) * 0x517CC1B727220A95ULL;
    h ^= h >> 30;
    h *= 0xBF58476D1CE4E5B9ULL;
    h ^= h >> 27;
    h *= 0x94D049BB133111EBULL;
    h ^= h >> 31;
    return static_cast<uint32_t>(h & 0xFFFFu);
}

static uint16_t rd16(const uint8_t* p, int& at) {
    uint16_t v = static_cast<uint16_t>(p[at]) | (static_cast<uint16_t>(p[at + 1]) << 8);
    at += 2;
    return v;
}

static int bsearch_u32(const Vec<uint32_t>& arr, uint32_t key) {
    int l = 0, r = arr.n - 1;
    while (l <= r) {
        int m = (l + r) >> 1;
        uint32_t v = arr[m];
        if (v == key) return m;
        if (v < key) l = m + 1; else r = m - 1;
    }
    return -1;
}

struct BitReader {
    const uint8_t* d = nullptr;
    int bi = 0, nb = 0;

    void init(const uint8_t* data, int nbytes) { d = data; bi = 0; nb = nbytes * 8; }
    int get_bit() {
        if (bi < nb) { int b = (d[bi >> 3] >> (7 - (bi & 7))) & 1; bi++; return b; }
        return 0;
    }
    uint32_t get_bits(int k) {
        uint32_t v = 0;
        for (int i = 0; i < k; i++) v = (v << 1) | static_cast<uint32_t>(get_bit());
        return v;
    }
    void get_gr(int count, int k, uint32_t base, Vec<uint32_t>& out) {
        out.resize(count);
        uint32_t prev = base - 1u;
        for (int i = 0; i < count; i++) {
            uint32_t q = 0;
            while (get_bit() == 1) q++;
            uint32_t r = get_bits(k);
            prev += 1u + ((q << k) | r);
            out[i] = prev;
        }
    }
};

static void build_cdf_from_w(const double* w, int n, int64_t* cdf) {
    double tot = 0.0;
    for (int i = 0; i < n; i++) tot += w[i];
    int64_t csum = 0;
    int best = 0;
    Vec<int64_t> f;
    f.resize(n);
    for (int i = 0; i < n; i++) {
        double p = (tot > 0.0) ? (w[i] / tot) : (1.0 / static_cast<double>(n));
        int64_t c = static_cast<int64_t>(std::llround(p * static_cast<double>(CDF_TOT - n)));
        if (c < 1) c = 1;
        f[i] = c;
        csum += c;
        if (c > f[best]) best = i;
    }
    f[best] += static_cast<int64_t>(CDF_TOT) - csum;
    if (f[best] < 1) {
        csum = 0;
        best = 0;
        for (int i = 0; i < n; i++) {
            if (f[i] < 1) f[i] = 1;
            csum += f[i];
            if (f[i] > f[best]) best = i;
        }
        f[best] += static_cast<int64_t>(CDF_TOT) - csum;
    }
    cdf[0] = 0;
    for (int i = 0; i < n; i++) cdf[i + 1] = cdf[i] + f[i];
}

static void build_u8_cdf(const uint8_t* q, int n, int64_t* cdf) {
    double w[16];
    for (int i = 0; i < n; i++) {
        double v = static_cast<double>(q[i]);
        w[i] = v * v;
    }
    build_cdf_from_w(w, n, cdf);
}

static void build_nibble_cdf(const uint8_t* q, int n, int64_t* cdf) {
    Vec<double> w;
    w.resize(n);
    for (int i = 0; i < n; i++) {
        uint8_t b = q[i >> 1];
        int v = (i & 1) ? ((b >> 4) & 0x0F) : (b & 0x0F);
        if (v < 1) v = 1;
        w[i] = std::pow(static_cast<double>(v), 2.2);
    }
    build_cdf_from_w(w.d, n, cdf);
}

struct ArithDec {
    const uint8_t* d = nullptr;
    int bi = 0, nb = 0;
    int64_t lo = 0, hi = 0, val = 0;

    int next_bit() {
        if (bi < nb) { int b = (d[bi >> 3] >> (7 - (bi & 7))) & 1; bi++; return b; }
        return 0;
    }
    void init(const uint8_t* data, int nbytes) {
        d = data; bi = 0; nb = nbytes * 8;
        lo = 0; hi = (1LL << 30) - 1; val = 0;
        for (int i = 0; i < 30; i++) val = (val << 1) | static_cast<int64_t>(next_bit());
    }
    int decode(const int64_t* cdf, int n) {
        constexpr int64_t HALF = 1LL << 29, QTR = 1LL << 28;
        int64_t rng = hi - lo + 1;
        int64_t scaled = ((val - lo + 1) * CDF_TOT - 1) / rng;
        int l = 0, r = n - 1;
        while (l < r) {
            int m = (l + r + 1) >> 1;
            if (cdf[m] <= scaled) l = m; else r = m - 1;
        }
        hi = lo + (rng * cdf[l + 1]) / CDF_TOT - 1;
        lo = lo + (rng * cdf[l]) / CDF_TOT;
        for (;;) {
            if (hi < HALF) {
            } else if (lo >= HALF) {
                val -= HALF; lo -= HALF; hi -= HALF;
            } else if (lo >= QTR && hi < 3 * QTR) {
                val -= QTR; lo -= QTR; hi -= QTR;
            } else break;
            lo <<= 1;
            hi = (hi << 1) | 1;
            val = (val << 1) | static_cast<int64_t>(next_bit());
        }
        return l;
    }
};

struct G2PModel {
    Vec<uint32_t> cps, ov2_keys, ov3_keys;
    Vec<uint8_t> ov3_vals, k_nc;
    Vec<int> k_off;
    Vec<uint16_t> k_py;
    Vec<uint8_t> k_tone;
    bool loaded = false;

    void clear() {
        cps.clear(); ov2_keys.clear(); ov3_keys.clear();
        ov3_vals.clear(); k_nc.clear(); k_off.clear(); k_py.clear(); k_tone.clear();
        loaded = false;
    }

    bool load_mem(const uint8_t* dp, int sz) {
        clear();
        if (!dp || sz < 24 || std::memcmp(dp, "ZG2U", 4) != 0) return false;
        int at = 4;
        int n_k = rd16(dp, at);
        int n_ov2 = rd16(dp, at);
        int n_ov3 = rd16(dp, at);
        int n_gr = rd16(dp, at);
        int k_cp = dp[at++], k_ov2 = dp[at++], k_ov3 = dp[at++];

        const uint8_t* nc_q = dp + at; at += MAX_CANDS;
        const uint8_t* t_q = dp + at; at += 5;
        int py_nib_len = (N_PY + 1) >> 1;
        const uint8_t* py_q = dp + at; at += py_nib_len;
        const uint8_t* gr_p = dp + at; at += n_gr;
        if (at > sz) return false;

        BitReader br;
        br.init(gr_p, n_gr);
        br.get_gr(n_k, k_cp, 0x4E00u, cps);
        br.get_gr(n_ov2, k_ov2, 0u, ov2_keys);
        br.get_gr(n_ov3, k_ov3, 0u, ov3_keys);
        ov3_vals.resize(n_ov3);
        for (int i = 0; i < n_ov3; i++) ov3_vals[i] = static_cast<uint8_t>(br.get_bits(2));

        int64_t nc_cdf[MAX_CANDS + 1], t_cdf[6];
        Vec<int64_t> py_cdf;
        py_cdf.resize(N_PY + 1);
        build_u8_cdf(nc_q, MAX_CANDS, nc_cdf);
        build_u8_cdf(t_q, 5, t_cdf);
        build_nibble_cdf(py_q, N_PY, py_cdf.d);

        ArithDec ad;
        ad.init(dp + at, sz - at);
        k_nc.resize(n_k);
        k_off.resize(n_k);
        int n_ent = 0;
        for (int i = 0; i < n_k; i++) {
            k_off[i] = n_ent;
            uint8_t nc = static_cast<uint8_t>(ad.decode(nc_cdf, MAX_CANDS) + 1);
            k_nc[i] = nc;
            n_ent += nc;
        }
        k_py.resize(n_ent);
        k_tone.resize(n_ent);
        for (int i = 0; i < n_ent; i++) k_py[i] = static_cast<uint16_t>(ad.decode(py_cdf.d, N_PY));
        for (int i = 0; i < n_ent; i++) k_tone[i] = static_cast<uint8_t>(ad.decode(t_cdf, 5) + 1);
        loaded = true;
        return true;
    }
};

struct Syl {
    const char* py;
    uint8_t tone;
    uint8_t sep; // 0=none, 1='_', 2='?', 3='!'
};

static const char* const DIGIT_PY[10] = {"ling","yi","er","san","si","wu","liu","qi","ba","jiu"};
static const uint8_t DIGIT_T[10] = {2, 1, 4, 1, 4, 3, 4, 1, 1, 3};

static void emit_digit(int d, Vec<Syl>& out) {
    if (d >= 0 && d <= 9) out.push({DIGIT_PY[d], DIGIT_T[d], 0});
}

static void emit_int_mandarin(uint64_t n, Vec<Syl>& out) {
    if (n == 0) { emit_digit(0, out); return; }
    int num_start = out.n;
    auto emit_4 = [&](uint64_t v, bool lead_zero) {
        int seg_start = out.n;
        bool need_zero = lead_zero;
        const uint64_t units[4] = {1000, 100, 10, 1};
        const char* upy[4] = {"qian", "bai", "shi", ""};
        const uint8_t ut[4] = {1, 3, 2, 0};
        for (int i = 0; i < 4; i++) {
            uint64_t q = v / units[i];
            v %= units[i];
            if (q > 0) {
                if (need_zero) { emit_digit(0, out); need_zero = false; }
                if (!(i == 2 && q == 1 && !lead_zero && out.n == num_start)) emit_digit(static_cast<int>(q), out);
                if (ut[i]) out.push({upy[i], ut[i], 0});
            } else {
                need_zero = (out.n > seg_start);
            }
        }
    };
    if (n >= 100000000ULL) {
        emit_4(n / 100000000ULL, false);
        out.push({"yi", 4, 0});
        n %= 100000000ULL;
        if (n > 0 && n < 10000000ULL) emit_digit(0, out);
    }
    if (n >= 10000ULL) {
        emit_4(n / 10000ULL, false);
        out.push({"wan", 4, 0});
        n %= 10000ULL;
        if (n > 0 && n < 1000ULL) emit_digit(0, out);
    }
    if (n > 0) {
        if (n >= 10 && n <= 19 && out.n == num_start) {
            out.push({"shi", 2, 0});
            if (n > 10) emit_digit(static_cast<int>(n - 10), out);
        } else {
            emit_4(n, false);
        }
    }
}

static void emit_ascii_letter(char ch, Vec<Syl>& out) {
    char c = (ch >= 'a' && ch <= 'z') ? static_cast<char>(ch - 32) : ch;
    struct LMap { char c; const char* py1; uint8_t t1; const char* py2; uint8_t t2; };
    static const LMap LMAPS[26] = {
        {'A',"ei",1,nullptr,0}, {'B',"bi",4,nullptr,0}, {'C',"xi",1,nullptr,0}, {'D',"di",4,nullptr,0},
        {'E',"yi",4,nullptr,0}, {'F',"ai",4,"fu",5}, {'G',"ji",4,nullptr,0}, {'H',"ei",1,"chi",5},
        {'I',"ai",4,nullptr,0}, {'J',"zhei",4,nullptr,0}, {'K',"kei",1,nullptr,0}, {'L',"ai",4,"er",5},
        {'M',"ai",4,"mu",5}, {'N',"en",1,nullptr,0}, {'O',"ou",1,nullptr,0}, {'P',"pi",4,nullptr,0},
        {'Q',"qiu",1,nullptr,0}, {'R',"a",4,"er",5}, {'S',"ai",4,"si",5}, {'T',"ti",4,nullptr,0},
        {'U',"you",1,nullptr,0}, {'V',"wei",4,nullptr,0}, {'W',"da",4,"bu",5}, {'X',"ai",4,"ke",5},
        {'Y',"wai",1,nullptr,0}, {'Z',"zei",4,nullptr,0},
    };
    if (c >= 'A' && c <= 'Z') {
        const auto& m = LMAPS[c - 'A'];
        out.push({m.py1, m.t1, 0});
        if (m.py2) out.push({m.py2, m.t2, 0});
    }
}

static bool ascii_match_ci(const Vec<uint32_t>& s, int i, const char* pat) {
    int k = 0;
    while (pat[k]) {
        if (i + k >= s.n) return false;
        uint32_t c = s[i + k];
        if (c >= 'a' && c <= 'z') c -= 32;
        if (c != static_cast<uint32_t>(static_cast<unsigned char>(pat[k]))) return false;
        k++;
    }
    if (i + k < s.n && is_alpha(s[i + k])) return false;
    return true;
}

static bool convert(const G2PModel& M, const char* text, std::string& out_pinyin) {
    out_pinyin.clear();
    if (!M.loaded || !text || !*text) return false;

    Vec<uint32_t> raw, s;
    utf8_to_cp(text, raw);
    for (int i = 0; i < raw.n; i++) {
        uint32_t c = raw[i];
        if (c >= 0xFF10 && c <= 0xFF19) c = c - 0xFF10 + '0';
        else if (c >= 0xFF21 && c <= 0xFF3A) c = c - 0xFF21 + 'A';
        else if (c >= 0xFF41 && c <= 0xFF5A) c = c - 0xFF41 + 'a';
        s.push(c);
    }

    Vec<Syl> syls;
    for (int i = 0; i < s.n; ) {
        uint32_t c = s[i];
        if (c == 0x3001 || c == 0xFF0C || c == ',' || c == 0x3002 || c == '.' ||
            c == 0xFF1B || c == ';' || c == 0xFF1A || c == ':') {
            if (syls.n > 0 && syls[syls.n - 1].sep == 0) syls[syls.n - 1].sep = 1;
            i++;
            continue;
        }
        if (c == '?' || c == 0xFF1F) { if (syls.n > 0) syls[syls.n - 1].sep = 2; i++; continue; }
        if (c == '!' || c == 0xFF01) { if (syls.n > 0) syls[syls.n - 1].sep = 3; i++; continue; }
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == 0x3000) { i++; continue; }

        if (is_digit(c)) {
            int j = i;
            uint64_t val = 0;
            while (j < s.n && is_digit(s[j])) { val = val * 10ULL + static_cast<uint64_t>(s[j] - '0'); j++; }
            bool has_dot = (j + 1 < s.n && s[j] == '.' && is_digit(s[j + 1]));
            bool is_year = (j - i == 4 && !has_dot && j < s.n && s[j] == 0x5E74);
            if (is_year) {
                for (int k = i; k < j; k++) emit_digit(static_cast<int>(s[k] - '0'), syls);
            } else {
                int pct_pos = j;
                if (has_dot) {
                    pct_pos = j + 1;
                    while (pct_pos < s.n && is_digit(s[pct_pos])) pct_pos++;
                }
                bool is_pct = (pct_pos < s.n && s[pct_pos] == '%');
                if (is_pct) {
                    syls.push({"bai", 3, 0});
                    syls.push({"fen", 1, 0});
                    syls.push({"zhi", 1, 0});
                }
                if (j - i <= 12) emit_int_mandarin(val, syls);
                else for (int k = i; k < j; k++) emit_digit(static_cast<int>(s[k] - '0'), syls);
                if (has_dot) {
                    syls.push({"dian", 3, 0});
                    int k = j + 1;
                    while (k < s.n && is_digit(s[k])) { emit_digit(static_cast<int>(s[k] - '0'), syls); k++; }
                    j = k;
                }
                if (is_pct) j = pct_pos + 1;
            }
            i = j;
            continue;
        }

        if (is_alpha(c)) {
            if (ascii_match_ci(s, i, "KB")) { syls.push({"kei",1,0}); syls.push({"bi",4,0}); i += 2; continue; }
            if (ascii_match_ci(s, i, "MB")) { syls.push({"zhao",4,0}); i += 2; continue; }
            if (ascii_match_ci(s, i, "GB")) { syls.push({"ji",4,0}); i += 2; continue; }
            if (ascii_match_ci(s, i, "WASM")) { syls.push({"wa",3,0}); syls.push({"sai",4,0}); syls.push({"mu",5,0}); i += 4; continue; }
            if (ascii_match_ci(s, i, "TTS")) { emit_ascii_letter('T', syls); emit_ascii_letter('T', syls); emit_ascii_letter('S', syls); i += 3; continue; }
            if (ascii_match_ci(s, i, "AI")) { emit_ascii_letter('A', syls); emit_ascii_letter('I', syls); i += 2; continue; }
            if (ascii_match_ci(s, i, "B")) { syls.push({"zi",4,0}); syls.push({"jie",2,0}); i += 1; continue; }
            if (ascii_match_ci(s, i, "HZ")) { syls.push({"he",4,0}); syls.push({"zi",1,0}); i += 2; continue; }
            if (ascii_match_ci(s, i, "ZHIMA")) { syls.push({"zhi",1,0}); syls.push({"ma",5,0}); i += 5; continue; }
            int j = i;
            while (j < s.n && is_alpha(s[j]) && j - i < 8) { emit_ascii_letter(static_cast<char>(s[j]), syls); j++; }
            while (j < s.n && is_alpha(s[j])) j++;
            i = j;
            continue;
        }

        if (is_hanzi(c)) {
            int ki = bsearch_u32(M.cps, c);
            if (ki >= 0) {
                int nc = M.k_nc[ki], chosen = 0;
                if (nc > 1) {
                    uint32_t cp_p = (i > 0 && is_hanzi(s[i - 1])) ? s[i - 1] : 0;
                    uint32_t cp_n = (i + 1 < s.n && is_hanzi(s[i + 1])) ? s[i + 1] : 0;
                    uint32_t hs[3] = {
                        ctx_hash16(3, cp_p, c, cp_n),
                        ctx_hash16(2, 0, c, cp_n),
                        ctx_hash16(1, cp_p, c, 0)
                    };
                    if (nc == 2) {
                        for (int t = 0; t < 3; t++) {
                            if (bsearch_u32(M.ov2_keys, hs[t]) >= 0) { chosen = 1; break; }
                        }
                    } else {
                        for (int t = 0; t < 3; t++) {
                            int pos = bsearch_u32(M.ov3_keys, hs[t]);
                            if (pos >= 0 && M.ov3_vals[pos] < nc) { chosen = M.ov3_vals[pos]; break; }
                        }
                    }
                }
                int ent = M.k_off[ki] + chosen;
                syls.push({PINYIN_TABLE[M.k_py[ent]], M.k_tone[ent], 0});
            }
            i++;
            continue;
        }
        i++;
    }

    if (syls.n == 0) return false;

    for (int k = 0; k < syls.n; k++) {
        if (syls[k].sep != 0 || k + 1 >= syls.n) continue;
        const char* py = syls[k].py;
        uint8_t nt = syls[k + 1].tone;
        if (std::strcmp(py, "yi") == 0 && syls[k].tone == 1) {
            if (k > 0 && std::strcmp(syls[k - 1].py, "di") == 0) continue;
            if (k + 2 < syls.n && std::strcmp(syls[k + 1].py, "er") == 0 && std::strcmp(syls[k + 2].py, "san") == 0) continue;
            if (k > 0 && k + 1 < syls.n && std::strcmp(syls[k - 1].py, syls[k + 1].py) == 0) syls[k].tone = 5;
            else if (nt == 4) syls[k].tone = 2;
            else if (nt >= 1 && nt <= 3) syls[k].tone = 4;
        } else if (std::strcmp(py, "bu") == 0 && syls[k].tone == 4) {
            if (k > 0 && k + 1 < syls.n && std::strcmp(syls[k - 1].py, syls[k + 1].py) == 0) syls[k].tone = 5;
            else if (nt == 4) syls[k].tone = 2;
        } else if (std::strcmp(py, "zhi") == 0 && std::strcmp(syls[k + 1].py, "ma") == 0) {
            syls[k + 1].tone = 5;
        }
    }

    for (int k = 0; k < syls.n; ) {
        int j = k;
        while (j < syls.n && syls[j].tone == 3) {
            if (syls[j].sep != 0) { j++; break; }
            j++;
        }
        if (j - k >= 2) {
            for (int m = k; m < j - 1; m++) syls[m].tone = 2;
        }
        k = (j == k) ? k + 1 : j;
    }

    out_pinyin.reserve(static_cast<size_t>(syls.n) * 6);
    for (int k = 0; k < syls.n; k++) {
        if (k > 0) out_pinyin.push_back(' ');
        out_pinyin.append(syls[k].py);
        out_pinyin.push_back(static_cast<char>('0' + syls[k].tone));
        if (syls[k].sep == 1) out_pinyin.append(" _");
        else if (syls[k].sep == 2) out_pinyin.append(" ?");
        else if (syls[k].sep == 3) out_pinyin.append(" !");
    }
    return true;
}

}  // namespace zhima
