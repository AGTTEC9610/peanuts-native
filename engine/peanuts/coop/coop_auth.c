// Peanuts Co-op, auth: internet play's room code, handshake and encryption (coop protocol 4). SHA-256 as FIPS 180-4 §6.2 specifies
// it, HMAC-SHA256 as RFC 2104 / FIPS 198-1, HKDF as RFC 5869, ChaCha20-Poly1305 as RFC 8439 (portable C, checked against the RFC's vectors in
// engine/host/tests/t_coop_online.c).
// - Room code: 16 symbols of Crockford's base32 (0-9 and A-Z without I, L, O, U), 80 bits from the system's random source, shown XXXX-XXXX-XXXX-XXXX.
// - Keys: prk = HKDF-Extract(the protocol's salt, the 16 symbols); k_auth = Expand(prk, "auth"); room id = Expand(prk, "relay room id", 16), the
//   only thing a relay sees (it cannot get the code or k_auth back from it). The code only proves who may join: each link also makes an
//   ephemeral X25519 exchange (RFC 7748), and its keys come from both, HKDF over k_auth and the shared secret with both nonces as the salt, one
//   key per direction and path. A room open to everyone publishes its code through the lobby, so the code alone must not open a link: whoever
//   sees every byte and knows the code (the relay's or the lobby's operator) still has no link key. Every frame and datagram is sealed with its
//   key and a nonce of a 4-byte label and its u64 sequence number.
#include "coop_int.h"

// ---------- SHA-256 ----------
static const uint32_t K256[64] = {
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
    0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
    0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
    0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
#define ROR(x, n) ((x) >> (n) | (x) << (32 - (n)))
static void sha_block(uint32_t h[8], const uint8_t *p) {
    uint32_t w[64];
    for (int t = 0; t < 16; t++) w[t] = (uint32_t)p[4 * t] << 24 | (uint32_t)p[4 * t + 1] << 16 | (uint32_t)p[4 * t + 2] << 8 | p[4 * t + 3];
    for (int t = 16; t < 64; t++) {
        uint32_t s0 = ROR(w[t - 15], 7) ^ ROR(w[t - 15], 18) ^ w[t - 15] >> 3, s1 = ROR(w[t - 2], 17) ^ ROR(w[t - 2], 19) ^ w[t - 2] >> 10;
        w[t] = w[t - 16] + s0 + w[t - 7] + s1;
    }
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], k = h[7];
    for (int t = 0; t < 64; t++) {
        uint32_t t1 = k + (ROR(e, 6) ^ ROR(e, 11) ^ ROR(e, 25)) + ((e & f) ^ (~e & g)) + K256[t] + w[t];
        uint32_t t2 = (ROR(a, 2) ^ ROR(a, 13) ^ ROR(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
        k = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += k;
}
void csha_init(csha *s) {
    static const uint32_t h0[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
    memcpy(s->h, h0, sizeof h0); s->len = 0; s->n = 0;
}
void csha_update(csha *s, const void *data, size_t n) {
    const uint8_t *p = data;
    s->len += n;
    if (s->n) {
        size_t k = 64 - s->n < n ? 64 - s->n : n;
        memcpy(s->buf + s->n, p, k); s->n += k; p += k; n -= k;
        if (s->n < 64) return;
        sha_block(s->h, s->buf); s->n = 0;
    }
    for (; n >= 64; p += 64, n -= 64) sha_block(s->h, p);
    if (n) { memcpy(s->buf, p, n); s->n = n; }
}
void csha_final(csha *s, uint8_t out[32]) {
    uint64_t bits = s->len * 8;
    uint8_t pad[72] = {0x80};
    size_t padn = (s->n < 56 ? 56 : 120) - s->n;
    for (int i = 0; i < 8; i++) pad[padn + i] = (uint8_t)(bits >> (56 - 8 * i));
    csha_update(s, pad, padn + 8);
    for (int i = 0; i < 8; i++) { out[4 * i] = (uint8_t)(s->h[i] >> 24); out[4 * i + 1] = (uint8_t)(s->h[i] >> 16); out[4 * i + 2] = (uint8_t)(s->h[i] >> 8); out[4 * i + 3] = (uint8_t)s->h[i]; }
}
void csha256(const void *p, size_t n, uint8_t out[32]) { csha s; csha_init(&s); csha_update(&s, p, n); csha_final(&s, out); }

// ---------- HMAC-SHA256: the key's inner and outer pads are hashed once (chmac_key), each message then costs its own blocks plus two ----------
void chmac_key(chmac *k, const void *key, size_t n) {
    uint8_t kb[64] = {0}, pad[64];
    if (n > 64) csha256(key, n, kb); else if (n) memcpy(kb, key, n);
    for (int i = 0; i < 64; i++) pad[i] = kb[i] ^ 0x36;
    csha_init(&k->in); csha_update(&k->in, pad, 64);
    for (int i = 0; i < 64; i++) pad[i] = kb[i] ^ 0x5c;
    csha_init(&k->out); csha_update(&k->out, pad, 64);
    cwipe(kb, sizeof kb); cwipe(pad, sizeof pad);
}
void chmac_start(const chmac *k, csha *s) { *s = k->in; }
void chmac_end(const chmac *k, csha *s, uint8_t out[32]) {
    uint8_t ih[32]; csha_final(s, ih);
    csha o = k->out; csha_update(&o, ih, 32); csha_final(&o, out);
    cwipe(ih, sizeof ih); cwipe(&o, sizeof o); cwipe(s, sizeof *s);   // the inner hash of a key's HMAC (HKDF-Extract's gives prk), and both states
}
void chmac_once(const void *key, size_t kn, const void *msg, size_t mn, uint8_t out[32]) {
    chmac k; csha s; chmac_key(&k, key, kn); chmac_start(&k, &s); csha_update(&s, msg, mn); chmac_end(&k, &s, out); cwipe(&k, sizeof k);
}

// ---------- HKDF-SHA256 (RFC 5869) ----------
void chkdf_extract(const void *salt, size_t sn, const void *ikm, size_t in, uint8_t prk[32]) {
    static const uint8_t zero[32];
    if (!salt || !sn) { salt = zero; sn = 32; }
    chmac_once(salt, sn, ikm, in, prk);
}
int chkdf_expand(const uint8_t prk[32], const void *info, size_t infon, uint8_t *out, size_t outn) {
    if (outn > 255 * 32) return -1;
    chmac k; chmac_key(&k, prk, 32);
    uint8_t t[32]; size_t tn = 0;
    for (uint8_t i = 1; outn; i++) {
        csha s; chmac_start(&k, &s);
        csha_update(&s, t, tn); if (infon) csha_update(&s, info, infon); csha_update(&s, &i, 1);
        chmac_end(&k, &s, t); tn = 32;
        size_t m = outn < 32 ? outn : 32;
        memcpy(out, t, m); out += m; outn -= m;
    }
    cwipe(&k, sizeof k); cwipe(t, sizeof t);
    return 0;
}

int cct_eq(const void *a, const void *b, size_t n) {   // constant time in n: no early exit on the first difference
    const volatile uint8_t *x = a, *y = b; uint8_t d = 0;
    for (size_t i = 0; i < n; i++) d |= x[i] ^ y[i];
    return d == 0;
}
void cwipe(void *p, size_t n) { volatile uint8_t *b = p; while (n--) *b++ = 0; }

// ---------- the room code ----------
static const char B32[] = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";   // Crockford's base32
int coop_room_normalize(const char *in, char out[COOP_ROOM_LEN + 1]) {
    int k = 0;
    if (!in) return 0;
    for (; *in; in++) {
        char ch = *in;
        if (ch == '-' || ch == ' ') continue;
        if (ch >= 'a' && ch <= 'z') ch = (char)(ch - 'a' + 'A');
        if (ch == 'O') ch = '0';
        else if (ch == 'I' || ch == 'L') ch = '1';   // Crockford's reading of the look-alikes
        if (!strchr(B32, ch) || !ch || k == COOP_ROOM_LEN) return 0;
        out[k++] = ch;
    }
    out[k] = 0;
    return k == COOP_ROOM_LEN;
}
void coop_room_new(char out[COOP_ROOM_LEN + 1]) {
    uint8_t r[COOP_ROOM_LEN];
    cplat_random(r, sizeof r);
    for (int i = 0; i < COOP_ROOM_LEN; i++) out[i] = B32[r[i] & 31];   // 256 is a multiple of 32: no bias
    out[COOP_ROOM_LEN] = 0;
    cwipe(r, sizeof r);
}
void coop_room_format(const char *norm, char out[COOP_ROOM_SHOWN]) {
    int k = 0;
    for (int i = 0; i < COOP_ROOM_LEN && norm[i]; i++) { if (i && i % 4 == 0) out[k++] = '-'; out[k++] = norm[i]; }
    out[k] = 0;
}
void croom_keys(const char *norm, uint8_t k_auth[32], uint8_t room_id[16]) {
    static const char salt[] = "pokopia-coop room v1";
    uint8_t prk[32];
    chkdf_extract(salt, sizeof salt - 1, norm, strlen(norm), prk);
    chkdf_expand(prk, "auth", 4, k_auth, 32);
    chkdf_expand(prk, "relay room id", 13, room_id, 16);
    cwipe(prk, sizeof prk);
}

// ---------- ChaCha20 (RFC 8439 2.3, 2.4) ----------
#define ROTL(x, n) ((x) << (n) | (x) >> (32 - (n)))
#define QR(a, b, c, d) (a += b, d ^= a, d = ROTL(d, 16), c += d, b ^= c, b = ROTL(b, 12), a += b, d ^= a, d = ROTL(d, 8), c += d, b ^= c, b = ROTL(b, 7))
static void cc_block(const uint32_t key[8], uint32_t ctr, const uint8_t nonce[12], uint8_t out[64]) {
    uint32_t s[16] = {0x61707865, 0x3320646e, 0x79622d32, 0x6b206574, key[0], key[1], key[2], key[3], key[4], key[5], key[6], key[7], ctr,
                      get32(nonce), get32(nonce + 4), get32(nonce + 8)}, x[16];
    memcpy(x, s, sizeof x);
    for (int i = 0; i < 10; i++) {
        QR(x[0], x[4], x[8], x[12]); QR(x[1], x[5], x[9], x[13]); QR(x[2], x[6], x[10], x[14]); QR(x[3], x[7], x[11], x[15]);
        QR(x[0], x[5], x[10], x[15]); QR(x[1], x[6], x[11], x[12]); QR(x[2], x[7], x[8], x[13]); QR(x[3], x[4], x[9], x[14]);
    }
    for (int i = 0; i < 16; i++) put32(out + 4 * i, x[i] + s[i]);
    cwipe(x, sizeof x); cwipe(s, sizeof s);
}
static void cc_xor(const uint32_t key[8], uint32_t ctr, const uint8_t nonce[12], const uint8_t *in, uint8_t *out, size_t n) {   // in may be out
    uint8_t ks[64];
    while (n) {
        cc_block(key, ctr++, nonce, ks);
        size_t k = n < 64 ? n : 64;
        for (size_t i = 0; i < k; i++) out[i] = in[i] ^ ks[i];
        in += k; out += k; n -= k;
    }
    cwipe(ks, sizeof ks);
}

// ---------- Poly1305 (RFC 8439 2.5): 26-bit limbs, 64-bit products ----------
typedef struct { uint32_t r[5], h[5], pad[4]; uint8_t buf[16]; size_t n; } cpoly;
static void poly_init(cpoly *p, const uint8_t key[32]) {
    p->r[0] = get32(key) & 0x3ffffff;           p->r[1] = get32(key + 3) >> 2 & 0x3ffff03; p->r[2] = get32(key + 6) >> 4 & 0x3ffc0ff;
    p->r[3] = get32(key + 9) >> 6 & 0x3f03fff;  p->r[4] = get32(key + 12) >> 8 & 0x00fffff;   // r clamped
    for (int i = 0; i < 5; i++) p->h[i] = 0;
    for (int i = 0; i < 4; i++) p->pad[i] = get32(key + 16 + 4 * i);
    p->n = 0;
}
static void poly_blocks(cpoly *p, const uint8_t *m, size_t bytes, uint32_t hibit) {   // whole 16-byte blocks; hibit 1 << 24 (the 2^128 bit), 0 for a padded last one
    const uint32_t r0 = p->r[0], r1 = p->r[1], r2 = p->r[2], r3 = p->r[3], r4 = p->r[4], s1 = r1 * 5, s2 = r2 * 5, s3 = r3 * 5, s4 = r4 * 5;
    uint32_t h0 = p->h[0], h1 = p->h[1], h2 = p->h[2], h3 = p->h[3], h4 = p->h[4];
    for (; bytes >= 16; m += 16, bytes -= 16) {
        h0 += get32(m) & 0x3ffffff; h1 += get32(m + 3) >> 2 & 0x3ffffff; h2 += get32(m + 6) >> 4 & 0x3ffffff; h3 += get32(m + 9) >> 6 & 0x3ffffff;
        h4 += get32(m + 12) >> 8 | hibit;
        uint64_t d0 = (uint64_t)h0 * r0 + (uint64_t)h1 * s4 + (uint64_t)h2 * s3 + (uint64_t)h3 * s2 + (uint64_t)h4 * s1;
        uint64_t d1 = (uint64_t)h0 * r1 + (uint64_t)h1 * r0 + (uint64_t)h2 * s4 + (uint64_t)h3 * s3 + (uint64_t)h4 * s2;
        uint64_t d2 = (uint64_t)h0 * r2 + (uint64_t)h1 * r1 + (uint64_t)h2 * r0 + (uint64_t)h3 * s4 + (uint64_t)h4 * s3;
        uint64_t d3 = (uint64_t)h0 * r3 + (uint64_t)h1 * r2 + (uint64_t)h2 * r1 + (uint64_t)h3 * r0 + (uint64_t)h4 * s4;
        uint64_t d4 = (uint64_t)h0 * r4 + (uint64_t)h1 * r3 + (uint64_t)h2 * r2 + (uint64_t)h3 * r1 + (uint64_t)h4 * r0;
        uint32_t c = (uint32_t)(d0 >> 26); h0 = (uint32_t)d0 & 0x3ffffff;
        d1 += c; c = (uint32_t)(d1 >> 26); h1 = (uint32_t)d1 & 0x3ffffff;
        d2 += c; c = (uint32_t)(d2 >> 26); h2 = (uint32_t)d2 & 0x3ffffff;
        d3 += c; c = (uint32_t)(d3 >> 26); h3 = (uint32_t)d3 & 0x3ffffff;
        d4 += c; c = (uint32_t)(d4 >> 26); h4 = (uint32_t)d4 & 0x3ffffff;
        h0 += c * 5; c = h0 >> 26; h0 &= 0x3ffffff; h1 += c;
    }
    p->h[0] = h0; p->h[1] = h1; p->h[2] = h2; p->h[3] = h3; p->h[4] = h4;
}
static void poly_update(cpoly *p, const uint8_t *m, size_t n) {
    if (p->n) {
        size_t k = 16 - p->n < n ? 16 - p->n : n;
        memcpy(p->buf + p->n, m, k); p->n += k; m += k; n -= k;
        if (p->n < 16) return;
        poly_blocks(p, p->buf, 16, 1u << 24); p->n = 0;
    }
    size_t whole = n & ~(size_t)15;
    if (whole) { poly_blocks(p, m, whole, 1u << 24); m += whole; n -= whole; }
    if (n) { memcpy(p->buf, m, n); p->n = n; }
}
static void poly_pad16(cpoly *p) { if (p->n) { memset(p->buf + p->n, 0, 16 - p->n); poly_blocks(p, p->buf, 16, 1u << 24); p->n = 0; } }   // AEAD's zero padding
static void poly_final(cpoly *p, uint8_t mac[16]) {
    if (p->n) { p->buf[p->n] = 1; memset(p->buf + p->n + 1, 0, 15 - p->n); poly_blocks(p, p->buf, 16, 0); }
    uint32_t h0 = p->h[0], h1 = p->h[1], h2 = p->h[2], h3 = p->h[3], h4 = p->h[4], c;
    c = h1 >> 26; h1 &= 0x3ffffff; h2 += c; c = h2 >> 26; h2 &= 0x3ffffff; h3 += c; c = h3 >> 26; h3 &= 0x3ffffff;
    h4 += c; c = h4 >> 26; h4 &= 0x3ffffff; h0 += c * 5; c = h0 >> 26; h0 &= 0x3ffffff; h1 += c;
    uint32_t g0 = h0 + 5, g1, g2, g3, g4;   // h - p, kept when h >= p (constant time)
    c = g0 >> 26; g0 &= 0x3ffffff; g1 = h1 + c; c = g1 >> 26; g1 &= 0x3ffffff; g2 = h2 + c; c = g2 >> 26; g2 &= 0x3ffffff;
    g3 = h3 + c; c = g3 >> 26; g3 &= 0x3ffffff; g4 = h4 + c - (1u << 26);
    uint32_t mask = (g4 >> 31) - 1;
    h0 = (h0 & ~mask) | (g0 & mask); h1 = (h1 & ~mask) | (g1 & mask); h2 = (h2 & ~mask) | (g2 & mask); h3 = (h3 & ~mask) | (g3 & mask); h4 = (h4 & ~mask) | (g4 & mask);
    h0 = h0 | h1 << 26; h1 = h1 >> 6 | h2 << 20; h2 = h2 >> 12 | h3 << 14; h3 = h3 >> 18 | h4 << 8;
    uint64_t f = (uint64_t)h0 + p->pad[0]; put32(mac, (uint32_t)f);
    f = (uint64_t)h1 + p->pad[1] + (f >> 32); put32(mac + 4, (uint32_t)f);
    f = (uint64_t)h2 + p->pad[2] + (f >> 32); put32(mac + 8, (uint32_t)f);
    f = (uint64_t)h3 + p->pad[3] + (f >> 32); put32(mac + 12, (uint32_t)f);
    cwipe(p, sizeof *p);
}
void cpoly1305(const uint8_t key[32], const uint8_t *m, size_t n, uint8_t mac[16]) { cpoly p; poly_init(&p, key); poly_update(&p, m, n); poly_final(&p, mac); }
void cchacha20(const uint8_t key[32], uint32_t ctr, const uint8_t nonce[12], const uint8_t *in, uint8_t *out, size_t n) {
    caead a; caead_key(&a, key); cc_xor(a.k, ctr, nonce, in, out, n); cwipe(&a, sizeof a);
}

// ---------- AEAD_CHACHA20_POLY1305 (RFC 8439 2.8) ----------
void caead_key(caead *a, const uint8_t key[32]) { for (int i = 0; i < 8; i++) a->k[i] = get32(key + 4 * i); }
static void aead_tag(const caead *a, const uint8_t nonce[12], const uint8_t *ad, size_t adn, const uint8_t *ct, size_t n, uint8_t tag[16]) {
    uint8_t otk[64], len[16]; cpoly p;
    cc_block(a->k, 0, nonce, otk);   // the one-time Poly1305 key: block 0's first 32 bytes
    poly_init(&p, otk);
    poly_update(&p, ad, adn); poly_pad16(&p); poly_update(&p, ct, n); poly_pad16(&p);
    put64(len, adn); put64(len + 8, n); poly_update(&p, len, 16);
    poly_final(&p, tag);
    cwipe(otk, sizeof otk);
}
void caead_seal(const caead *a, const uint8_t nonce[12], const uint8_t *ad, size_t adn, const uint8_t *in, uint8_t *out, size_t n, uint8_t tag[CAUTH_TAG]) {
    cc_xor(a->k, 1, nonce, in, out, n);
    aead_tag(a, nonce, ad, adn, out, n, tag);
}
int caead_open(const caead *a, const uint8_t nonce[12], const uint8_t *ad, size_t adn, const uint8_t *in, uint8_t *out, size_t n, const uint8_t tag[CAUTH_TAG]) {
    uint8_t t[16];
    aead_tag(a, nonce, ad, adn, in, n, t);
    int ok = cct_eq(t, tag, 16);
    cwipe(t, sizeof t);
    if (ok) cc_xor(a->k, 1, nonce, in, out, n);   // nothing is decrypted before the tag holds
    return ok;
}
void cauth_nonce(uint8_t n[12], uint32_t label, uint64_t seq) { put32(n, label); put64(n + 4, seq); }

// ---------- X25519 (RFC 7748, section 5): the Montgomery ladder over GF(2^255 - 19), sixteen 16-bit limbs in 64-bit words ----------
// Adapted from TweetNaCl's crypto_scalarmult (Bernstein, van Gastel, Janssen, Lange, Schwabe, Smetsers; public domain): the same limbs,
// carry, reduction, inversion chain and ladder steps, renamed. Its left shifts of negative numbers (undefined in C) are multiplications here;
// right shifts of negative limbs stay, which C leaves to the implementation and every compiler of this module does arithmetically. Every
// temporary that holds secret-derived values is wiped. Constant time: the ladder's swaps are masks, no branch or index depends on the secret. Checked against
// RFC 7748's vectors (5.2, 6.1) in engine/host/tests/t_coop_online.c and against an independent implementation on random keys and points
// (tests/test_coop_x25519.py)
typedef int64_t cgf[16];
static void gf_carry(cgf o) {
    for (int i = 0; i < 16; i++) {
        o[i] += 65536;
        int64_t c = o[i] >> 16;
        if (i < 15) o[i + 1] += c - 1; else o[0] += 38 * (c - 1);   // 2^256 = 38 mod p
        o[i] -= c * 65536;
    }
}
static void gf_swap(cgf p, cgf q, int64_t bit) {   // p and q swapped when bit is 1
    int64_t m = -bit;
    for (int i = 0; i < 16; i++) { int64_t t = m & (p[i] ^ q[i]); p[i] ^= t; q[i] ^= t; }
}
static void gf_pack(uint8_t out[32], const int64_t *n) {   // reduced fully mod p
    cgf m, t;
    for (int i = 0; i < 16; i++) t[i] = n[i];
    gf_carry(t); gf_carry(t); gf_carry(t);
    for (int j = 0; j < 2; j++) {
        m[0] = t[0] - 0xffed;
        for (int i = 1; i < 15; i++) { m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1); m[i - 1] &= 0xffff; }
        m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1);
        int64_t b = (m[15] >> 16) & 1;
        m[14] &= 0xffff;
        gf_swap(t, m, 1 - b);
    }
    for (int i = 0; i < 16; i++) { out[2 * i] = (uint8_t)(t[i] & 0xff); out[2 * i + 1] = (uint8_t)(t[i] >> 8); }
    cwipe(m, sizeof m); cwipe(t, sizeof t);
}
static void gf_unpack(int64_t *o, const uint8_t in[32]) {
    for (int i = 0; i < 16; i++) o[i] = in[2 * i] + ((int64_t)in[2 * i + 1] << 8);
    o[15] &= 0x7fff;   // the u-coordinate's top bit is ignored (RFC 7748 5)
}
static void gf_add(int64_t *o, const int64_t *a, const int64_t *b) { for (int i = 0; i < 16; i++) o[i] = a[i] + b[i]; }
static void gf_sub(int64_t *o, const int64_t *a, const int64_t *b) { for (int i = 0; i < 16; i++) o[i] = a[i] - b[i]; }
static void gf_mul(int64_t *o, const int64_t *a, const int64_t *b) {
    int64_t t[31] = {0};
    for (int i = 0; i < 16; i++) for (int j = 0; j < 16; j++) t[i + j] += a[i] * b[j];
    for (int i = 0; i < 15; i++) t[i] += 38 * t[i + 16];
    for (int i = 0; i < 16; i++) o[i] = t[i];
    gf_carry(o); gf_carry(o);
    cwipe(t, sizeof t);
}
static void gf_inv(int64_t *o, const int64_t *in) {   // in^(p - 2)
    cgf c;
    for (int i = 0; i < 16; i++) c[i] = in[i];
    for (int a = 253; a >= 0; a--) { gf_mul(c, c, c); if (a != 2 && a != 4) gf_mul(c, c, in); }
    for (int i = 0; i < 16; i++) o[i] = c[i];
    cwipe(c, sizeof c);
}
void cx25519(uint8_t out[CAUTH_DH], const uint8_t scalar[CAUTH_DH], const uint8_t point[CAUTH_DH]) {
    static const cgf k121665 = {0xDB41, 1};   // (486662 - 2) / 4
    uint8_t z[32]; cgf x, a = {1}, b, c = {0}, d = {1}, e, f;
    memcpy(z, scalar, 32);
    z[31] = (uint8_t)((z[31] & 127) | 64); z[0] &= 248;   // clamped (RFC 7748 5)
    gf_unpack(x, point);
    for (int i = 0; i < 16; i++) b[i] = x[i];
    for (int i = 254; i >= 0; i--) {
        int64_t r = (z[i >> 3] >> (i & 7)) & 1;
        gf_swap(a, b, r); gf_swap(c, d, r);
        gf_add(e, a, c); gf_sub(a, a, c); gf_add(c, b, d); gf_sub(b, b, d);
        gf_mul(d, e, e); gf_mul(f, a, a); gf_mul(a, c, a); gf_mul(c, b, e);
        gf_add(e, a, c); gf_sub(a, a, c); gf_mul(b, a, a); gf_sub(c, d, f);
        gf_mul(a, c, k121665); gf_add(a, a, d); gf_mul(c, c, a); gf_mul(a, d, f); gf_mul(d, b, x); gf_mul(b, e, e);
        gf_swap(a, b, r); gf_swap(c, d, r);
    }
    gf_inv(c, c); gf_mul(a, a, c);
    gf_pack(out, a);
    cwipe(z, sizeof z); cwipe(a, sizeof a); cwipe(b, sizeof b); cwipe(c, sizeof c); cwipe(d, sizeof d); cwipe(e, sizeof e); cwipe(f, sizeof f);
}
void cx25519_base(uint8_t pub[CAUTH_DH], const uint8_t secret[CAUTH_DH]) { static const uint8_t nine[32] = {9}; cx25519(pub, secret, nine); }

// ---------- a link's handshake and keys ----------
// The station proves the code first and the host answers only after checking it, so a stranger who dials a host learns nothing it could guess
// the code from offline. Both proofs bind both nonces and both X25519 public keys (so no one in between can put in a key of its own without the
// code); the station's also binds its HELLO (platform and Uid)
int cauth_dh_new(conn *c) {   // -1 when the system's random source failed: no secret to make a key from (cplat_random_weak)
    cplat_random(c->dh_sk, CAUTH_DH);
    if (cplat_random_weak()) { cwipe(c->dh_sk, sizeof c->dh_sk); return -1; }
    cx25519_base(c->dh_mine, c->dh_sk);
    return 0;
}
void cauth_proof(const uint8_t k_auth[32], int host, const uint8_t ns[16], const uint8_t nh[16], const uint8_t pub_s[CAUTH_DH], const uint8_t pub_h[CAUTH_DH],
                 const uint8_t *hello, size_t hn, uint8_t out[32]) {
    static const char ls[] = "PKP4 station proof", lh[] = "PKP4 host proof";
    chmac k; csha s; chmac_key(&k, k_auth, 32); chmac_start(&k, &s);
    if (host) csha_update(&s, lh, sizeof lh - 1); else csha_update(&s, ls, sizeof ls - 1);
    csha_update(&s, ns, 16); csha_update(&s, nh, 16);
    csha_update(&s, pub_s, CAUTH_DH); csha_update(&s, pub_h, CAUTH_DH);
    if (hn) csha_update(&s, hello, hn);
    chmac_end(&k, &s, out);
    cwipe(&k, sizeof k);
}
int cauth_link_keys(conn *c, const uint8_t k_auth[32], const uint8_t ns[16], const uint8_t nh[16], int host) {
    uint8_t salt[32], prk[32], k[32], ikm[32 + CAUTH_DH], zero[CAUTH_DH] = {0};
    memcpy(salt, ns, 16); memcpy(salt + 16, nh, 16);
    memcpy(ikm, k_auth, 32); cx25519(ikm + 32, c->dh_sk, c->dh_peer);
    cwipe(c->dh_sk, sizeof c->dh_sk);
    if (cct_eq(ikm + 32, zero, CAUTH_DH)) { cwipe(ikm, sizeof ikm); return -1; }   // a low-order public key: no shared secret (RFC 7748 6.1)
    chkdf_extract(salt, 32, ikm, sizeof ikm, prk);
    cwipe(ikm, sizeof ikm);
    // each direction and each path its own key (and nonce label): a frame cannot be reflected back or replayed as a datagram
    chkdf_expand(prk, host ? "p4 tcp h2s" : "p4 tcp s2h", 10, k, 32); caead_key(&c->ktx, k);
    chkdf_expand(prk, host ? "p4 tcp s2h" : "p4 tcp h2s", 10, k, 32); caead_key(&c->krx, k);
    chkdf_expand(prk, host ? "p4 udp h2s" : "p4 udp s2h", 10, k, 32); caead_key(&c->kutx, k);
    chkdf_expand(prk, host ? "p4 udp s2h" : "p4 udp h2s", 10, k, 32); caead_key(&c->kurx, k);
    chkdf_expand(prk, "p4 resume", 9, c->rbind, 32);   // the same at both ends: what a resume token is proven over on this link
    c->ltx = host ? CAUTH_L_FH2S : CAUTH_L_FS2H; c->lrx = host ? CAUTH_L_FS2H : CAUTH_L_FH2S;
    c->lutx = host ? CAUTH_L_DH2S : CAUTH_L_DS2H; c->lurx = host ? CAUTH_L_DS2H : CAUTH_L_DH2S;
    c->seq_tx = c->seq_rx = 0; c->useq_tx = 0; c->useq_max = 0; c->uwin = 0;
    c->keyed = 1;
    cwipe(prk, sizeof prk); cwipe(k, sizeof k); cwipe(salt, sizeof salt);
    return 0;
}
void cauth_wipe(conn *c) {   // a link's keys and handshake state, when it closes
    cwipe(&c->ktx, sizeof c->ktx); cwipe(&c->krx, sizeof c->krx); cwipe(&c->kutx, sizeof c->kutx); cwipe(&c->kurx, sizeof c->kurx);
    cwipe(c->ns, sizeof c->ns); cwipe(c->nh, sizeof c->nh); cwipe(c->rtok, sizeof c->rtok); c->keyed = 0;
    cwipe(c->dh_sk, sizeof c->dh_sk); cwipe(c->dh_mine, sizeof c->dh_mine); cwipe(c->dh_peer, sizeof c->dh_peer); cwipe(c->rbind, sizeof c->rbind);
}
void cauth_resume_proof(const uint8_t tok[CAUTH_RTOK], const conn *c, uint8_t out[32]) {   // a link without keys (protocol 2, the LAN): rbind is zeros
    uint8_t m[11 + 32]; memcpy(m, "coop resume", 11); memcpy(m + 11, c->rbind, 32);
    chmac_once(tok, CAUTH_RTOK, m, sizeof m, out);
    cwipe(m, sizeof m);
}
void cauth_resumed_proof(const uint8_t tok[CAUTH_RTOK], const conn *c, const uint8_t *body, size_t n, uint8_t out[32]) {
    chmac k; csha h;
    chmac_key(&k, tok, CAUTH_RTOK);
    chmac_start(&k, &h);
    csha_update(&h, "coop resumed", 12); csha_update(&h, c->rbind, 32); csha_update(&h, body, n);
    chmac_end(&k, &h, out);
    cwipe(&k, sizeof k); cwipe(&h, sizeof h);
}
// Datagrams arrive unordered: a 64-packet window below the highest sequence number seen; a number seen before or older than the window is refused
int cauth_replay_ok(uint64_t *max, uint64_t *win, uint64_t seq) {
    if (!seq) return 0;
    if (seq > *max) { uint64_t d = seq - *max; *win = d >= 64 ? 1 : (*win << d) | 1; *max = seq; return 1; }
    uint64_t d = *max - seq;
    if (d >= 64 || (*win >> d & 1)) return 0;
    *win |= 1ull << d;
    return 1;
}

// ---------- link stats: datagrams lost, from the gaps in their sequence numbers over the last 256 ----------
void closs_seen(closs *l, uint64_t seq) {
    if (!seq) return;
    if (!l->hi) { l->hi = l->first = seq; l->bits[0] = 1; l->bits[1] = l->bits[2] = l->bits[3] = 0; return; }
    if (seq > l->hi) {   // shift the window up: bit i is hi - i
        uint64_t d = seq - l->hi;
        if (d >= 256) { l->bits[0] = 1; l->bits[1] = l->bits[2] = l->bits[3] = 0; }
        else {
            for (; d >= 64; d -= 64) { l->bits[3] = l->bits[2]; l->bits[2] = l->bits[1]; l->bits[1] = l->bits[0]; l->bits[0] = 0; }
            if (d) { for (int i = 3; i > 0; i--) l->bits[i] = l->bits[i] << d | l->bits[i - 1] >> (64 - d); l->bits[0] <<= d; }
            l->bits[0] |= 1;
        }
        l->hi = seq;
    } else if (l->hi - seq < 256) { uint64_t d = l->hi - seq; l->bits[d / 64] |= 1ull << (d % 64); }
    if (seq < l->first) l->first = seq;
}
int closs_permille(const closs *l) {
    if (!l->hi) return 0;
    uint64_t span = l->hi - l->first + 1; int got = 0, n = span < 256 ? (int)span : 256;
    if (!n) n = 256;   // span 0: the numbers seen run over the whole u64 range (first 0, highest the largest), the window is full
    for (int i = 0; i < n; i++) got += (int)(l->bits[i / 64] >> (i % 64) & 1);
    return (n - got) * 1000 / n;
}
