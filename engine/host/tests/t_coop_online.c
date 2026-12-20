// Peanuts Online: the co-op module's internet play (coop protocol 4) against itself, on 127.0.0.1 only. ChaCha20-Poly1305 against RFC 8439's
// vectors; the link stats; the log scrubber; then real nodes: protocol 4 on the LAN beside old Local guests (protocol 2), an online room through a
// minimal relay of this test's own (the relay protocol of coop_int.h and the notes), the direct path, the resume (and what races it: a kick, a block,
// a wrong token, a new address, the relay gone), access switched while a room is open, a full room of 8, hostile input, counters at their end, and
// a game payload that never shows in clear on the relay. Plain C and POSIX sockets, so it builds off Android too.
#include "../../peanuts/peanuts_local.c"
#include <arpa/inet.h>
#include <assert.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdarg.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

// The test's own generator (xorshift32): the same tokens, cookies and hostile-input bytes each run, so a failure repeats.
// One per thread: the relay's thread and the main thread each draw their own sequence.
static _Thread_local uint32_t g_rnd = 0x5EEDu;
static uint32_t rnd(void) { g_rnd ^= g_rnd << 13; g_rnd ^= g_rnd >> 17; g_rnd ^= g_rnd << 5; return g_rnd; }

coop_node *dm_coop_node_made(void) { return NULL; }   // hle_coop.c's; the checks below pass their own nodes
static int checks, failures;
#define CHECK(c, what) do { checks++; if (!(c)) { failures++; fprintf(stderr, "FAIL (line %d): %s\n", __LINE__, what); } } while (0)
static int64_t now_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000; }
static void sleep_ms(int ms) { usleep((useconds_t)ms * 1000); }
#define WAIT_FOR(cond, ms) do { int64_t t_end_ = now_ms() + (ms); while (!(cond) && now_ms() < t_end_) sleep_ms(10); } while (0)

// ---------- every log line, for the check that none holds a room code ----------
static pthread_mutex_t log_mu = PTHREAD_MUTEX_INITIALIZER;
static char *logs; static size_t logn, logcap;
static int verbose;
static void logline(void *u, const char *l) {
    (void)u;
    pthread_mutex_lock(&log_mu);
    size_t k = strlen(l);
    if (logn + k + 2 > logcap) { char *m = realloc(logs, (logn + k + 2) * 2); if (!m) { pthread_mutex_unlock(&log_mu); return; } logs = m; logcap = (logn + k + 2) * 2; }
    memcpy(logs + logn, l, k); logn += k; logs[logn++] = '\n'; logs[logn] = 0;
    if (verbose) fprintf(stderr, "  %s\n", l);
    pthread_mutex_unlock(&log_mu);
}

static int hexb(const char *h, uint8_t *out) { size_t n = strlen(h) / 2; for (size_t i = 0; i < n; i++) { unsigned v; sscanf(h + 2 * i, "%2x", &v); out[i] = (uint8_t)v; } return (int)n; }

// ---------- RFC 8439 ----------
static void rfc8439(void) {
    uint8_t key[32], msg[300], mac[16], want[300];
    // 2.5.2 Poly1305
    hexb("85d6be7857556d337f4452fe42d506a80103808afb0db2fd4abff6af4149f51b", key);
    cpoly1305(key, (const uint8_t *)"Cryptographic Forum Research Group", 34, mac);
    hexb("a8061dc1305136c6c22b8baf0c0127a9", want);
    CHECK(!memcmp(mac, want, 16), "RFC 8439 2.5.2: the Poly1305 tag");
    // 2.4.2 ChaCha20: key 00..1f, nonce 00 00 00 00 00 00 00 4a 00 00 00 00, counter 1, the sunscreen text
    static const char sun[] = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";
    for (int i = 0; i < 32; i++) key[i] = (uint8_t)i;
    uint8_t nonce[12] = {0, 0, 0, 0, 0, 0, 0, 0x4a, 0, 0, 0, 0};
    cchacha20(key, 1, nonce, (const uint8_t *)sun, msg, 114);
    hexb("6e2e359a2568f98041ba0728dd0d6981e97e7aec1d4360c20a27afccfd9fae0bf91b65c5524733ab8f593dabcd62b3571639d624e65152ab8f530c359f0861d807ca0dbf500d6a6156a38e088a22b65e52bc514d16ccf806818ce91ab77937365af90bbf74a35be6b40b8eedf2785e42874d", want);
    CHECK(!memcmp(msg, want, 114), "RFC 8439 2.4.2: ChaCha20 encryption");
    // 2.8.2 the AEAD
    for (int i = 0; i < 32; i++) key[i] = (uint8_t)(0x80 + i);
    uint8_t n2[12] = {7, 0, 0, 0, 0x40, 0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47}, aad[12] = {0x50, 0x51, 0x52, 0x53, 0xc0, 0xc1, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7};
    caead a; caead_key(&a, key);
    uint8_t tag[16];
    caead_seal(&a, n2, aad, 12, (const uint8_t *)sun, msg, 114, tag);
    hexb("d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d63dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b3692ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc3ff4def08e4b7a9de576d26586cec64b6116", want);
    CHECK(!memcmp(msg, want, 114), "RFC 8439 2.8.2: the AEAD's ciphertext");
    hexb("1ae10b594f09e26a7e902ecbd0600691", want);
    CHECK(!memcmp(tag, want, 16), "RFC 8439 2.8.2: the AEAD's tag");
    uint8_t back[114];
    CHECK(caead_open(&a, n2, aad, 12, msg, back, 114, tag) && !memcmp(back, sun, 114), "and it opens again");
    msg[50] ^= 1; memset(back, 0xEE, sizeof back);
    CHECK(!caead_open(&a, n2, aad, 12, msg, back, 114, tag) && back[0] == 0xEE, "a changed byte: refused, and nothing is decrypted");
    msg[50] ^= 1; aad[0] ^= 1;
    CHECK(!caead_open(&a, n2, aad, 12, msg, back, 114, tag), "a changed associated byte: refused");
    aad[0] ^= 1; n2[11] ^= 1;
    CHECK(!caead_open(&a, n2, aad, 12, msg, back, 114, tag), "another nonce: refused");
    // A.5 decryption
    hexb("1c9240a5eb55d38af333888604f6b5f0473917c1402b80099dca5cbc207075c0", key); caead_key(&a, key);
    static const char *ct5 = "64a0861575861af460f062c79be643bd5e805cfd345cf389f108670ac76c8cb24c6cfc18755d43eea09ee94e382d26b0bdb7b73c321b0100d4f03b7f355894cf"
                             "332f830e710b97ce98c8a84abd0b948114ad176e008d33bd60f982b1ff37c8559797a06ef4f0ef61c186324e2b3506383606907b6a7c02b0f9f6157b53c867e4"
                             "b9166c767b804d46a59b5216cde7a4e99040c5a40433225ee282a1b0a06c523eaf4534d7f83fa1155b0047718cbc546a0d072b04b3564eea1b422273f548271a"
                             "0bb2316053fa76991955ebd63159434ecebb4e466dae5a1073a6727627097a1049e617d91d361094fa68f0ff77987130305beaba2eda04df997b714d6c6f2c29"
                             "a6ad5cb4022b02709b";
    uint8_t c5[265], n5[12] = {0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8}, a5[12], t5[16], p5[265];
    CHECK(hexb(ct5, c5) == 265, "A.5's ciphertext is 265 bytes");
    hexb("f33388860000000000004e91", a5); hexb("eead9d67890cbb22392336fea1851f38", t5);
    CHECK(caead_open(&a, n5, a5, 12, c5, p5, 265, t5) && !memcmp(p5, "Internet-Drafts are draft documents valid for a maximum of six months", 69) &&
          !memcmp(p5 + 252, "progress./\xe2\x80\x9d", 13), "RFC 8439 A.5: decrypted, the tag checked first");
    // the frame and datagram nonce: a label, then the u64 sequence number, little-endian as the RFC's IV
    uint8_t nn[12]; cauth_nonce(nn, CAUTH_L_DH2S, 0x0102030405060708ull);
    CHECK(!memcmp(nn, "Dh2s", 4) && nn[4] == 8 && nn[11] == 1, "a nonce: its label (\"Dh2s\"), then the sequence number");
    cauth_nonce(nn, CAUTH_L_FS2H, 0); CHECK(!memcmp(nn, "Fs2h", 4), "the frames' label from the station");

    // ---------- X25519 against RFC 7748's vectors (5.2, 6.1) ----------
    uint8_t xs[32], xu[32], xw[32], xo[32];
    hexb("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4", xs); hexb("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c", xu);
    hexb("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", xw); cx25519(xo, xs, xu);
    CHECK(!memcmp(xo, xw, 32), "RFC 7748 5.2: the first X25519 vector");
    hexb("4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d", xs); hexb("e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493", xu);
    hexb("95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957", xw); cx25519(xo, xs, xu);
    CHECK(!memcmp(xo, xw, 32), "RFC 7748 5.2: the second (the u-coordinate's top bit ignored)");
    uint8_t ask[32], bsk[32], apk[32], bpk[32], ka[32], kb[32];
    hexb("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a", ask); hexb("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb", bsk);
    cx25519_base(apk, ask); cx25519_base(bpk, bsk);
    hexb("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", xw); CHECK(!memcmp(apk, xw, 32), "RFC 7748 6.1: Alice's public key");
    hexb("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", xw); CHECK(!memcmp(bpk, xw, 32), "RFC 7748 6.1: Bob's public key");
    cx25519(ka, ask, bpk); cx25519(kb, bsk, apk);
    hexb("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742", xw);
    CHECK(!memcmp(ka, kb, 32) && !memcmp(ka, xw, 32), "RFC 7748 6.1: both ends get the shared secret K");

    // ---------- a link's keys: the room code proves who may join, the exchange makes the keys ----------
    static conn hs_, st_, eve;   // the host's and the station's end of one link, and one who sees every byte of it and knows the room code
    uint8_t k_auth[32], rid[16], ns_[16], nh_[16];
    croom_keys("7KQ2M9XD4TBAWP3R", k_auth, rid);
    for (int i = 0; i < 16; i++) { ns_[i] = (uint8_t)rnd(); nh_[i] = (uint8_t)rnd(); }
    cauth_dh_new(&st_); cauth_dh_new(&hs_);
    memcpy(st_.dh_peer, hs_.dh_mine, 32); memcpy(hs_.dh_peer, st_.dh_mine, 32);   // as HELLO and AUTH_CHAL carry them, in clear
    uint8_t p1[32], p2[32];
    cauth_proof(k_auth, 0, ns_, nh_, st_.dh_mine, hs_.dh_mine, NULL, 0, p1);
    cauth_proof(k_auth, 0, ns_, nh_, st_.dh_mine, eve.dh_mine, NULL, 0, p2);
    CHECK(memcmp(p1, p2, 32), "the proof binds the public keys: another key in between makes another proof");
    CHECK(cauth_link_keys(&st_, k_auth, ns_, nh_, 0) == 0 && cauth_link_keys(&hs_, k_auth, ns_, nh_, 1) == 0, "both ends make their keys");
    CHECK(!memcmp(&st_.ktx, &hs_.krx, sizeof st_.ktx) && !memcmp(&hs_.ktx, &st_.krx, sizeof st_.ktx) && !memcmp(&st_.kutx, &hs_.kurx, sizeof st_.kutx) &&
          !memcmp(&hs_.kutx, &st_.kurx, sizeof hs_.kutx), "the two ends agree on all four keys");
    static const uint8_t zero32[32];
    CHECK(!memcmp(st_.dh_sk, zero32, 32) && !memcmp(hs_.dh_sk, zero32, 32), "each end's X25519 secret is wiped once the keys are made");
    // Eve: the room code (a room open to everyone publishes it through the lobby), both nonces and both public keys (every byte). With a secret of her
    // own against either public key, or with none (the keys as the room code alone would make them), she gets no key of the link
    int eve_has = 0;
    for (int side = 0; side < 3; side++) {
        memset(&eve, 0, sizeof eve);
        // she holds both public keys she saw (as dh_mine and dh_peer, so a derivation from the public keys alone would give her the link's keys)
        if (side < 2) { cauth_dh_new(&eve); memcpy(eve.dh_mine, side ? st_.dh_mine : hs_.dh_mine, 32); memcpy(eve.dh_peer, side ? hs_.dh_mine : st_.dh_mine, 32); }
        else { memcpy(eve.dh_mine, hs_.dh_mine, 32); memcpy(eve.dh_peer, st_.dh_mine, 32); }   // dh_sk all zero: her "secret" is no secret at all
        for (int role = 0; role < 2; role++) {
            conn e = eve; if (cauth_link_keys(&e, k_auth, ns_, nh_, role) != 0) continue;
            eve_has |= !memcmp(&e.ktx, &hs_.ktx, sizeof e.ktx) || !memcmp(&e.ktx, &st_.ktx, sizeof e.ktx) || !memcmp(&e.krx, &hs_.krx, sizeof e.krx) ||
                       !memcmp(&e.kutx, &hs_.kutx, sizeof e.kutx) || !memcmp(&e.kurx, &st_.kurx, sizeof e.kurx);
        }
    }
    {   // and the keys the room code alone would make (HKDF over k_auth with the nonces, as before the exchange)
        uint8_t salt[32], prk[32], kk[32]; caead a;
        memcpy(salt, ns_, 16); memcpy(salt + 16, nh_, 16); chkdf_extract(salt, 32, k_auth, 32, prk);
        const char *info[4] = {"p4 tcp h2s", "p4 tcp s2h", "p4 udp h2s", "p4 udp s2h"};
        for (int i = 0; i < 4; i++) { chkdf_expand(prk, info[i], 10, kk, 32); caead_key(&a, kk);
            eve_has |= !memcmp(&a, &hs_.ktx, sizeof a) || !memcmp(&a, &hs_.krx, sizeof a) || !memcmp(&a, &hs_.kutx, sizeof a) || !memcmp(&a, &hs_.kurx, sizeof a); }
    }
    CHECK(!eve_has, "who knows the room code and sees every byte gets no key of the link (igawa6's condition for rooms open to everyone)");
    // a resume: the token is proven over the link's own value, which both ends share and another link does not (a stand-in host with the code
    // that forwards a station's proof to the real host gets nothing: its own link to the host has another value)
    {
        uint8_t tok[CAUTH_RTOK], pa[32], pb[32], pe[32];
        for (int i = 0; i < CAUTH_RTOK; i++) tok[i] = (uint8_t)rnd();
        CHECK(!memcmp(st_.rbind, hs_.rbind, 32) && memcmp(st_.rbind, zero32, 32), "both ends of a link have the same resume value");
        cauth_resume_proof(tok, &st_, pa); cauth_resume_proof(tok, &hs_, pb);
        CHECK(!memcmp(pa, pb, 32), "the station's proof is the one the host makes for the same token on that link");
        static conn other; memset(&other, 0, sizeof other); cauth_dh_new(&other); memcpy(other.dh_peer, hs_.dh_mine, 32);
        CHECK(cauth_link_keys(&other, k_auth, nh_, ns_, 0) == 0, "another link, keyed");
        cauth_resume_proof(tok, &other, pe);
        CHECK(memcmp(pa, pe, 32) != 0, "the same token on another link: another proof (a forwarded proof is refused)");
        CHECK(memcmp(pa, tok, CAUTH_RTOK) != 0, "the token itself never goes on the wire");
        // the host's RESUMED proves the old token back: a stand-in with the room code but not the token cannot give a node back
        static uint8_t body[MP_RESUMED_BODY]; uint8_t ra[32], rb[32], rc[32], rd[32], tok2[CAUTH_RTOK];
        for (size_t i = 0; i < sizeof body; i++) body[i] = (uint8_t)rnd();
        memcpy(tok2, tok, sizeof tok2); tok2[0] ^= 1;
        cauth_resumed_proof(tok, &hs_, body, sizeof body, ra); cauth_resumed_proof(tok, &st_, body, sizeof body, rb);
        CHECK(!memcmp(ra, rb, 32), "the host's RESUMED proof is the one the station checks on that link");
        cauth_resumed_proof(tok2, &hs_, body, sizeof body, rc);
        CHECK(memcmp(ra, rc, 32) != 0, "another token: another RESUMED proof (a stand-in without the token is refused)");
        cauth_resumed_proof(tok, &other, body, sizeof body, rd);
        CHECK(memcmp(ra, rd, 32) != 0, "the same token on another link: another RESUMED proof");
        body[0] ^= 1; cauth_resumed_proof(tok, &hs_, body, sizeof body, rd);
        CHECK(memcmp(ra, rd, 32) != 0, "a changed node, token or NetworkInfo: another RESUMED proof");
        CHECK(memcmp(ra, pa, 32) != 0, "the RESUMED proof is not the station's RESUME proof sent back");
        cauth_wipe(&other);
    }
    // a low-order public key (all zero here): no shared secret, the link is refused, never keyed from the room code alone
    conn lo; memset(&lo, 0, sizeof lo); cauth_dh_new(&lo); memset(lo.dh_peer, 0, 32);
    CHECK(cauth_link_keys(&lo, k_auth, ns_, nh_, 1) == -1 && !lo.keyed, "an X25519 key that gives no shared secret is refused");
    cauth_wipe(&st_); cauth_wipe(&hs_);
}

static void stats_and_scrubber(void) {
    closs l; memset(&l, 0, sizeof l);
    CHECK(closs_permille(&l) == 0, "loss: nothing yet, none lost");
    for (uint64_t s = 1; s <= 100; s++) if (s % 10) closs_seen(&l, s);   // every tenth lost
    CHECK(closs_permille(&l) == 90, "loss: 9 of the 99 up to the highest lost, 90 per mille");
    memset(&l, 0, sizeof l);
    for (uint64_t s = 1; s <= 1000; s++) if (s % 4) closs_seen(&l, s);
    CHECK(closs_permille(&l) == 250, "loss: over the last 256 only, a quarter lost");
    closs_seen(&l, 1000); CHECK(closs_permille(&l) == 246, "the window moves on with the highest");
    memset(&l, 0, sizeof l);
    closs_seen(&l, 5); closs_seen(&l, 3); closs_seen(&l, 4);
    CHECK(closs_permille(&l) == 0, "reordered: nothing lost");
    closs_seen(&l, 5000); CHECK(closs_permille(&l) == 996, "a jump past the window: 255 of 256 lost");
    closs_seen(&l, (uint64_t)-1); CHECK(l.hi == (uint64_t)-1, "the highest sequence number is taken");
    memset(&l, 0, sizeof l); closs_seen(&l, (uint64_t)-1); l.first = 0;   // a peer's numbers that span the whole range: no division by zero
    CHECK(closs_permille(&l) >= 0 && closs_permille(&l) <= 1000, "loss over numbers that span the whole u64 range: a rate, no division by zero");
    uint64_t mx = 0, win = 0;
    CHECK(cauth_replay_ok(&mx, &win, UINT64_MAX - 1) && cauth_replay_ok(&mx, &win, UINT64_MAX) && !cauth_replay_ok(&mx, &win, UINT64_MAX) &&
          !cauth_replay_ok(&mx, &win, UINT64_MAX - 1) && !cauth_replay_ok(&mx, &win, 0), "the replay window at the end of the numbers, and 0 never");
    // the log scrubber: a room code, together or in groups; never lower case hex, a 15 or 17 symbol run, or one inside a word
    const char *code = "7KQ2M9XD4TBAWP3R", *shown = "7KQ2-M9XD-4TBA-WP3R";
    char line[160];
    snprintf(line, sizeof line, "code %s here", code); CHECK(pn_local_code_at(line, line + 5) == 16, "a code in a line");
    snprintf(line, sizeof line, "(%s)", shown); CHECK(pn_local_code_at(line, line + 1) == 19, "a code as it is shown");
    CHECK(!pn_local_code_at("0123456789abcdef", "0123456789abcdef"), "lower case hex is no code");
    CHECK(!pn_local_code_at("7KQ2M9XD4TBAWP3", "7KQ2M9XD4TBAWP3"), "15 symbols are none");
    CHECK(!pn_local_code_at("7KQ2M9XD4TBAWP3RX", "7KQ2M9XD4TBAWP3RX"), "17 are none");
    { static const char after[] = "x7KQ2M9XD4TBAWP3R"; CHECK(!pn_local_code_at(after, after + 1), "after a letter: none"); }   // one string: the start and the place in it
    CHECK(!pn_local_code_at("7KQ2-M9XD4TBAWP3R", "7KQ2-M9XD4TBAWP3R"), "groups half way: none");
    CHECK(!pn_local_code_at("7KQ2M9XD4TBAWP3I", "7KQ2M9XD4TBAWP3I"), "I is not in the alphabet");
}

// ---------- a minimal relay (coop_int.h PKR1 and PRU1, and the notes' BIND DIRECT flag and X_PEER), on 127.0.0.1 ----------
enum { RC_MAX = 64, RU_MAX = 64 };
typedef struct { int fd, kind, pair, xflag, hello_n, joined; uint8_t hello[32], room[16]; uint32_t vid, cookie; int64_t at; int ui; } rconn;
static struct {
    pthread_t th; atomic_int run; int lfd, ufd; uint16_t port;
    pthread_mutex_t mu;
    rconn c[RC_MAX];
    struct { uint64_t tok; int other, used, bound, direct; uint32_t ip; uint16_t port; } u[RU_MAX];
    uint8_t *tap; size_t tapn, tapcap;
    int joins, attaches, peers_sent, data_fwd, direct_binds, hosts;
    volatile int kill_pairs, replay_last, drop_udp; int64_t hold_joins_until;
    // a slow room: every byte the relay passes to or from a link of room slow_room waits delay_ms (a mobile link's latency, each way); a stalled
    // room: until stall_until its links are not read and every UDP packet is dropped (a Wi-Fi drop on the way)
    uint8_t slow_room[16]; int delay_ms; int64_t stall_until;
    struct { int64_t at; int to; size_t n; uint8_t *b; } q[512]; int qh, qn;   // drop_udp: every UDP packet dropped (a network that blocks UDP)   // hold: JOINs answered TIMEOUT until then (a resume that takes a while)
    uint8_t last_data[2048]; size_t last_n; uint32_t last_ip; uint16_t last_port;
    uint32_t next_vid;
} R;
static void tap(const uint8_t *p, size_t n) {
    if (R.tapn + n > R.tapcap) { uint8_t *m = realloc(R.tap, (R.tapn + n) * 2 + 4096); if (!m) return; R.tap = m; R.tapcap = (R.tapn + n) * 2 + 4096; }
    memcpy(R.tap + R.tapn, p, n); R.tapn += n;
}
static int r_slow(int i) { return R.delay_ms > 0 && i >= 0 && R.c[i].fd >= 0 && R.c[i].hello_n == 32 && !memcmp(R.c[i].room, R.slow_room, 16); }
static int r_idx(int fd) { for (int i = 0; i < RC_MAX; i++) if (R.c[i].fd == fd) return i; return -1; }
static void r_out(int to, const uint8_t *b, size_t n) {   // to a link: at once, or after delay_ms for a slow room's (in order)
    if (!r_slow(to) || R.qn == (int)(sizeof R.q / sizeof R.q[0])) { if (send(R.c[to].fd, b, n, MSG_NOSIGNAL) != (ssize_t)n) { /* closed: seen next read */ } return; }
    int k = (R.qh + R.qn++) % (int)(sizeof R.q / sizeof R.q[0]);
    R.q[k].at = now_ms() + R.delay_ms; R.q[k].to = to; R.q[k].n = n; R.q[k].b = malloc(n); memcpy(R.q[k].b, b, n);
}
static void r_due(void) {
    int64_t now = now_ms();
    while (R.qn && R.q[R.qh].at <= now) {
        int to = R.q[R.qh].to;
        if (R.c[to].fd >= 0 && send(R.c[to].fd, R.q[R.qh].b, R.q[R.qh].n, MSG_NOSIGNAL) != (ssize_t)R.q[R.qh].n) { /* closed */ }
        free(R.q[R.qh].b); R.qh = (R.qh + 1) % (int)(sizeof R.q / sizeof R.q[0]); R.qn--;
    }
}
static void r_send16(int fd, int type, int code, uint32_t arg, uint32_t cookie) {
    uint8_t m[16] = {0}; put32(m, RLY_MAGIC); m[4] = (uint8_t)type; m[5] = (uint8_t)code; put32(m + 8, arg); put32(m + 12, cookie);
    int i = r_idx(fd);
    if (i >= 0) r_out(i, m, 16); else if (send(fd, m, 16, MSG_NOSIGNAL) != 16) { /* closed: seen next read */ }
}
static void r_close(int i) {
    rconn *c = &R.c[i];
    if (c->fd < 0) return;
    close(c->fd); c->fd = -1;
    int p = c->pair; c->pair = -1;
    if (p >= 0 && R.c[p].fd >= 0) { R.c[p].pair = -1; close(R.c[p].fd); R.c[p].fd = -1; }   // a pair ends with either side
    // a HOST link closing closes the room only: paired links stay (the notes, 2.4)
}
static int r_token(int other) {   // a fresh UDP token entry
    for (int i = 0; i < RU_MAX; i++) if (!R.u[i].used) { memset(&R.u[i], 0, sizeof R.u[i]); R.u[i].used = 1; R.u[i].other = other; uint64_t t = 0; while (!t) { t = (uint64_t)rnd() << 32 ^ (uint64_t)rnd() << 8 ^ (uint64_t)i; } R.u[i].tok = t; return i; }
    return -1;
}
static void r_pair(int j, int a) {
    rconn *v = &R.c[j], *h = &R.c[a];
    v->pair = a; h->pair = j;
    int uj = -1, ua = -1;
    if (v->xflag && h->xflag) { uj = r_token(-1); ua = r_token(uj); if (uj >= 0) R.u[uj].other = ua; }
    if (uj >= 0 && ua >= 0) { r_send16(v->fd, RLY_X_UDP, 0, (uint32_t)R.u[uj].tok, (uint32_t)(R.u[uj].tok >> 32)); r_send16(h->fd, RLY_X_UDP, 0, (uint32_t)R.u[ua].tok, (uint32_t)(R.u[ua].tok >> 32)); }
    r_send16(v->fd, RLY_OK, 0, 0, 0);
}
static void r_hello(int i) {
    rconn *c = &R.c[i]; uint8_t *h = c->hello;
    if (get32(h) != RLY_MAGIC || h[5] != 1) { r_close(i); return; }
    c->kind = h[4]; c->xflag = h[6] == RLY_X_UDP; memcpy(c->room, h + 8, 16);
    if (c->kind == RLY_HOST) {
        for (int k = 0; k < RC_MAX; k++) if (k != i && R.c[k].fd >= 0 && R.c[k].kind == RLY_HOST && !memcmp(R.c[k].room, c->room, 16)) { r_send16(c->fd, RLY_ERR, RLY_E_TAKEN, 0, 0); r_close(i); return; }
        R.hosts++; r_send16(c->fd, RLY_OK, 0, 0, 0);
    } else if (c->kind == RLY_JOIN) {
        R.joins++;
        if (now_ms() < R.hold_joins_until) { r_send16(c->fd, RLY_ERR, RLY_E_TIMEOUT, 0, 0); r_close(i); return; }
        int host = -1;
        for (int k = 0; k < RC_MAX && host < 0; k++) if (R.c[k].fd >= 0 && R.c[k].kind == RLY_HOST && !memcmp(R.c[k].room, c->room, 16)) host = k;
        if (host < 0) { r_send16(c->fd, RLY_ERR, RLY_E_NOROOM, 0, 0); r_close(i); return; }
        c->vid = ++R.next_vid; c->cookie = (uint32_t)rnd();
        r_send16(R.c[host].fd, RLY_VISITOR, 0, c->vid, c->cookie);
    } else if (c->kind == RLY_ATTACH) {
        R.attaches++;
        uint32_t vid = get32(h + 24), cookie = get32(h + 28); int j = -1;
        for (int k = 0; k < RC_MAX && j < 0; k++) if (R.c[k].fd >= 0 && R.c[k].kind == RLY_JOIN && R.c[k].pair < 0 && R.c[k].vid == vid && R.c[k].cookie == cookie) j = k;
        if (j < 0) { r_close(i); return; }
        r_pair(j, i);
    } else r_close(i);
}
static void r_udp(void) {
    uint8_t b[2048]; struct sockaddr_in sa = {0}; socklen_t sl = sizeof sa;
    ssize_t k = recvfrom(R.ufd, b, sizeof b, 0, (struct sockaddr *)&sa, &sl);
    if (k < 16 || get32(b) != RLY_X_UMAGIC || R.drop_udp || now_ms() < R.stall_until) return;
    uint64_t tok = get64(b + 8); int i = -1;
    for (int q = 0; q < RU_MAX && i < 0; q++) if (R.u[q].used && R.u[q].tok == tok) i = q;
    if (i < 0) return;
    uint32_t ip = ntohl(sa.sin_addr.s_addr); uint16_t port = ntohs(sa.sin_port);
    int o = R.u[i].other;
    if (b[4] == RLY_XU_BIND && k == 16) {
        R.u[i].ip = ip; R.u[i].port = port; R.u[i].bound = 1; R.u[i].direct = b[5] & RLY_XU_DIRECT;
        if (R.u[i].direct) R.direct_binds++;
        uint8_t m[24] = {0}; put32(m, RLY_X_UMAGIC); m[4] = RLY_XU_BOUND; m[5] = o >= 0 && R.u[o].bound; put64(m + 8, tok);
        sendto(R.ufd, m, 16, 0, (struct sockaddr *)&sa, sl);
        if (o >= 0 && R.u[i].direct && R.u[o].direct && R.u[o].bound) {   // both asked: each its other end's endpoint
            m[4] = RLY_XU_PEER; m[5] = 0; m[16] = (uint8_t)(R.u[o].ip >> 24); m[17] = (uint8_t)(R.u[o].ip >> 16); m[18] = (uint8_t)(R.u[o].ip >> 8); m[19] = (uint8_t)R.u[o].ip;
            m[20] = (uint8_t)(R.u[o].port >> 8); m[21] = (uint8_t)R.u[o].port;
            sendto(R.ufd, m, RLY_X_PEER_LEN, 0, (struct sockaddr *)&sa, sl); R.peers_sent++;
        }
    } else if (b[4] == RLY_XU_DATA && R.u[i].bound && ip == R.u[i].ip && port == R.u[i].port && o >= 0 && R.u[o].bound) {
        tap(b + 16, (size_t)k - 16);
        put64(b + 8, R.u[o].tok);
        struct sockaddr_in to = {0}; to.sin_family = AF_INET; to.sin_addr.s_addr = htonl(R.u[o].ip); to.sin_port = htons(R.u[o].port);
        sendto(R.ufd, b, (size_t)k, 0, (struct sockaddr *)&to, sizeof to); R.data_fwd++;
        memcpy(R.last_data, b, (size_t)k); R.last_n = (size_t)k; R.last_ip = R.u[o].ip; R.last_port = R.u[o].port;
    }
}
static void *r_main(void *arg) {
    (void)arg;
    while (R.run) {
        struct pollfd f[RC_MAX + 2]; int idx[RC_MAX + 2], k = 0;
        pthread_mutex_lock(&R.mu);
        if (R.kill_pairs) { for (int i = 0; i < RC_MAX; i++) if (R.c[i].fd >= 0 && R.c[i].pair >= 0) r_close(i); R.kill_pairs = 0; }
        if (R.replay_last && R.last_n) {   // a forwarded DATA packet again, as it was: the receiver must refuse it as a repeat
            struct sockaddr_in to = {0}; to.sin_family = AF_INET; to.sin_addr.s_addr = htonl(R.last_ip); to.sin_port = htons(R.last_port);
            sendto(R.ufd, R.last_data, R.last_n, 0, (struct sockaddr *)&to, sizeof to); R.replay_last = 0;
        }
        f[k].fd = R.lfd; f[k].events = POLLIN; idx[k++] = -1;
        f[k].fd = R.ufd; f[k].events = POLLIN; idx[k++] = -2;
        int stalled = now_ms() < R.stall_until;
        for (int i = 0; i < RC_MAX; i++) if (R.c[i].fd >= 0 && !(stalled && R.c[i].hello_n == 32 && !memcmp(R.c[i].room, R.slow_room, 16))) { f[k].fd = R.c[i].fd; f[k].events = POLLIN; idx[k++] = i; }
        pthread_mutex_unlock(&R.mu);
        poll(f, (nfds_t)k, R.qn ? 2 : 10);
        pthread_mutex_lock(&R.mu);
        r_due();
        for (int q = 0; q < k; q++) {
            if (!f[q].revents) continue;
            if (idx[q] == -1) {
                int s = accept(R.lfd, NULL, NULL);
                if (s < 0) continue;
                int slot = -1; for (int i = 0; i < RC_MAX && slot < 0; i++) if (R.c[i].fd < 0) slot = i;
                if (slot < 0) { close(s); continue; }
                memset(&R.c[slot], 0, sizeof R.c[slot]); R.c[slot].fd = s; R.c[slot].pair = -1; R.c[slot].at = now_ms();
            } else if (idx[q] == -2) r_udp();
            else {
                int i = idx[q]; rconn *c = &R.c[i];
                if (c->fd < 0) continue;
                if (c->hello_n < 32) {
                    ssize_t n = recv(c->fd, c->hello + c->hello_n, (size_t)(32 - c->hello_n), 0);
                    if (n <= 0) { r_close(i); continue; }
                    c->hello_n += (int)n;
                    if (c->hello_n == 32) r_hello(i);
                    continue;
                }
                uint8_t b[8192]; ssize_t n = recv(c->fd, b, sizeof b, 0);
                if (n <= 0) { r_close(i); continue; }
                if (c->pair >= 0 && R.c[c->pair].fd >= 0) {
                    tap(b, (size_t)n);
                    if (r_slow(i) || r_slow(c->pair)) r_out(c->pair, b, (size_t)n);
                    else if (send(R.c[c->pair].fd, b, (size_t)n, MSG_NOSIGNAL) != n) r_close(i);
                }
                else if (c->kind == RLY_HOST) for (ssize_t o = 0; o + 16 <= n; o += 16) if (get32(b + o) == RLY_MAGIC && b[o + 4] == RLY_PING) r_send16(c->fd, RLY_PONG, 0, 0, 0);
            }
        }
        pthread_mutex_unlock(&R.mu);
    }
    return NULL;
}
static void relay_start(uint16_t port) {
    R.lfd = socket(AF_INET, SOCK_STREAM, 0); R.ufd = socket(AF_INET, SOCK_DGRAM, 0);
    assert(R.lfd >= 0 && R.ufd >= 0);
    int one = 1; setsockopt(R.lfd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one); setsockopt(R.ufd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
    struct sockaddr_in sa = {0}; sa.sin_family = AF_INET; sa.sin_addr.s_addr = htonl(0x7F000001); sa.sin_port = htons(port);
    assert(!bind(R.lfd, (struct sockaddr *)&sa, sizeof sa) && !listen(R.lfd, 64) && !bind(R.ufd, (struct sockaddr *)&sa, sizeof sa));
    R.port = port;
    for (int i = 0; i < RC_MAX; i++) R.c[i].fd = -1;
    R.run = 1;
    assert(!pthread_create(&R.th, NULL, r_main, NULL));
}
static void relay_stop(void) {   // the relay is gone: every link and token with it
    R.run = 0; pthread_join(R.th, NULL);
    for (int i = 0; i < RC_MAX; i++) if (R.c[i].fd >= 0) { close(R.c[i].fd); R.c[i].fd = -1; }
    memset(R.u, 0, sizeof R.u);
    close(R.lfd); close(R.ufd);
}
static int tap_has(const void *m, size_t n) {
    pthread_mutex_lock(&R.mu);
    int hit = 0;
    for (size_t i = 0; !hit && R.tapn >= n && i <= R.tapn - n; i++) hit = !memcmp(R.tap + i, m, n);
    pthread_mutex_unlock(&R.mu);
    return hit;
}
static size_t tap_len(void) { pthread_mutex_lock(&R.mu); size_t k = R.tapn; pthread_mutex_unlock(&R.mu); return k; }
static int rget(volatile int *v) { pthread_mutex_lock(&R.mu); int x = *v; pthread_mutex_unlock(&R.mu); return x; }

// ---------- nodes ----------
#define ROOM_CODE "7KQ2-M9XD-4TBA-WP3R"
#define ROOM_NORM "7KQ2M9XD4TBAWP3R"
#define RELAY_PORT 47781
static coop_node *mk(const char *mode, const char *uid, int inet, const char *room, int relay, int access) {
    coop_cfg c; char err[320] = "", rl[32];
    snprintf(rl, sizeof rl, "127.0.0.1:%d", RELAY_PORT);
    int r = coop_cfg_parse_ex(&c, mode, uid, inet ? "1" : NULL, room, relay ? rl : NULL, err, sizeof err);
    if (r <= 0) fprintf(stderr, "cfg %s: %s\n", mode, err);
    assert(r > 0);
    c.discovery = 0; c.bind_loopback = 1; c.hooks.log = logline; c.access = access;
    coop_node *n = coop_create(&c);
    assert(n);
    return n;
}
static uint8_t netcfg[0x20], sec[0x44];
static void host_room(coop_node *h) {
    uint8_t user[0x30] = {0}; memcpy(user, "Lena", 4);
    assert(coop_ldn_initialize(h) == 0 && coop_ldn_open_ap(h) == 0 && coop_ldn_create_network(h, netcfg, sec, user) == 0);
}
static uint32_t join(coop_node *s, const char *name) {   // Initialize, OpenStation, Scan (the first network found), Connect
    uint8_t user[0x30] = {0}; snprintf((char *)user, sizeof user, "%s", name);
    if (coop_ldn_state(s) == COOP_LS_NONE) assert(coop_ldn_initialize(s) == 0);
    if (coop_ldn_state(s) == COOP_LS_INITIALIZED) assert(coop_ldn_open_station(s) == 0);
    static uint8_t found[0x480 * 8]; int count = 0;
    for (int i = 0; i < 20 && !count; i++) { coop_ldn_scan(s, found, &count, 8, NULL, 0); if (!count) sleep_ms(100); }
    if (!count) return COOP_LDN_CONNECT_NOT_FOUND;
    return coop_ldn_connect(s, found, sec, user, 1, 0);
}
static uint32_t vip(coop_node *n) { uint32_t ip = 0, m = 0; coop_ldn_ipv4(n, &ip, &m); return ip; }
// One game datagram from a to b's port 5000 (a socket each), size bytes with a marker at the start; 1 when b gets it whole
static int sock_of(coop_node *n) { int fd = coop_vnet_socket(n, 2, 2, 17); uint8_t sa[16] = {16, 2, 0x13, 0x88}; coop_vnet_bind(n, fd, sa, 16); coop_vnet_fcntl(n, fd, 4, 0x800); return fd; }
static int send_to(coop_node *a, int afd, coop_node *b, const uint8_t *p, size_t n) {
    uint32_t ip = vip(b); uint8_t to[16] = {16, 2, 0x13, 0x88, (uint8_t)(ip >> 24), (uint8_t)(ip >> 16), (uint8_t)(ip >> 8), (uint8_t)ip};
    return coop_vnet_sendto(a, afd, p, n, 0, to, 16) == (int64_t)n;
}
static int got(coop_node *b, int bfd, const uint8_t *p, size_t n, int ms) {
    static uint8_t buf[4200];
    for (int64_t end = now_ms() + ms; now_ms() < end;) {
        int64_t r = coop_vnet_recvfrom(b, bfd, buf, sizeof buf, 0, NULL, NULL);
        if (r == (int64_t)n && !memcmp(buf, p, n)) return 1;
        if (r < 0) sleep_ms(5);
    }
    return 0;
}
static int xfer(coop_node *a, int afd, coop_node *b, int bfd, const uint8_t *p, size_t n) {   // sent again a few times: UDP may drop one
    for (int i = 0; i < 5; i++) { send_to(a, afd, b, p, n); if (got(b, bfd, p, n, 400)) return 1; }
    return 0;
}
static char room[4096];
static const char *R_(coop_node *n) { local_room(n, room, sizeof room); return room; }
static int has(const char *line) { char want[256]; snprintf(want, sizeof want, "\n%s\n", line); char r2[4100]; snprintf(r2, sizeof r2, "\n%s", room); return strstr(r2, want) != NULL; }
static int has_prefix(const char *line) { char want[256]; snprintf(want, sizeof want, "\n%s", line); char r2[4100]; snprintf(r2, sizeof r2, "\n%s", room); return strstr(r2, want) != NULL; }
static coop_stats st(coop_node *n) { coop_stats s; coop_get_stats(n, &s); return s; }
static int link_lost(const char *r) {   // the link= line's lost ms; -1 without one
    const char *l = strstr(r, "\nlink="); if (!l) return -1;
    int ms, loss, lost; char route[16];
    return sscanf(l + 6, "%d\t%d\t%15[a-z]\t%d", &ms, &loss, route, &lost) == 4 ? lost : -1;
}
static int parked(coop_node *h) { int k = 0; cnode_lock(h); for (int i = 0; i < HOST_CONNS; i++) k += h->hc[i].state == CONN_PARKED; cnode_unlock(h); return k; }
static int node_of(coop_node *s) { cnode_lock(s); int k = s->self; cnode_unlock(s); return k; }
static void rooms_for(coop_node *s, coop_node *h, int with_info) {   // the lobby's room as the app hands it on: the code, the relay, the host's NetworkInfo
    static char spec[2048], info[1600];
    info[0] = 0;
    if (with_info) assert(online_netinfo(h, info, sizeof info) == 1536);
    snprintf(spec, sizeof spec, "%s\t127.0.0.1:%d\t%s\n", ROOM_CODE, RELAY_PORT, info);
    assert(online_rooms(s, spec) == 1);
}

int main(int argc, char **argv) {
    verbose = argc > 1 && !strcmp(argv[1], "-v");
    pthread_mutex_init(&R.mu, NULL);
    rfc8439();
    stats_and_scrubber();
    netcfg[0x10] = 1; netcfg[0x12] = 8; netcfg[0x14] = 1; sec[0] = 1; sec[2] = 4; memcpy(sec + 4, "race", 4);

    // ---------- the bridge's parsers ----------
    CHECK(online_rooms(NULL, "") == -1 && online_block(NULL, "") == -1 && online_netinfo(NULL, room, sizeof room) == 0 && !room[0], "no node: nothing");
    uint8_t raw[0x480], dec[0x480]; char b64[1600];
    for (int i = 0; i < 0x480; i++) raw[i] = (uint8_t)(i * 31 + 7);
    CHECK(b64_enc(raw, 0x480, b64, sizeof b64) == 1536 && !b64_dec(b64, 1536, dec, 0x480) && !memcmp(raw, dec, 0x480), "base64 there and back (0x480 bytes)");
    CHECK(b64_enc(raw, 0x480, b64, 1536) == 0 && !b64[0], "base64 that does not fit: nothing");
    CHECK(b64_dec(b64, 1535, dec, 0x480) == -1, "a NetworkInfo of the wrong size: refused");
    uint8_t three[3] = {1, 2, 3}; char t4[8]; b64_enc(three, 1, t4, sizeof t4);
    CHECK(!strcmp(t4, "AQ==") && b64_dec("AQ==", 4, three, 1) == 0 && three[0] == 1 && b64_dec("A===", 4, three, 1) == -1 && b64_dec("AQ=A", 4, three, 1) == -1,
          "base64 padding as it must be");

    // ---------- protocol 4 on the LAN beside an old Local guest (protocol 2) ----------
    coop_node *H = mk("auto:47771", "11111111111111110000000000000001", 1, ROOM_CODE, 1, COOP_ACCESS_CODE);
    coop_node *S4 = mk("auto:47772", "22222222222222220000000000000002", 1, NULL, 1, COOP_ACCESS_CODE);   // online on, its own code for hosting
    coop_node *S2 = mk("auto:47773", "33333333333333330000000000000003", 0, NULL, 0, 0);                 // an old Local guest: no internet play
    relay_start(RELAY_PORT);
    R_(H); CHECK(has("v=2") && has("role=host") && has("code=" ROOM_NORM) && has("access=code") && has("relay=off"), "a host before its room: v=2, its code, access, no relay room yet");
    host_room(H);
    WAIT_FOR(strstr(R_(H), "relay=up"), 4000);
    CHECK(has("relay=up") && has("phase=open"), "the room opens at the relay too: one room, two ways in");
    WAIT_FOR((R_(H), has_prefix("relay_ms=")), 7000);
    CHECK(has_prefix("relay_ms="), "the host's RTT to the relay, for the lobby");
    char hosts[256];
    snprintf(hosts, sizeof hosts, "Lena\t127.0.0.1\t47771\t%s\n", ROOM_CODE);
    CHECK(local_hosts(S4, hosts) == 1 && !strcmp(S4->disc.e[0].room, ROOM_NORM), "hosts line with a 4th field: the beacon's code");
    snprintf(hosts, sizeof hosts, "Lena\t127.0.0.1\t47771\t\n");
    CHECK(local_hosts(S2, hosts) == 1 && !S2->disc.e[0].room[0], "and with an empty 4th field: none");
    snprintf(hosts, sizeof hosts, "Lena\t127.0.0.1\t47771\tNOT-A-CODE\nX\t127.0.0.1\t1\t" ROOM_CODE "\textra\n");
    CHECK(local_hosts(S2, hosts) == 1 && !S2->disc.e[0].room[0], "a bad code: the host without one; a 5th field: the line left out");
    snprintf(hosts, sizeof hosts, "Lena\t127.0.0.1\t47771\n");
    CHECK(local_hosts(S2, hosts) == 1, "the old three fields still work");
    CHECK(join(S4, "Kai") == 0 && coop_ldn_state(S4) == COOP_LS_STATION_CONNECTED, "a station with the code joins on the LAN");
    CHECK(join(S2, "Mara") == 0, "an old Local guest joins beside it (protocol 2)");
    coop_stats hs = st(H);
    CHECK(hs.encrypted == 1 && hs.links == 2, "the host: one encrypted link, one plain (protocol 2 from the LAN)");
    int fh = sock_of(H), f4 = sock_of(S4), f2 = sock_of(S2);
    uint8_t pay[1460]; for (size_t i = 0; i < sizeof pay; i++) pay[i] = (uint8_t)(i * 13 + 1);
    memcpy(pay, "GAME-PAYLOAD-IN-CLEAR?", 23);   // with its NUL: the relay must never see these 22 bytes
    CHECK(xfer(S4, f4, S2, f2, pay, 200), "protocol 4 station to protocol 2 station, through the host");
    CHECK(xfer(S2, f2, S4, f4, pay, 200), "and back");
    CHECK(xfer(H, fh, S4, f4, pay, 1460) && xfer(S4, f4, H, fh, pay, 1460), "1460 bytes (the control link, sealed) both ways");
    WAIT_FOR(strstr(R_(S4), "link=") && !strstr(room, "link=-1"), 3000);
    CHECK(has_prefix("link=") && strstr(room, "\tlan\t0\n") && !strstr(room, "link=-1"), "the station's link: measured ms, route lan, not lost");
    char want[200];
    R_(H);
    snprintf(want, sizeof want, "node=0\t169.254.%u.1\tLena\t11111111111111110000000000000001\t0\t0\tself\t", vip(H) >> 8 & 0xFF);
    CHECK(has_prefix(want), "the host's own node line: its player ID, route self");
    snprintf(want, sizeof want, "node=%d\t169.254.%u.%u\tKai\t22222222222222220000000000000002\t", node_of(S4), vip(H) >> 8 & 0xFF, node_of(S4) + 1);
    CHECK(has_prefix(want), "a station's line on the host: its player ID (as DM_UID writes it)");
    CHECK(strstr(room, "\tlan\t") != NULL && !strstr(room, "\t-1\t-1\t-\t"), "every station measured, routes lan");
    R_(S4);
    snprintf(want, sizeof want, "node=0\t169.254.%u.1\tLena\t-\t", vip(H) >> 8 & 0xFF); CHECK(has_prefix(want), "on a station: the host's line without its ID");
    CHECK(!has_prefix("code=") && !has_prefix("access=") && !has_prefix("relay="), "a station shows no host lines");
    snprintf(want, sizeof want, "node=%d\t169.254.%u.%u\tMara\t-\t-1\t-1\t-\t-1\t-1", node_of(S2), vip(H) >> 8 & 0xFF, node_of(S2) + 1);
    CHECK(has(want), "another station: known by name only");

    // ---------- an online room through the relay: listed from the lobby's NetworkInfo, dialled only to join ----------
    coop_node *SR = mk("auto:47774", "44444444444444440000000000000004", 1, NULL, 1, COOP_ACCESS_CODE);
    coop_online_set(H, COOP_ACCESS_CODE, 0); coop_online_set(SR, COOP_ACCESS_CODE, 0);   // the app said: no hiding, the direct path may be tried
    rooms_for(SR, H, 1);
    assert(coop_ldn_initialize(SR) == 0 && coop_ldn_open_station(SR) == 0);
    int joins0 = rget(&R.joins);
    static uint8_t found[0x480 * 8]; int count = 0;
    coop_ldn_scan(SR, found, &count, 8, NULL, 0);
    CHECK(count == 1 && !memcmp(found, H->info, 0x20), "a scan lists the online room from the lobby's NetworkInfo");
    sleep_ms(300);
    CHECK(rget(&R.joins) == joins0, "without dialling the relay");
    uint8_t ku[0x30] = {0}; memcpy(ku, "Sam", 3);
    CHECK(coop_ldn_connect(SR, found, sec, ku, 1, 0) == 0 && rget(&R.joins) == joins0 + 1, "Connect dials the relay with the code, and joins");
    R_(H); CHECK(has("count=4"), "four in the room: two ways in at once");
    int fr = sock_of(SR);
    CHECK(xfer(SR, fr, S2, f2, pay, 300) && xfer(S2, f2, SR, fr, pay, 300), "the relay station and the old Local guest, through the host");
    CHECK(xfer(SR, fr, H, fh, pay, 1460) && xfer(H, fh, SR, fr, pay, 1460), "1460 bytes through the relay (its TCP link)");
    WAIT_FOR(st(SR).direct == 1 && st(H).direct == 1, 5000);
    CHECK(st(SR).direct == 1 && st(H).direct == 1 && rget(&R.peers_sent) >= 1, "the direct path: X_PEER, a probe answered (the other end learns the address from the sealed probe)");
    int fwd0 = rget(&R.data_fwd);
    for (int i = 0; i < 20; i++) { CHECK(xfer(SR, fr, H, fh, pay, 400), "datagrams the direct path"); }
    CHECK(rget(&R.data_fwd) == fwd0, "none through the relay while the direct path is up");
    R_(SR); CHECK(strstr(room, "\tdirect\t0\n") != NULL, "the station's link says direct");
    CHECK(!tap_has("GAME-PAYLOAD-IN-CLEAR?", 22) && tap_len() > 1000, "the relay carried the game's bytes and never saw them in clear");
    // a forwarded DATA packet again: refused as a repeat; X_PEER from anyone but the relay: ignored
    uint64_t rep0 = st(H).replays + st(SR).replays;
    pthread_mutex_lock(&R.mu); R.replay_last = 1; pthread_mutex_unlock(&R.mu);
    WAIT_FOR(st(H).replays + st(SR).replays > rep0, 2000);
    CHECK(st(H).replays + st(SR).replays > rep0, "a datagram replayed: refused");
    {
        cnode_lock(SR); peer *up = cmp_up(SR); uint64_t xt = up->c.x_rtok; uint32_t dip = up->c.d_ip; csock xs = SR->x_rsock; uint16_t xport = 0;
        struct sockaddr_in me; socklen_t ml = sizeof me; getsockname(xs, (struct sockaddr *)&me, &ml); xport = ntohs(me.sin_port); cnode_unlock(SR);
        int fake = socket(AF_INET, SOCK_DGRAM, 0);
        uint8_t m[24] = {0}; put32(m, RLY_X_UMAGIC); m[4] = RLY_XU_PEER; put64(m + 8, xt); m[16] = 10; m[17] = 9; m[18] = 9; m[19] = 9; m[21] = 99;
        struct sockaddr_in to = {0}; to.sin_family = AF_INET; to.sin_addr.s_addr = htonl(0x7F000001); to.sin_port = htons(xport);
        sendto(fake, m, sizeof m, 0, (struct sockaddr *)&to, sizeof to);
        uint8_t junk[64]; memset(junk, 0x41, sizeof junk); put32(junk, MP_UMAGIC4); put64(junk + 8, SR->token);   // a sealed-looking datagram without the key
        uint64_t bt = st(SR).bad_input;
        sendto(fake, junk, sizeof junk, 0, (struct sockaddr *)&to, sizeof to);
        sleep_ms(200); close(fake);
        cnode_lock(SR); CHECK(cmp_up(SR)->c.d_ip == dip, "an X_PEER not from the relay changes nothing"); cnode_unlock(SR);
        // from the relay itself, a private address (the relay is on loopback here): ignored too, also past the one-endpoint-per-try pause
        cnode_lock(SR); cmp_up(SR)->c.d_since = 0; cnode_unlock(SR);
        pthread_mutex_lock(&R.mu); sendto(R.ufd, m, RLY_X_PEER_LEN, 0, (struct sockaddr *)&to, sizeof to); pthread_mutex_unlock(&R.mu);
        sleep_ms(200);
        cnode_lock(SR); CHECK(cmp_up(SR)->c.d_ip == dip, "an X_PEER from the relay naming another network's private host: ignored"); cnode_unlock(SR);
        CHECK(st(SR).bad_input > bt, "a datagram without the key: dropped");
    }

    // ---------- the resume: the relay drops the pair, the station is back on the same node and the game sees nothing ----------
    int self = node_of(SR); uint64_t gen = H->info_gen, res0 = st(H).resumes;
    pthread_mutex_lock(&R.mu); R.kill_pairs = 1; R.hold_joins_until = now_ms() + 800; pthread_mutex_unlock(&R.mu);
    int left = 0; int64_t t0 = now_ms(); int sawlost = 0;
    int hostsaw = 0; char nodeline[64]; snprintf(nodeline, sizeof nodeline, "node=%d\t", self);
    while (now_ms() - t0 < 6000 && (st(H).resumes == res0 || !st(SR).resumes)) {
        left |= coop_ldn_state(SR) != COOP_LS_STATION_CONNECTED; R_(SR); sawlost |= link_lost(room) > 0;
        R_(H); const char *nl = strstr(room, nodeline);   // the host's line for it: the 9th field, its silence
        if (nl) { const char *e = strchr(nl, '\n'), *t = e; while (t > nl && t[-1] != '\t') t--; hostsaw |= t < e && atoi(t) > 0; }
        sleep_ms(20);
    }
    CHECK(st(H).resumes == res0 + 1 && st(SR).resumes == 1, "back in the room through the relay");
    CHECK(!left && node_of(SR) == self && H->info_gen == gen, "the game saw nothing: still connected, the same node, the same NetworkInfo");
    CHECK(sawlost, "meanwhile its link line said how long it was lost");
    CHECK(hostsaw, "and the host's node line for it said it dropped (lost ms), not that it left");
    R_(H); snprintf(want, sizeof want, "node=0\t169.254.%u.1\tLena\t11111111111111110000000000000001\t0\t0\tself\t", vip(H) >> 8 & 0xFF);
    CHECK(has_prefix(want) && strstr(strstr(room, want), "\t0\n") , "the host's own line ends in lost 0");
    WAIT_FOR((R_(SR), link_lost(room) == 0), 2000);
    CHECK(xfer(SR, fr, H, fh, pay, 300) && xfer(H, fh, SR, fr, pay, 300), "datagrams again after the resume");
    // a RESUMED without the proof of the resume token (what a stand-in with the code but not the token sends): not taken, the station goes on
    // trying, and once the real answer comes it is back
    {
        uint64_t hres = st(H).resumes, sres = st(SR).resumes, bad = st(SR).bad_input;
        pthread_mutex_lock(&log_mu); size_t log0 = logn; pthread_mutex_unlock(&log_mu);
        coop_test_bad_resumed = 1;
        pthread_mutex_lock(&R.mu); R.kill_pairs = 1; pthread_mutex_unlock(&R.mu);
        WAIT_FOR(st(SR).bad_input > bad, 6000);
        int lost_then = (R_(SR), link_lost(room)) > 0;
        pthread_mutex_lock(&log_mu); int said = logs && strstr(logs + log0, "a RESUMED without the proof of the resume token") != NULL; pthread_mutex_unlock(&log_mu);
        CHECK(st(H).resumes == hres && st(SR).bad_input > bad && st(SR).resumes == sres, "a RESUMED with a wrong proof: the station does not take it");
        CHECK(said && lost_then, "it says so and is still getting back in (its link line lost)");
        coop_test_bad_resumed = 0;
        WAIT_FOR(st(SR).resumes > sres, 9000);
        CHECK(st(SR).resumes == sres + 1 && coop_ldn_state(SR) == COOP_LS_STATION_CONNECTED && node_of(SR) == self, "the real answer: back on the same node");
        WAIT_FOR((R_(SR), link_lost(room) == 0), 2000);
        CHECK(xfer(SR, fr, H, fh, pay, 300), "datagrams again");
    }
    // protocol 2 on the LAN resumes too; an older guest (no timed ping, so no resume) is dropped at once as before
    {
        uint64_t r0 = st(H).resumes;
        cnode_lock(S2); cmp_up(S2)->c.closing = 2; cnode_unlock(S2);
        WAIT_FOR(st(H).resumes > r0, 6000);
        CHECK(st(H).resumes == r0 + 1 && coop_ldn_state(S2) == COOP_LS_STATION_CONNECTED && xfer(S2, f2, H, fh, pay, 200), "a protocol 2 guest comes back on the LAN");
        int k = node_of(S2);
        cnode_lock(H); for (int i = 0; i < HOST_CONNS; i++) if (H->hc[i].node == k) H->hc[i].newer = 0; cnode_unlock(H);
        cnode_lock(S2); S2->has_rtok = 0; cmp_up(S2)->c.closing = 2; cnode_unlock(S2);   // and, as an older build, it does not try to come back
        WAIT_FOR(!strstr(R_(H), "\tMara\t"), 1500);
        CHECK(!strstr(room, "\tMara\t") && !parked(H), "an older guest's node goes at once, nothing parked");
        coop_ldn_close_station(S2); coop_ldn_open_station(S2);
        CHECK(join(S2, "Mara") == 0, "it joins again");
    }
    // the station comes back from another address: its LAN path gone, every other dial goes through the relay
    {
        uint64_t r1 = st(H).resumes;
        cnode_lock(S4); peer *up = cmp_up(S4); up->port = 1; if (up->c.state != CONN_FREE) up->c.closing = 2; cnode_unlock(S4);   // port 1: nothing answers there
        WAIT_FOR(st(H).resumes > r1, 8000);
        CHECK(st(H).resumes == r1 + 1 && coop_ldn_state(S4) == COOP_LS_STATION_CONNECTED, "a LAN station with the code comes back through the relay");
        R_(S4); CHECK(strstr(room, "\trelay\t") || strstr(room, "\tdirect\t"), "now its route is the relay (or the direct path)");
        CHECK(xfer(S4, f4, S2, f2, pay, 200), "and its datagrams reach the old Local guest");
    }
    // the resume races a kick: removed while away, it hears so when it comes back
    {
        pthread_mutex_lock(&R.mu); R.kill_pairs = 1; pthread_mutex_unlock(&R.mu);
        sleep_ms(30);
        CHECK(local_kick(H, node_of(SR)) == 0, "the host removes the parked station");
        WAIT_FOR(coop_ldn_state(SR) != COOP_LS_STATION_CONNECTED, 6000);
        CHECK(coop_ldn_disconnect_reason(SR) == COOP_DR_REJECTED, "the station learns it was removed (rejected), not that it was lost");
        R_(SR); CHECK(has("phase=left") && has("reason=5"), "its room: left, rejected");
    }
    // blocked: a join is refused, and so is a resume
    {
        uint8_t uid[16]; memcpy(uid, SR->cfg.uid, 16);
        char spec[80]; snprintf(spec, sizeof spec, "zz\n%016llx%016llx\r\n%s\n", (unsigned long long)get64(uid), (unsigned long long)get64(uid + 8), "00000000000000000000000000000000");
        CHECK(online_block(H, spec) == 1, "the block list: one ID kept (a bad line and the zero ID left out)");
        coop_ldn_close_station(SR); coop_ldn_open_station(SR);
        CHECK(join(SR, "Sam") == COOP_LDN_CONNECT_REJECTED, "a blocked player's Connect: rejected");
        CHECK(online_block(H, "") == 0, "the block list cleared");
        CHECK(join(SR, "Sam") == 0, "unblocked: joins again");
        CHECK(online_block(H, spec) == 1, "blocked again while in the room: it stays (the app removes it)");
        pthread_mutex_lock(&R.mu); R.kill_pairs = 1; pthread_mutex_unlock(&R.mu);
        WAIT_FOR(coop_ldn_state(SR) != COOP_LS_STATION_CONNECTED, 6000);
        CHECK(coop_ldn_disconnect_reason(SR) == COOP_DR_REJECTED, "its resume is refused: removed (rejected)");
        online_block(H, "");
    }
    // a resume with a token the host never gave, or from another player: refused at once (not after 10 s)
    {
        coop_ldn_close_station(SR); coop_ldn_open_station(SR);
        CHECK(join(SR, "Sam") == 0, "joined again");
        cnode_lock(SR); SR->rtok[0] ^= 0x5A; cnode_unlock(SR);
        pthread_mutex_lock(&R.mu); R.kill_pairs = 1; pthread_mutex_unlock(&R.mu);
        int64_t t1 = now_ms();
        WAIT_FOR(coop_ldn_state(SR) != COOP_LS_STATION_CONNECTED, 9000);
        CHECK(coop_ldn_disconnect_reason(SR) == COOP_DR_SIGNAL_LOST && now_ms() - t1 < 6000, "a wrong token: refused, lost at once");
        WAIT_FOR(!strstr(R_(H), "\tSam\t"), 12000);
        CHECK(!strstr(room, "\tSam\t") && has("count=3"), "the host lets the parked node go after 10 s");
        coop_ldn_close_station(SR); coop_ldn_open_station(SR);
        CHECK(join(SR, "Sam") == 0, "joined again");
        cnode_lock(SR); SR->cfg.uid[0] ^= 1; cnode_unlock(SR);   // its HELLO names another player from now on
        pthread_mutex_lock(&R.mu); R.kill_pairs = 1; pthread_mutex_unlock(&R.mu);
        WAIT_FOR(coop_ldn_state(SR) != COOP_LS_STATION_CONNECTED, 9000);
        CHECK(coop_ldn_disconnect_reason(SR) == COOP_DR_SIGNAL_LOST, "the right token from another player ID: refused");
        cnode_lock(SR); SR->cfg.uid[0] ^= 1; cnode_unlock(SR);
        WAIT_FOR(!parked(H), 12000);
    }
    // counters at their end: a nonce is never used twice. The datagrams stop; a frame closes the link, and the resume brings new keys
    {
        coop_ldn_close_station(SR); coop_ldn_open_station(SR);
        CHECK(join(SR, "Sam") == 0, "joined again");
        cnode_lock(SR); conn *c = &cmp_up(SR)->c; c->useq_tx = UINT64_MAX - 1; cnode_unlock(SR);
        const uint8_t one[8] = {'l', 'a', 's', 't', '-', 'o', 'n', 'e'};
        send_to(SR, fr, H, one, 8); send_to(SR, fr, H, one, 8);
        cnode_lock(SR); uint64_t q = cmp_up(SR)->c.useq_tx; cnode_unlock(SR);
        CHECK(q == UINT64_MAX, "the last sequence number used once, then no more datagrams on UDP");
        uint64_t r2 = st(SR).resumes;
        cnode_lock(SR); cmp_up(SR)->c.seq_tx = UINT64_MAX; cnode_unlock(SR);
        WAIT_FOR(st(SR).resumes > r2, 8000);
        CHECK(st(SR).resumes == r2 + 1 && coop_ldn_state(SR) == COOP_LS_STATION_CONNECTED, "the frame counter at its end: the link closes and comes back on new keys");
        CHECK(xfer(SR, fr, H, fh, pay, 300), "and carries datagrams again");
    }

    // ---------- who can join, while the room is open ----------
    coop_node *SX = mk("auto:47775", "55555555555555550000000000000005", 1, NULL, 1, COOP_ACCESS_CODE);
    coop_online_set(SX, COOP_ACCESS_CODE, COOP_ONLINE_HIDE);   // this device hides its address
    rooms_for(SX, H, 0);   // a typed code: no NetworkInfo, dialled while the game looks
    assert(coop_ldn_initialize(SX) == 0 && coop_ldn_open_station(SX) == 0);
    count = 0; for (int i = 0; i < 30 && !count; i++) { coop_ldn_scan(SX, found, &count, 8, NULL, 0); if (!count) sleep_ms(100); }
    CHECK(count == 1, "a typed code: found by dialling the relay while the game looks");
    CHECK(coop_online_set(H, COOP_ACCESS_LAN, 0) == 0, "the host: this Wi-Fi only now");
    memset(ku, 0, sizeof ku); memcpy(ku, "Mia", 3);
    CHECK(coop_ldn_connect(SX, found, sec, ku, 1, 0) == COOP_LDN_CONNECT_REJECTED, "access switched while it joined: refused");
    WAIT_FOR(strstr(R_(H), "relay=off"), 3000);
    CHECK(has("relay=off") && has("access=lan"), "the relay room closed");
    CHECK(coop_ldn_state(SR) == COOP_LS_STATION_CONNECTED && xfer(SR, fr, H, fh, pay, 300), "the online player in the room stays");
    {   // its link drops now: no room at the relay any more, so getting back in asks about once a second (every 200 ms ran into the relay's limit)
        int j0 = rget(&R.joins);
        pthread_mutex_lock(&R.mu); R.kill_pairs = 1; pthread_mutex_unlock(&R.mu);
        sleep_ms(5000);
        int asked = rget(&R.joins) - j0;   // three stations ask here: this one, S4 on every other try, SX while its game looks (was thousands)
        CHECK(asked >= 2 && asked <= 15, "no room at the relay while getting back in: about one JOIN a second each");
        WAIT_FOR(coop_ldn_state(SR) != COOP_LS_STATION_CONNECTED, 9000);
        // its link closed through the relay and the relay has no room for the code: that reads as a stopped host (the real relay closes a
        // pair when the host's side closes, and keeps it when a host only takes its room off the internet); this test's relay closed the pair itself
        CHECK(coop_ldn_disconnect_reason(SR) == COOP_DR_DESTROYED_BY_USER, "and it is told the room ended");
    }
    CHECK(coop_online_set(H, COOP_ACCESS_PUBLIC, 0) == 0, "everyone may join now");
    WAIT_FOR(strstr(R_(H), "relay=up"), 5000);
    CHECK(has("relay=up") && has("access=public"), "the relay room open again");
    coop_ldn_close_station(SX); coop_ldn_open_station(SX);
    CHECK(join(SX, "Mia") == 0, "a station that hides its address joins through the relay");
    sleep_ms(2500);
    cnode_lock(SX); uint32_t sxd = cmp_up(SX)->c.d_ip; cnode_unlock(SX);
    CHECK(st(SX).direct == 0 && !sxd, "no direct path: it never got the host's address");
    coop_online_set(SX, COOP_ACCESS_CODE, 0);   // it stops hiding: the host's room is open to everyone, so still none
    sleep_ms(2500);
    cnode_lock(SX); sxd = cmp_up(SX)->c.d_ip; cnode_unlock(SX);
    CHECK(st(SX).direct == 0 && !sxd, "a room open to everyone stays on the relay");
    {   // relay UDP that stops mid-session (a network that starts blocking UDP, a NAT that moved): datagrams go on the link within about 2 s, and
        // back on relay UDP once it works again
        int fx = sock_of(SX); uint8_t sp[300]; memcpy(sp, pay, sizeof sp);
        WAIT_FOR(({ cnode_lock(SX); int on = cmp_up(SX)->c.x_on; cnode_unlock(SX); on; }), 5000);
        int fwd = rget(&R.data_fwd);
        CHECK(xfer(SX, fx, H, fh, sp, sizeof sp) && xfer(H, fh, SX, fx, sp, sizeof sp) && rget(&R.data_fwd) > fwd, "relay UDP carries the datagrams");
        pthread_mutex_lock(&R.mu); R.drop_udp = 1; pthread_mutex_unlock(&R.mu);
        sleep_ms(2600);
        cnode_lock(SX); uint64_t tcp0 = SX->st_tcp_tx; cnode_unlock(SX);
        int okx = 1; for (int i = 0; i < 10; i++) okx &= xfer(SX, fx, H, fh, sp, sizeof sp) && xfer(H, fh, SX, fx, sp, sizeof sp);
        cnode_lock(SX); uint64_t tcp1 = SX->st_tcp_tx; cnode_unlock(SX);
        CHECK(okx && tcp1 >= tcp0 + 10, "relay UDP blocked: every datagram still arrives, on the link");
        pthread_mutex_lock(&R.mu); R.drop_udp = 0; pthread_mutex_unlock(&R.mu);
        sleep_ms(1500);
        fwd = rget(&R.data_fwd);
        okx = 1; for (int i = 0; i < 10; i++) okx &= xfer(SX, fx, H, fh, sp, sizeof sp) && xfer(H, fh, SX, fx, sp, sizeof sp);
        CHECK(okx && rget(&R.data_fwd) >= fwd + 10, "relay UDP back: the datagrams take it again");
        coop_vnet_close(SX, fx);
    }
    {   // a room everyone can join, as the lobby lists it with its host's X25519 key: a station checks the key, so whoever else has the code
        // (the relay's operator, someone on the path) cannot answer as the host
        R_(H); const char *hk = strstr(room, "\nhost_key=");
        char key[65] = "", wrong[65] = "";
        if (hk) { memcpy(key, hk + 10, 64); key[64] = 0; }
        CHECK(hk && strspn(key, "0123456789abcdef") == 64, "the host's lines carry its key (64 hex digits)");
        memcpy(wrong, key, sizeof wrong); wrong[0] = wrong[0] == '0' ? '1' : '0';
        static char info[1600], spec[2048];
        assert(online_netinfo(H, info, sizeof info) == 1536);
        coop_node *SP = mk("auto:47776", "88888888888888880000000000000008", 1, NULL, 1, COOP_ACCESS_CODE);
        snprintf(spec, sizeof spec, "%s\t127.0.0.1:%d\t%s\t%s\n", ROOM_CODE, RELAY_PORT, info, wrong);
        CHECK(online_rooms(SP, spec) == 1, "a room with a key the station takes");
        CHECK(join(SP, "Pia") != 0 && st(SP).auth_fail > 0 && coop_ldn_state(SP) != COOP_LS_STATION_CONNECTED, "another key than the listed one: not joined");
        snprintf(spec, sizeof spec, "%s\t127.0.0.1:%d\t%s\tnot-a-key\n", ROOM_CODE, RELAY_PORT, info);
        CHECK(online_rooms(SP, spec) == 0, "a key that is not 64 hex digits: the line left out");
        coop_ldn_finalize(SP); coop_destroy(SP);
        coop_node *SK = mk("auto:47777", "99999999999999990000000000000009", 1, NULL, 1, COOP_ACCESS_CODE);
        snprintf(spec, sizeof spec, "%s\t127.0.0.1:%d\t%s\t%s\n", ROOM_CODE, RELAY_PORT, info, key);
        CHECK(online_rooms(SK, spec) == 1 && join(SK, "Kit") == 0, "the listed key: joined");
        coop_ldn_disconnect(SK); coop_ldn_finalize(SK); coop_destroy(SK);
    }
    {   // a host's process killed before its KICK got out (the player stopped the game): its links just close. A guest through the relay
        // sees its link closed and the relay with no room for the code: the room ended (destroyed by the user), well before a game's own
        // timeout, not a lost link it waits out
        coop_node *H2 = mk("auto:47778", "12121212121212120000000000000012", 1, "M9XD7KQ24TBAWP3R", 1, COOP_ACCESS_CODE);
        coop_online_set(H2, COOP_ACCESS_CODE, 0);
        host_room(H2);
        WAIT_FOR(strstr(R_(H2), "relay=up"), 5000);
        static char info2[1600], spec2[2048];
        assert(online_netinfo(H2, info2, sizeof info2) == 1536);
        coop_node *G2 = mk("auto:47779", "34343434343434340000000000000034", 1, NULL, 1, COOP_ACCESS_CODE);
        coop_online_set(G2, COOP_ACCESS_CODE, COOP_ONLINE_HIDE);
        snprintf(spec2, sizeof spec2, "M9XD7KQ24TBAWP3R\t127.0.0.1:%d\t%s\n", RELAY_PORT, info2);
        CHECK(online_rooms(G2, spec2) == 1 && join(G2, "Gus") == 0, "a guest joins a second host's room through the relay");
        pthread_mutex_lock(&log_mu); size_t log0 = logn; pthread_mutex_unlock(&log_mu);
        cnode_lock(H2);   // the kill: every socket of the host closes at once, nothing more is sent
        for (int i = 0; i < HOST_CONNS; i++) if (H2->hc[i].state != CONN_FREE && H2->hc[i].s != CSOCK_BAD) shutdown(H2->hc[i].s, SHUT_RDWR);
        if (H2->rc.state != CONN_FREE && H2->rc.s != CSOCK_BAD) shutdown(H2->rc.s, SHUT_RDWR);
        cnode_unlock(H2);
        coop_ldn_finalize(H2);   // and it never hosts again (no reopening at the relay)
        int64_t t0 = now_ms();
        WAIT_FOR(coop_ldn_state(G2) != COOP_LS_STATION_CONNECTED, 6000);
        int64_t took = now_ms() - t0;
        pthread_mutex_lock(&log_mu); int said = logs && strstr(logs + log0, "the host ended the room") != NULL; pthread_mutex_unlock(&log_mu);
        CHECK(coop_ldn_disconnect_reason(G2) == COOP_DR_DESTROYED_BY_USER && said, "the guest hears the room ended (destroyed by the user), not a lost link");
        CHECK(took < 3500, "within about two relay answers, before a game's own 4 s timeout");
        if (verbose) fprintf(stderr, "  room ended after %lld ms\n", (long long)took);
        coop_ldn_finalize(G2); coop_destroy(G2); coop_destroy(H2);
    }
    coop_online_set(H, COOP_ACCESS_CODE, 0);
    CHECK(coop_online_set(H, 3, 0) == -2 && coop_online_set(H, 0, 2) == -2 && coop_online_set(NULL, 0, 0) == -1, "bad values refused");

    // ---------- a full room: 8 players, a ninth refused ----------
    WAIT_FOR(!parked(H), 12000);   // the earlier cases' places kept for a resume are gone
    R_(H);
    int in_room = 0; sscanf(strstr(room, "count=") + 6, "%d", &in_room);
    coop_node *more[8]; int nm = 0;
    char uidb[40], mode[24];
    while (in_room < 8) {
        snprintf(uidb, sizeof uidb, "6666666666666666%016x", nm + 1); snprintf(mode, sizeof mode, "auto:%d", 47790 + nm);
        coop_node *x = mk(mode, uidb, nm % 2, NULL, nm % 2, COOP_ACCESS_CODE);
        if (nm % 2) rooms_for(x, H, 1); else { snprintf(hosts, sizeof hosts, "Lena\t127.0.0.1\t47771\n"); local_hosts(x, hosts); }
        uint32_t r = join(x, "P");
        CHECK(r == 0, "another player joins");
        more[nm++] = x; in_room++;
    }
    R_(H); CHECK(has("count=8") && has("max=8"), "eight in the room");
    coop_node *ninth = mk("auto:47799", "77777777777777770000000000000007", 1, NULL, 1, COOP_ACCESS_CODE);
    rooms_for(ninth, H, 1);
    CHECK(join(ninth, "Nine") == COOP_LDN_TOO_MANY_PLAYERS, "a ninth: too many players");

    // ---------- the relay gone and back ----------
    {
        relay_stop();
        WAIT_FOR(strstr(R_(H), "relay=down"), 25000);
        CHECK(has("relay=down"), "the relay gone: the room is down there");
        int lost = 0;
        WAIT_FOR((lost = coop_ldn_state(SX) != COOP_LS_STATION_CONNECTED), 14000);
        CHECK(lost && coop_ldn_disconnect_reason(SX) == COOP_DR_SIGNAL_LOST, "a relay station not back within 10 s: lost (signal lost)");
        CHECK(coop_ldn_state(S2) == COOP_LS_STATION_CONNECTED && xfer(S2, f2, H, fh, pay, 200), "the LAN player stays");
        relay_start(RELAY_PORT);
        WAIT_FOR(strstr(R_(H), "relay=up"), 20000);
        CHECK(has("relay=up"), "the relay back: the room opens there again");
    }

    // ---------- hostile input on the host's port ----------
    {
        uint64_t bad0 = st(H).bad_input;
        int s = socket(AF_INET, SOCK_STREAM, 0);
        struct sockaddr_in to = {0}; to.sin_family = AF_INET; to.sin_addr.s_addr = htonl(0x7F000001); to.sin_port = htons(47771);
        CHECK(!connect(s, (struct sockaddr *)&to, sizeof to), "a raw link to the host");
        uint8_t junk[256]; for (int i = 0; i < 256; i++) junk[i] = (uint8_t)rnd();
        put32(junk, 0x7FFFFFFF);
        ssize_t w = send(s, junk, sizeof junk, MSG_NOSIGNAL); (void)w;
        sleep_ms(300); close(s);
        CHECK(st(H).bad_input > bad0 && coop_ldn_state(H) == COOP_LS_AP_CREATED, "garbage: the link closed, the room unharmed");
        // the host's X25519 key is one pair for a while (host_dh): two HELLOs get the same key, so HELLOs (also the ones through the relay, which the
        // per-address limit below does not count) cost the host no X25519 before a proof. HELLOs without a proof use up no budget
        uint8_t pk[2][32]; int have = 0;
        for (int k = 0; k < 2; k++) {
            int t = socket(AF_INET, SOCK_STREAM, 0);
            if (connect(t, (struct sockaddr *)&to, sizeof to)) { close(t); continue; }
            uint8_t h[5 + MP_HELLO4_LEN] = {0}; put32(h, 1 + MP_HELLO4_LEN); h[4] = M_HELLO; put32(h + 5, MP_MAGIC); put16(h + 9, MP_PROTO_INET);
            w = send(t, h, sizeof h, MSG_NOSIGNAL);
            uint8_t rb[256]; int64_t end = now_ms() + 500; ssize_t got_n = 0;
            while (now_ms() < end && got_n < 5 + MP_CHAL_LEN) { ssize_t r = recv(t, rb + got_n, sizeof rb - (size_t)got_n, MSG_DONTWAIT); if (r > 0) got_n += r; else if (r == 0) break; else sleep_ms(5); }
            if (got_n >= 5 + MP_CHAL_LEN) { memcpy(pk[have++], rb + 5 + 6 + CAUTH_NONCE, 32); }
            close(t);
        }
        static const uint8_t z32[32];
        CHECK(have == 2 && !memcmp(pk[0], pk[1], 32) && memcmp(pk[0], z32, 32), "two HELLOs get the host's same X25519 key: no X25519 per HELLO before a proof");
        // a protocol 4 HELLO with a wrong proof, seven times from one address: the sixth failure in a minute closes the next before its handshake
        uint64_t f0 = st(H).auth_fail;
        for (int k = 0; k < 7; k++) {
            int t = socket(AF_INET, SOCK_STREAM, 0);
            if (connect(t, (struct sockaddr *)&to, sizeof to)) { close(t); continue; }
            uint8_t h[5 + MP_HELLO4_LEN] = {0}; put32(h, 1 + MP_HELLO4_LEN); h[4] = M_HELLO; put32(h + 5, MP_MAGIC); put16(h + 9, MP_PROTO_INET);
            w = send(t, h, sizeof h, MSG_NOSIGNAL);
            uint8_t rb[256]; int64_t end = now_ms() + 500; ssize_t got_n = 0;
            while (now_ms() < end && got_n < 5 + MP_CHAL_LEN) { ssize_t r = recv(t, rb + got_n, sizeof rb - (size_t)got_n, MSG_DONTWAIT); if (r > 0) got_n += r; else if (r == 0) break; else sleep_ms(5); }
            if (got_n >= 5 + MP_CHAL_LEN) {
                uint8_t pf[5 + 32]; put32(pf, 33); pf[4] = M_AUTH_PROOF; memset(pf + 5, 0x33, 32);
                w = send(t, pf, sizeof pf, MSG_NOSIGNAL);
                sleep_ms(50);
            }
            close(t);
        }
        sleep_ms(200);
        CHECK(st(H).auth_fail >= f0 + 7, "wrong proofs counted, the seventh refused by the limit");
    }

    // ---------- getting back in quickly: a 2 s drop on a 300 ms link (the relay adds 150 ms each way) is over in under 3 s, before a game's own
    // timeout (Mario Kart 8 Deluxe gives up on a peer at about 4 s). The guest notices a second without the host's datagrams, dials again during
    // the drop, and resumes in fewer round trips (its RESUME rides behind its proof) ----------
    {
        coop_node *H3 = mk("auto:47780", "56565656565656560000000000000056", 1, "Q7KM2XD94TBAWP3R", 1, COOP_ACCESS_CODE);
        coop_online_set(H3, COOP_ACCESS_CODE, 0);
        host_room(H3);
        WAIT_FOR(strstr(R_(H3), "relay=up"), 5000);
        static char info3[1600], spec3[2048];
        assert(online_netinfo(H3, info3, sizeof info3) == 1536);
        uint8_t ka[32], rid3[16]; croom_keys("Q7KM2XD94TBAWP3R", ka, rid3);
        pthread_mutex_lock(&R.mu); memcpy(R.slow_room, rid3, 16); R.delay_ms = 150; pthread_mutex_unlock(&R.mu);
        coop_node *G3 = mk("auto:47783", "78787878787878780000000000000078", 1, NULL, 1, COOP_ACCESS_CODE);
        coop_online_set(G3, COOP_ACCESS_CODE, COOP_ONLINE_HIDE);   // stays on the relay
        snprintf(spec3, sizeof spec3, "Q7KM2XD94TBAWP3R\t127.0.0.1:%d\t%s\n", RELAY_PORT, info3);
        CHECK(online_rooms(G3, spec3) == 1 && join(G3, "Ivy") == 0, "a guest joins through a slow relay (300 ms round trips)");
        int fh3 = sock_of(H3), fg3 = sock_of(G3); uint8_t tick[64]; memset(tick, 7, sizeof tick);
        int self3 = node_of(G3); uint64_t r0 = st(G3).resumes;
        for (int i = 0; i < 100; i++) { send_to(H3, fh3, G3, tick, sizeof tick); sleep_ms(20); }   // a session: the host's datagrams many times a second
        CHECK(got(G3, fg3, tick, sizeof tick, 1000), "datagrams through the slow relay");
        int64_t t0 = now_ms(), back = -1;
        pthread_mutex_lock(&R.mu); R.stall_until = t0 + 2000; pthread_mutex_unlock(&R.mu);
        while (now_ms() - t0 < 6000) {
            send_to(H3, fh3, G3, tick, sizeof tick);
            if (st(G3).resumes > r0) { back = now_ms() - t0; break; }
            sleep_ms(20);
        }
        if (verbose) fprintf(stderr, "  back in after %lld ms\n", (long long)back);
        CHECK(back >= 0 && back < 3000, "a 2 s drop on a 300 ms relay: back in within 3 s");
        CHECK(coop_ldn_state(G3) == COOP_LS_STATION_CONNECTED && node_of(G3) == self3, "the same node; the game saw nothing");
        CHECK(xfer(H3, fh3, G3, fg3, tick, sizeof tick), "datagrams again");
        pthread_mutex_lock(&R.mu); R.delay_ms = 0; R.stall_until = 0; pthread_mutex_unlock(&R.mu);
        coop_ldn_finalize(G3); coop_destroy(G3); coop_ldn_finalize(H3); coop_destroy(H3);
    }

    // ---------- the player stops the game (the app kills the process next, which tells nobody): a guest leaves at once, the host ends the room ----------
    {
        coop_ldn_close_station(ninth); coop_ldn_open_station(ninth);
        CHECK(join(ninth, "Nine") == 0, "an online guest joins through the relay (the lost relay guests' places are free)");
        CHECK(coop_ldn_state(more[0]) == COOP_LS_STATION_CONNECTED && coop_ldn_state(more[2]) == COOP_LS_STATION_CONNECTED, "two LAN guests in the room");
        char nl[16]; snprintf(nl, sizeof nl, "node=%d\t", node_of(more[2]));
        int64_t t0 = now_ms();
        CHECK(local_end(more[2]) == 1, "a guest's player stops its game: it says it leaves");
        WAIT_FOR((R_(H), !has_prefix(nl)), 3000);
        CHECK(!has_prefix(nl) && !parked(H) && now_ms() - t0 < 3000, "the host sees it leave at once, no place kept for a resume");
        t0 = now_ms();
        CHECK(local_end(H) == 1, "the host's player stops the game: the room ends");
        WAIT_FOR(coop_ldn_state(more[0]) != COOP_LS_STATION_CONNECTED && coop_ldn_state(ninth) != COOP_LS_STATION_CONNECTED, 3000);
        CHECK(coop_ldn_disconnect_reason(more[0]) == COOP_DR_DESTROYED_BY_USER && now_ms() - t0 < 3000, "a LAN guest hears the game stopped (destroyed), not a lost link");
        CHECK(coop_ldn_disconnect_reason(ninth) == COOP_DR_DESTROYED_BY_USER, "so does the guest on the relay");
        R_(ninth); CHECK(has("phase=left") && has("reason=3"), "its room: left, the game stopped");
        CHECK(local_end(H) == 0 && local_end(more[2]) == 0 && local_end(NULL) == 0, "nothing more to tell");
    }

    // ---------- the logs: never a room code ----------
    pthread_mutex_lock(&log_mu);
    CHECK(logs && !strstr(logs, ROOM_NORM) && !strstr(logs, ROOM_CODE), "no log line holds the room code");
    pthread_mutex_unlock(&log_mu);

    for (int i = 0; i < nm; i++) { coop_ldn_finalize(more[i]); coop_destroy(more[i]); }
    coop_node *all[] = {ninth, SX, SR, S2, S4, H};
    for (size_t i = 0; i < sizeof all / sizeof all[0]; i++) { coop_ldn_finalize(all[i]); coop_destroy(all[i]); }
    relay_stop();
    printf("Peanuts Online module: %d checks, %d failed\n", checks, failures);
    return failures != 0;
}
