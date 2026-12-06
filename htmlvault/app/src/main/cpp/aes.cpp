#include "aes.h"

#include <string.h>

namespace {

uint8_t g_sbox[256];
uint8_t g_invsbox[256];
int g_tables_ready = 0;

inline uint8_t xtime(uint8_t a) {
    uint8_t hi = (uint8_t)(a & 0x80);
    uint8_t r = (uint8_t)(a << 1);
    if (hi) r ^= 0x1Bu;
    return r;
}

uint8_t gmul(uint8_t a, uint8_t b) {
    uint8_t r = 0;
    while (b) {
        if (b & 1u) r ^= a;
        a = xtime(a);
        b >>= 1;
    }
    return r;
}

uint8_t ginv(uint8_t a) {
    if (a == 0) return 0;
    uint8_t r = 1, p = a;
    int e = 254; /* a^254 == a^-1 in GF(2^8) */
    while (e) {
        if (e & 1) r = gmul(r, p);
        p = gmul(p, p);
        e >>= 1;
    }
    return r;
}

inline uint8_t rotl8(uint8_t a, int n) {
    return (uint8_t)(((uint32_t)a << n) | ((uint32_t)a >> (8 - n)));
}

void tables_init() {
    if (g_tables_ready) return;
    for (int i = 0; i < 256; ++i) {
        uint8_t inv = ginv((uint8_t)i);
        uint8_t s = (uint8_t)(inv ^ rotl8(inv, 1) ^ rotl8(inv, 2) ^ rotl8(inv, 3) ^ rotl8(inv, 4) ^ 0x63u);
        g_sbox[i] = s;
        g_invsbox[s] = (uint8_t)i;
    }
    g_tables_ready = 1;
}

inline void add_round_key(uint8_t* state, const uint8_t* w, int rnd) {
    for (int c = 0; c < 4; ++c)
        for (int r = 0; r < 4; ++r)
            state[r + 4 * c] ^= w[(rnd * 4 + c) * 4 + r];
}

void inv_shift_rows(uint8_t* s) {
    uint8_t t[16];
    memcpy(t, s, 16);
    for (int r = 0; r < 4; ++r)
        for (int c = 0; c < 4; ++c)
            s[r + 4 * c] = t[r + 4 * ((c - r + 4) & 3)];
}

void inv_sub_bytes(uint8_t* s) {
    for (int i = 0; i < 16; ++i) s[i] = g_invsbox[s[i]];
}

void inv_mix_columns(uint8_t* s) {
    for (int c = 0; c < 4; ++c) {
        uint8_t a0 = s[4 * c + 0], a1 = s[4 * c + 1], a2 = s[4 * c + 2], a3 = s[4 * c + 3];
        s[4 * c + 0] = (uint8_t)(gmul(a0, 14) ^ gmul(a1, 11) ^ gmul(a2, 13) ^ gmul(a3, 9));
        s[4 * c + 1] = (uint8_t)(gmul(a0, 9) ^ gmul(a1, 14) ^ gmul(a2, 11) ^ gmul(a3, 13));
        s[4 * c + 2] = (uint8_t)(gmul(a0, 13) ^ gmul(a1, 9) ^ gmul(a2, 14) ^ gmul(a3, 11));
        s[4 * c + 3] = (uint8_t)(gmul(a0, 11) ^ gmul(a1, 13) ^ gmul(a2, 9) ^ gmul(a3, 14));
    }
}

uint8_t sub_byte(uint8_t b) { return g_sbox[b]; }

uint8_t rcon(int i) {
    uint8_t r = 1;
    for (int k = 1; k < i; ++k) r = xtime(r);
    return r;
}

} /* namespace */

void vault_aes256_init(const uint8_t key[32], vault_aes_ctx* ctx) {
    tables_init();
    const int nk = 8, nr = 14;
    memcpy(ctx->w, key, 32);
    for (int i = nk; i < 4 * (nr + 1); ++i) {
        uint8_t t[4];
        memcpy(t, ctx->w + (i - 1) * 4, 4);
        if (i % nk == 0) {
            uint8_t rot = t[0];
            t[0] = sub_byte(t[1]);
            t[1] = sub_byte(t[2]);
            t[2] = sub_byte(t[3]);
            t[3] = sub_byte(rot);
            t[0] ^= rcon(i / nk);
        } else if (i % nk == 4) {
            for (int k = 0; k < 4; ++k) t[k] = sub_byte(t[k]);
        }
        for (int k = 0; k < 4; ++k) ctx->w[i * 4 + k] = (uint8_t)(ctx->w[(i - nk) * 4 + k] ^ t[k]);
    }
}

void vault_aes256_decrypt_block(const vault_aes_ctx* ctx, const uint8_t in[16], uint8_t out[16]) {
    const int nr = 14;
    uint8_t s[16];
    memcpy(s, in, 16);
    add_round_key(s, ctx->w, nr);
    for (int rnd = nr - 1; rnd >= 1; --rnd) {
        inv_shift_rows(s);
        inv_sub_bytes(s);
        add_round_key(s, ctx->w, rnd);
        inv_mix_columns(s);
    }
    inv_shift_rows(s);
    inv_sub_bytes(s);
    add_round_key(s, ctx->w, 0);
    memcpy(out, s, 16);
}

size_t vault_aes256_cbc_decrypt(const vault_aes_ctx* ctx, const uint8_t iv[16],
                                const uint8_t* in, size_t in_len, uint8_t* out) {
    if (in_len == 0 || (in_len % 16u) != 0u) return 0;
    uint8_t prev[16], block[16];
    memcpy(prev, iv, 16);
    for (size_t off = 0; off < in_len; off += 16) {
        vault_aes256_decrypt_block(ctx, in + off, block);
        for (int i = 0; i < 16; ++i) out[off + (size_t)i] = (uint8_t)(block[i] ^ prev[i]);
        memcpy(prev, in + off, 16);
    }
    size_t plain_len = in_len;
    uint8_t pad = out[in_len - 1];
    if (pad >= 1u && pad <= 16u && (size_t)pad <= in_len) {
        int ok = 1;
        for (uint8_t i = 0; i < pad; ++i)
            if (out[in_len - 1 - (size_t)i] != pad) { ok = 0; break; }
        if (ok) plain_len = in_len - (size_t)pad;
        else return 0; /* wrong key or corrupted blob */
    } else {
        return 0;
    }
    return plain_len;
}
