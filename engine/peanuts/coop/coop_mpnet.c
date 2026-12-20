// Peanuts Co-op, transport (mpnet): the real transport, a star around the host (the LDN access point).
// - Control: one TCP link per station and host, framed messages (u32 length, u8 type, body): HELLO / WELCOME (the coop protocol; the host's build and
//   mods fingerprint), SCAN_REQ / SCAN_RESP (the host's NetworkInfo and identity), JOIN / ACCEPT / REFUSE (the host checks the network, passphrase,
//   version, build, mods, room and block list, as nn::ldn's Connect results say), SYNC (NetworkInfo after every join, leave, advertise or policy change),
//   LEAVE, KICK (Reject, network destroyed), PING / PONG (every second, timed: the link's RTT; a link silent for 10 s is lost).
// - Game datagrams: UDP between each station and the host, unreliable and unordered as the game expects (it has its own resends; TCP would
//   add head-of-line stalls). A station proves its UDP endpoint with the token from ACCEPT (UHELLO / UACK, from the address of its control link)
//   and uses the control link until then, for a datagram that would need IP fragments (UDP_SAFE_MAX), or always with cfg.tcp_only. The host relays
//   station-to-station datagrams and rewrites source addresses. Each link counts the gaps in the sequence numbers it receives (loss).
// - Two protocols, chosen per link. 2, the LAN's: links and packets only from loopback and LAN addresses. 4 (internet play, cfg.auth): any address
//   the host's access mode lets in, but a link counts only once the station has proven the room code (AUTH_CHAL / AUTH_PROOF) and the host has
//   proven it back (AUTH_OK); then every frame and datagram is sealed with ChaCha20-Poly1305 (coop_auth.c), so changed, dropped, repeated or foreign
//   messages close the link or are dropped, and nobody on the way reads them. Failed proofs are limited per minute, per address and for all links.
//   A station speaks 4 to a room whose code it has (a LAN beacon's, an online room's, DM_COOP_ROOM for join), else 2.
// - Protection: the host listens only while the game hosts; every frame and packet is length-checked before it is read and a malformed one closes its
//   link; accepts, links per address that have not joined, frames, scans, joins, resumes, probes and datagrams are rate-limited; a station checks every
//   NetworkInfo, ACCEPT, RESUMED and REFUSE it is given before the game sees it.
// - Resume: a host that gives a resume token in ACCEPT keeps a station's node for 10 s after its link went down (PARKED); the station, whose link was
//   silent 2 s, dials again (a new address is fine, an online room's through the relay) and sends M_RESUME; it gets the same node back on new keys,
//   and the game sees nothing. Later than that, it is lost as before (SIGNAL_LOST).
// A station keeps one link per host it knows (the configured one, the ones DNS-SD or the app found, the online rooms it was given), scans over all
// of them and joins over one. One I/O thread per node owns accepting, dialing, reading, DNS-SD and closing; game threads only append to a link's
// send buffer under the node lock.
// The relay (online rooms): while the game hosts and its access lets the internet in, the host keeps a control link open at the relay and dials one
// more link per visitor the relay announces, besides listening on the LAN (one room, two ways in); a station dials the relay and asks for the room;
// the relay pairs the two and copies bytes it cannot read.
// relay UDP extension (coop_int.h RLY_X_*, the x_* functions): with a relay that supports it, game datagrams go over UDP via the relay instead of the
// control link; the direct path (d_*): when both ends allow it, the relay tells each the other's public UDP endpoint and datagrams go end to end.
#include "coop_int.h"
#include <stdio.h>

#define IO_TICK_MS 10
#define PING_MS 1000
#define LINK_TIMEOUT_MS 10000
#define LOST_MS 2000             // a station's link to the host silent this long, with a resume token: dialled again at once
#define LOST_PLAY_MS 1000        // the same while the game exchanges datagrams (a datagram within SESSION_MS): no datagram and no frame for 1 s
#define SESSION_MS 3000
#define PLAY_PING_MS 250         // a station's pings in a session: its PONGs keep a quiet game's link heard
#define RESUME_MS 10000          // a node waits this long for its station to come back (from the station's last word); the station tries as long
#define HELLO_TIMEOUT_MS 3000
#define CONNECT_TIMEOUT_MS 3000
#define DIAL_RETRY_MS 500
#define DIAL_BACKOFF_MS 5000     // a host that keeps refusing is dialled at most this often
#define RESUME_RETRY_MS 200      // a resume's next dial after a failed one
#define RESUME_DIAL_MS 3000      // and how long one try may take from the dial to the host's WELCOME
#define UHELLO_MS 100
#define UHELLO_FOR_MS 3000
#define TX_MAX (4u << 20)
// A link with this many bytes still to send takes no more game datagrams: they are dropped, as UDP would drop them on a stalled network, and the
// game resends what it needs. Control frames still queue up to TX_MAX. 64 KiB is about 45 of Mario Kart 8 Deluxe's 1,460-byte datagrams: 0.1 s
// of a full room's traffic to one station; more would only arrive late
#define DGRAM_TX_MAX (64u << 10)
#define RX_MAX (MP_FRAME_MAX + 5 + 0x2000)   // a link's unread bytes: a whole frame and one read
#define FLUSH_ON_STOP_MS 200
#define CLOSE_FLUSH_MS 300       // a link closed after its goodbye gets this long to send it
#define ACCEPT_WAIT_MS 300       // longest a station's ACCEPT waits for the host's game to read the NetworkInfo (it polls every frame)
// What the other end may send. The game sends about 50 datagrams a second per player, so the limits leave 20x room
#define RATE_ACCEPTS 20          // new links per second
#define PENDING_PER_IP 4         // links from one address that have not joined (waiting for their HELLO, or scanning)
#define RATE_FRAMES 2000         // frames per second per link (burst twice that); beyond, datagrams are dropped and other frames ignored
#define RATE_DGRAMS 1000         // game datagrams per second per link, TCP and UDP together (burst twice that)
#define RATE_BYTES (4 << 20)     // their bytes per second (burst twice that)
#define RATE_SCANS 20            // SCAN_REQ per second per link (burst as much); the game scans about once a second
#define RATE_JOINS 5             // JOIN and RESUME per second per link (burst as much); a faster one is refused (ConnectRejected) unread
#define RATE_PROBES 50           // direct-path probes answered per second per link (burst as much)
#define UDP_READS 512            // packets read per wakeup
#define LOG_GAP_MS 5000          // repeated refusals and drops: one line per this
// Internet play
#define AUTH_HELLO_MS 6000       // HELLO to READY with the room-code handshake (a relay adds a pairing and longer round trips)
#define AUTH_FAILS_IP_MIN 6      // and from one address
#define AUTH_RETRY_MS 30000      // a station whose code a host refused, or a host that did not prove it, is not dialled again for this long
#define RELAY_WAIT_MS 12000      // a station's link to the relay waits this long for the relay to pair it (the relay gives up after 10 s)
#define RELAY_PING_MS 5000       // the host's control link to the relay: a ping this often; silent for RELAY_TIMEOUT_MS, it is dialled again
#define RELAY_TIMEOUT_MS 20000
#define RELAY_RETRY_MS 2000      // a refused or lost control link: dialled again after this (and up to 15 s while it keeps failing)
#define DIRECT_IDLE_MS 2000      // the direct path without traffic this long: datagrams go through the relay again (probes go on)
#define X_IDLE_MS 2000           // relay UDP: nothing from the relay over UDP this long, datagrams go on the link (binds go on, faster)
#define X_QUIET_MS 1000          // relay UDP quiet this long: a bind every X_PROBE_MS, whose BOUND shows when the path is back
#define X_PROBE_MS 500
#define PROBE_MS 200             // probes while the direct path is tried: this often for PROBE_FAST_MS, then every PROBE_SLOW_MS
#define PROBE_FAST_MS 10000
#define PROBE_GIVEUP_MS 60000    // a direct endpoint that never answered gets no probes after this
#define XPEER_GAP_MS 1000        // a new direct endpoint from X_PEER at most this often
#define RELAY_UNJOINED 4         // the host's relay links that have not joined yet, at most: a visitor past them is not dialled
#define RELAY_JOIN_MS 30000      // a relay link up this long without a join (or a resume) is closed
#define PROBE_SLOW_MS 1000
#define PROBE_KEEP_MS 500        // and while it is up (keeps both NAT mappings and DIRECT_IDLE_MS fed)
// The biggest UDP payload (our header, the datagram, its tag) a game datagram takes: with 8 bytes of UDP and 20 of IPv4 the packet stays within
// 1,280 bytes, so it is never IP-fragmented. Mario Kart 8 Deluxe sends up to 1,460 bytes (one frame on a console's own network); with our 28 it
// would need two fragments, and a lost or dropped fragment loses the datagram. A larger one rides the link's TCP stream as M_DGRAM, which every build reads
#define UDP_SAFE_MAX 1200

static void conn_init(coop_node *n, conn *c, csock s, int state) {
    (void)n;
    cauth_wipe(c);
    if (c->rx) cwipe(c->rx, c->rxcap);   // what was read and decrypted there
    if (c->tx) cwipe(c->tx, c->txcap);
    free(c->rx); free(c->tx);
    memset(c, 0, sizeof *c); c->s = s; c->state = state; c->node = -1; c->srtt8 = -1;
    c->last_rx = c->last_tx = c->opened = c->ping_at = cplat_now_ms();
}
static int grow(uint8_t **b, size_t *cap, size_t need) {
    if (need <= *cap) return 0;
    size_t nc = *cap ? *cap : 4096; while (nc < need) nc *= 2;
    uint8_t *p = realloc(*b, nc); if (!p) return -1;
    *b = p; *cap = nc; return 0;
}
static void conn_flush(conn *c) {
    while (c->txn && c->closing < 2) {
        int64_t k = cplat_send(c->s, c->tx, c->txn);
        if (k == -1) break;
        if (k < 0) { c->closing = 2; break; }
        memmove(c->tx, c->tx + k, c->txn - (size_t)k); c->txn -= (size_t)k;
        c->last_tx = cplat_now_ms();
    }
}
void cmp_send_frame(coop_node *n, conn *c, int type, const void *p, size_t len) {
    (void)n;
    size_t tl = c->keyed || c->tx_keyed ? CAUTH_TAG : 0;   // protocol 4: the tag after the sealed body
    if (c->state < CONN_HELLO || c->state == CONN_PARKED || c->closing || len + 1 + tl > MP_FRAME_MAX) return;
    if (tl && c->seq_tx == UINT64_MAX) { c->closing = 2; return; }   // a nonce is never used twice: the link ends first
    if (c->txn + len + 5 + tl > TX_MAX || grow(&c->tx, &c->txcap, c->txn + len + 5 + tl)) { c->closing = 2; return; }   // a peer that stopped reading is lost
    uint8_t *h = c->tx + c->txn;
    put32(h, (uint32_t)(len + 1 + tl)); h[4] = (uint8_t)type;
    if (len) memcpy(h + 5, p, len);
    if (tl) { uint8_t nc[12]; cauth_nonce(nc, c->ltx, c->seq_tx++); caead_seal(&c->ktx, nc, h, 5, h + 5, h + 5, len, h + 5 + len); }
    c->txn += len + 5 + tl;
    conn_flush(c);
}
static void conn_raw(conn *c, const void *p, size_t len) {   // the relay's own messages: unframed, before the pairing (and on its control link)
    if (c->closing || c->txn + len > TX_MAX || grow(&c->tx, &c->txcap, c->txn + len)) { c->closing = 2; return; }
    memcpy(c->tx + c->txn, p, len); c->txn += len;
    conn_flush(c);
}
static void relay_hello(conn *c, int kind, const uint8_t room[16], uint32_t id, uint32_t cookie) {
    uint8_t h[RLY_HELLO_LEN] = {0};
    put32(h, RLY_MAGIC); h[4] = (uint8_t)kind; h[5] = 1; memcpy(h + 8, room, 16); put32(h + 24, id); put32(h + 28, cookie);
    if (c->x_rflag) h[6] = RLY_X_UDP;   // relay UDP extension (asked for)
    conn_raw(c, h, sizeof h);
}
static const char *relay_err(int code) {
    switch (code) {
    case RLY_E_NOROOM: return "no room with this code is open there (is the host hosting yet?)";
    case RLY_E_TAKEN: return "a host already holds this room";
    case RLY_E_FULL: return "the room is full";
    case RLY_E_LIMIT: return "the relay is at one of its limits";
    case RLY_E_TIMEOUT: return "the host did not answer through the relay in time";
    case RLY_E_EXPIRED: return "the room reached the relay's age or byte limit";
    default: return "it refused the request";
    }
}
static void ipstr(char *o, uint32_t ip) { snprintf(o, 16, "%u.%u.%u.%u", ip >> 24, ip >> 16 & 0xFF, ip >> 8 & 0xFF, ip & 0xFF); }
static const char *peer_tag(peer *p, char *o, size_t n) {   // "<address>:47600 (<instance>)" for logs (never a room code)
    char a[16]; ipstr(a, p->ip);
    if (p->name[0]) snprintf(o, n, "%s:%u (%s)", a, p->port, p->name); else snprintf(o, n, "%s:%u", a, p->port);
    return o;
}
static int lan_addr(uint32_t ip) { int k = coop_addr4_class(ip); return k == COOP_ADDR_LOOPBACK || k == COOP_ADDR_PRIVATE || k == COOP_ADDR_LINKLOCAL; }
static int is_host_conn(const coop_node *n, const conn *c) { return c >= n->hc && c < n->hc + HOST_CONNS; }
static void zap(coop_node *n, csock s) {   // a socket the I/O thread may be polling right now: it closes it after the poll
    if (s == CSOCK_BAD) return;
    if (!n->io_on || n->nzap >= (int)(sizeof n->zap / sizeof n->zap[0])) { cplat_close(s); return; }
    n->zap[n->nzap++] = s;
}
static void bad_input(coop_node *n, conn *c, const char *who, const char *why) {   // a malformed frame: the link is closed
    n->bad_input++;
    if (n->bad_input <= 8 || n->bad_input % 100 == 0) {
        char a[16]; ipstr(a, c->peer_ip);
        coop_logf(n, "mp: %s %s:%u sent %s: link closed (%llu malformed inputs so far)", who, a, c->peer_port, why, (unsigned long long)n->bad_input);
    }
    c->closing = 2;
}
static void rate_drop(coop_node *n, conn *c, const char *what) {
    int64_t now = cplat_now_ms();
    n->rate_drops++; c->drops++;
    if (now - c->drop_log >= LOG_GAP_MS) {
        char a[16]; ipstr(a, c->peer_ip);
        coop_logf(n, "mp: %s:%u over its rate: %s dropped (%llu from this link so far)", a, c->peer_port, what, (unsigned long long)c->drops);
        c->drop_log = now;
    }
}
static int dgram_room(coop_node *n, conn *c) {   // a game datagram may queue on this link (cmp_route): no, while the other end does not take what it has
    if (c->txn < DGRAM_TX_MAX) return 1;
    int64_t now = cplat_now_ms();
    n->rate_drops++; c->drops++;
    if (now - c->drop_log >= LOG_GAP_MS) {
        char a[16]; ipstr(a, c->peer_ip);
        coop_logf(n, "mp: %s:%u is not taking what was sent (%zu bytes waiting): game datagrams dropped (%llu from this link so far)", a, c->peer_port, c->txn,
                  (unsigned long long)c->drops);
        c->drop_log = now;
    }
    return 0;
}
static int dgram_ok(coop_node *n, conn *c, size_t len) {
    int64_t now = cplat_now_ms();
    if (bucket_take(&c->dgrams, now, RATE_DGRAMS, 2 * RATE_DGRAMS, 1) && bucket_take(&c->bytes, now, RATE_BYTES, 2 * RATE_BYTES, (int64_t)len)) return 1;
    rate_drop(n, c, "game datagrams");
    return 0;
}
int cmp_src_ok(coop_node *n, uint32_t ip) {
    int cls = coop_addr4_class(ip);
    if (coop_addr_allowed(n->cfg.scope, cls)) return 1;
    int64_t now = cplat_now_ms();
    n->refused_src++;
    if (n->refused_src <= 4 || now - n->log_src_at >= LOG_GAP_MS) {
        char a[16]; ipstr(a, ip);
        const char *vpn = n->cfg.scope == COOP_SCOPE_LAN ? coop_addr4_vpn(ip) : "";
        coop_logf(n, "mp: refused %s%s: not a %s address (%llu refused so far)%s", a, vpn, n->cfg.scope == COOP_SCOPE_LOOPBACK ? "loopback" :
                  n->cfg.scope == COOP_SCOPE_INTERNET ? "valid unicast" : "loopback, private or link-local", (unsigned long long)n->refused_src,
                  *vpn ? "; through a VPN, every player turns on internet play" : "");
        n->log_src_at = now;
    }
    return 0;
}
// Failed room-code proofs (internet play): a budget per minute for all links and per address, as thousandths of a failure in a bucket
static int fail_left(bucket *b, int64_t now, int64_t per_min) {
    if (!b->last) { b->last = now; b->milli = per_min * 1000; }
    int64_t add = (now - b->last) * per_min / 60;
    if (add > 0) { b->milli += add; b->last = now; if (b->milli > per_min * 1000) b->milli = per_min * 1000; }
    return b->milli >= 1000;
}
static bucket *fail_ip(coop_node *n, uint32_t ip) {
    int k = 0;
    for (int i = 0; i < 16; i++) { if (n->fail_ip[i].ip == ip) return &n->fail_ip[i].b; if (n->fail_ip[i].b.last < n->fail_ip[k].b.last) k = i; }
    n->fail_ip[k].ip = ip; memset(&n->fail_ip[k].b, 0, sizeof n->fail_ip[k].b);   // the address unseen the longest makes room
    return &n->fail_ip[k].b;
}
// The host's X25519 key pair for a link's handshake: one pair for the process (a game start), made when first needed. A HELLO then costs a copy,
// not an X25519 of a few milliseconds, before its proof, so a stranger's HELLOs cannot take the host's time (relay-paired links skip the per-address
// limits). It stays for the whole start because the lobby lists its public key with a room everyone can join (the app reads it from the room's
// lines, host_key=), and a station that took the room from the lobby accepts only that key: a node made again by the game (Finalize, Initialize)
// keeps it. The exchange itself runs only after a proven code (cauth_link_keys), and each link's shared secret still differs: its station's key is
// new for every link. 0, or -1 without a good random source
static cmutex host_key_mu = CMUTEX_INIT;
static uint8_t host_sk[CAUTH_DH], host_pub[CAUTH_DH]; static int host_key_set;
static int host_key(uint8_t sk[CAUTH_DH], uint8_t pub[CAUTH_DH]) {
    cplat_lock(&host_key_mu);
    if (!host_key_set) {
        cplat_random(host_sk, CAUTH_DH);
        if (!cplat_random_weak()) { cx25519_base(host_pub, host_sk); host_key_set = 1; } else cwipe(host_sk, sizeof host_sk);
    }
    int ok = host_key_set;
    if (ok && sk) memcpy(sk, host_sk, CAUTH_DH);
    if (ok && pub) memcpy(pub, host_pub, CAUTH_DH);
    cplat_unlock(&host_key_mu);
    return ok ? 0 : -1;
}
static int host_dh(coop_node *n, conn *c) { (void)n; return host_key(c->dh_sk, c->dh_mine); }
int cmp_host_key(coop_node *n, uint8_t pub[CAUTH_DH]) { return n->cfg.auth && !host_key(NULL, pub); }
static int auth_allowed(coop_node *n, conn *c) {   // may this link try the room code now?
    int64_t now = cplat_now_ms();
    // per address only: one budget for every link would let anyone who reaches the host refuse every handshake, resumes too; 80 random bits need none
    int ok = c->relay || fail_left(fail_ip(n, c->peer_ip), now, AUTH_FAILS_IP_MIN);
    if (!ok) {
        n->auth_fail++;
        if (now - n->log_auth_at >= LOG_GAP_MS) {
            char a[16]; ipstr(a, c->peer_ip);
            coop_logf(n, "mp: a link from %s closed before its handshake: too many wrong room codes from it in the last minute (%llu failures so far)", a,
                      (unsigned long long)n->auth_fail);
            n->log_auth_at = now;
        }
    }
    return ok;
}
static void auth_failed(coop_node *n, conn *c) {
    int64_t now = cplat_now_ms();
    if (!c->relay) { bucket *b = fail_ip(n, c->peer_ip); fail_left(b, now, AUTH_FAILS_IP_MIN); b->milli -= 1000; }
    n->auth_fail++;
    if (n->auth_fail <= 4 || now - n->log_auth_at >= LOG_GAP_MS) {
        char a[16]; ipstr(a, c->peer_ip);
        coop_logf(n, "mp: a link from %s:%u%s did not prove the room code (a wrong code, or not a player): closed (%llu failures so far)", a, c->peer_port,
                  c->relay ? " (through the relay)" : "", (unsigned long long)n->auth_fail);
        n->log_auth_at = now;
    }
}
// The identity in WELCOME, SCAN_RESP and JOIN: main's build ID as 16 hex digits (zeros: unknown), the mods fingerprint
static void ident_put(coop_node *n, uint8_t *p) { memset(p, 0, 16); memcpy(p, n->build, strlen(n->build)); put64(p + 16, n->mods); }
static int ident_get(const uint8_t *p, char build[17], uint64_t *mods) {
    int zero = 1;
    for (int i = 0; i < 16; i++) zero &= p[i] == 0;
    if (zero) build[0] = 0;
    else {
        for (int i = 0; i < 16; i++) if (!((p[i] >= '0' && p[i] <= '9') || (p[i] >= 'a' && p[i] <= 'f'))) return 0;
        memcpy(build, p, 16); build[16] = 0;
    }
    *mods = get64(p + 16);
    return 1;
}
// May a link from there scan for and join this room now? Protocol 2 links are the LAN's (checked at HELLO); protocol 4 from the LAN too; from the
// internet (the relay, or a public address) only while the access mode lets the internet in. A resume is no new join: players in the room stay
static int link_open(coop_node *n, const conn *c) {
    return c->proto == MP_PROTO || (!c->relay && lan_addr(c->peer_ip)) || n->access >= COOP_ACCESS_CODE;
}

// ---------- datagrams on the wire ----------
// A datagram's plain header and payload go to n->scratch + DG_OFF (dg_build); a protocol 2 packet puts its 16-byte header in front of it there, a
// protocol 4 packet is sealed from there into n->pkt + RLY_X_HDR (room for the relay's header in front): no copy or allocation beyond that
static size_t dg_build(coop_node *n, uint32_t sip, uint16_t sport, uint32_t dip, uint16_t dport, const uint8_t *p, size_t len) {
    uint8_t *b = n->scratch + DG_OFF;
    put32(b, sip); put32(b + 4, dip); put16(b + 8, sport); put16(b + 10, dport);
    if (len) memcpy(b + MP_DG_HDR, p, len);
    return MP_DG_HDR + len;
}
static uint64_t link_token(coop_node *n, conn *c) { return is_host_conn(n, c) ? c->token : n->token; }   // a datagram names the station's token both ways
// Protocol 4: the datagram of blen bytes at scratch + DG_OFF sealed into n->pkt + RLY_X_HDR; its length, 0 when it cannot be sent (no keys yet, or
// the sequence numbers are used up: a nonce is never used twice)
static size_t seal_udp(coop_node *n, conn *c, int type, uint64_t token, size_t blen) {
    if (!c->keyed || c->useq_tx == UINT64_MAX) return 0;
    uint8_t *b = n->pkt + RLY_X_HDR, nc[12];
    put32(b, MP_UMAGIC4); b[4] = (uint8_t)type; b[5] = b[6] = b[7] = 0; put64(b + 8, token); put64(b + 16, ++c->useq_tx);
    cauth_nonce(nc, c->lutx, c->useq_tx);
    caead_seal(&c->kutx, nc, b, MP_UDP_HDR4, n->scratch + DG_OFF, b + MP_UDP_HDR4, blen, b + MP_UDP_HDR4 + blen);
    return MP_UDP_HDR4 + blen + CAUTH_TAG;
}
static void send_udp(coop_node *n, csock s, conn *c, int type, uint64_t token, uint32_t ip, uint16_t port, size_t blen) {
    if (c->proto == MP_PROTO_INET) { size_t k = seal_udp(n, c, type, token, blen); if (k) cplat_sendto(s, n->pkt + RLY_X_HDR, k, ip, port); return; }
    uint8_t *b = n->scratch + DG_OFF - MP_UDP_HDR;
    uint32_t sq = (uint32_t)(++c->useq_tx & 0xFFFFFF);   // protocol 2: a u24 sequence number in the reserved bytes (older builds send 0 and read none)
    put32(b, MP_UMAGIC); b[4] = (uint8_t)type; b[5] = (uint8_t)sq; b[6] = (uint8_t)(sq >> 8); b[7] = (uint8_t)(sq >> 16); put64(b + 8, token);
    cplat_sendto(s, b, MP_UDP_HDR + blen, ip, port);
}
peer *cmp_up(coop_node *n) { return n->upi >= 0 && n->upi < PEERS && n->pr[n->upi].used ? &n->pr[n->upi] : NULL; }

// relay UDP extension. Asked for on every protocol 4 relay link (not with tcp_only). A link that got a token from the relay offers it to the other
// end (M_X_RUDP, sealed) and binds its endpoint at the relay; once the other end offered it too and the relay says both ends bound, its datagrams go
// as PCU4 behind the relay's header
static int x_enabled(coop_node *n) { return n->cfg.auth && !n->cfg.tcp_only; }
static void x_send(coop_node *n, conn *c, uint64_t token, size_t blen) {
    size_t k = seal_udp(n, c, U_DGRAM, token, blen);
    if (!k) return;
    uint8_t *x = n->pkt;
    memset(x, 0, RLY_X_HDR); put32(x, RLY_X_UMAGIC); x[4] = RLY_XU_DATA; put64(x + 8, c->x_rtok);
    cplat_sendto(n->x_rsock, x, RLY_X_HDR + k, c->peer_ip, c->peer_port);
}
// Relay UDP carries this link's datagrams: it is on, this end heard the relay over UDP within X_IDLE_MS, and the other end says it does too
static int x_fresh(const conn *c, int64_t now) { return c->x_on && now - c->x_rx < X_IDLE_MS; }
static int x_ready(const conn *c, int64_t now) { return x_fresh(c, now) && c->x_peer_ok; }
static void x_peer_says(coop_node *n, conn *c, const uint8_t *b, size_t len);
// The direct path: datagrams straight to the other end's public endpoint while it answers (DIRECT_IDLE_MS)
static int d_ready(const conn *c, int64_t now) { return c->d_on && now - c->d_last_rx < DIRECT_IDLE_MS; }
static void d_send(coop_node *n, conn *c, int type, uint64_t token, size_t blen) {
    size_t k = seal_udp(n, c, type, token, blen);
    if (k) cplat_sendto(n->x_rsock, n->pkt + RLY_X_HDR, k, c->d_ip, c->d_port);
}
static int udp_fits(const coop_node *n, const conn *c, size_t bl, int path) {   // a built datagram of bl bytes, sent straight (0) or through the relay (1)
    (void)n;
    size_t hdr = c->proto == MP_PROTO_INET ? MP_UDP_HDR4 + CAUTH_TAG + (path ? RLY_X_HDR : 0) : MP_UDP_HDR;
    return hdr + bl <= UDP_SAFE_MAX;
}
// One built datagram (scratch + DG_OFF, bl bytes) to the other end of c: the host's or station's UDP, the direct path, the relay, else the link
static void dg_out(coop_node *n, conn *c, csock us, uint32_t uip, uint16_t uport, uint64_t token, size_t bl) {
    int64_t now = cplat_now_ms();
    if (!n->cfg.tcp_only && uport && us != CSOCK_BAD && udp_fits(n, c, bl, 0)) { send_udp(n, us, c, U_DGRAM, token, uip, uport, bl); n->st_udp_tx++; }
    else if (d_ready(c, now) && udp_fits(n, c, bl, 0)) { d_send(n, c, U_DGRAM, token, bl); n->st_udp_tx++; }
    else if (x_ready(c, now) && udp_fits(n, c, bl, 1)) { x_send(n, c, token, bl); n->st_udp_tx++; }   // relay UDP extension
    else if (dgram_room(n, c)) { cmp_send_frame(n, c, M_DGRAM, n->scratch + DG_OFF, bl); n->st_tcp_tx++; }
}

// ---------- routing ----------
void cmp_route(coop_node *n, int from_node, uint32_t src_ip, uint16_t src_port, uint32_t dst_ip, uint16_t dst_port, const uint8_t *p, size_t len) {
    int bc = vip_is_bcast(n, dst_ip);
    uint32_t own = vip_of(n, n->self);
    if (n->ls == COOP_LS_AP_CREATED) {   // the hub: its own sockets, then every station the datagram is for, never back to the sender
        if (from_node != n->self ? bc || dst_ip == own : dst_ip == own) cvnet_deliver(n, src_ip, src_port, dst_ip, dst_port, p, len);
        size_t bl = 0;
        for (int i = 0; i < HOST_CONNS; i++) {
            conn *c = &n->hc[i];   // a parked station gets nothing until it is back
            if (c->state != CONN_READY || c->node <= 0 || c->accept_pending || c->closing || c->node == from_node || !(bc || dst_ip == vip_of(n, c->node))) continue;
            if (!bl) bl = dg_build(n, src_ip, src_port, dst_ip, dst_port, p, len);
            dg_out(n, c, n->husock, c->udp_ip, c->udp_port, c->token, bl);
        }
    } else if (n->ls == COOP_LS_STATION_CONNECTED) {   // a station: everything not for itself goes to the hub
        if (dst_ip == own) { cvnet_deliver(n, src_ip, src_port, dst_ip, dst_port, p, len); return; }
        peer *up = cmp_up(n);
        if (!up || up->c.state != CONN_READY || n->lost_since) return;   // lost: the game's datagrams go nowhere until the link is back (it resends)
        size_t bl = dg_build(n, src_ip, src_port, dst_ip, dst_port, p, len);
        dg_out(n, &up->c, n->susock, up->ip, n->udp_ok ? up->udp_port : 0, n->token, bl);
    }
}
static void host_dgram(coop_node *n, conn *c, const uint8_t *b, size_t len, int udp) {   // a station's datagram: its source address is the station's own
    if (c->node <= 0 || c->accept_pending || len < MP_DG_HDR || len - MP_DG_HDR > COOP_DGRAM_MAX || n->ls != COOP_LS_AP_CREATED) return;
    if (!dgram_ok(n, c, len)) return;
    if (udp) n->st_udp_rx++; else n->st_tcp_rx++;
    cmp_route(n, c->node, vip_of(n, c->node), get16(b + 8), get32(b + 4), get16(b + 10), b + MP_DG_HDR, len - MP_DG_HDR);
}
static void station_dgram(coop_node *n, peer *p, const uint8_t *b, size_t len, int udp) {
    if (n->ls != COOP_LS_STATION_CONNECTED || cmp_up(n) != p || len < MP_DG_HDR || len - MP_DG_HDR > COOP_DGRAM_MAX) return;
    if (!dgram_ok(n, &p->c, len)) return;
    if (udp) n->st_udp_rx++; else n->st_tcp_rx++;
    uint32_t src = get32(b), dst = get32(b + 4);
    if ((src & 0xFFFFFF00u) != n->subnet) return;   // the hub names senders inside the network only
    n->dg_rx_at = cplat_now_ms();
    if (vip_is_bcast(n, dst) || dst == vip_of(n, n->self)) cvnet_deliver(n, src, get16(b + 8), dst, get16(b + 10), b + MP_DG_HDR, len - MP_DG_HDR);
}
// A sealed PCU4 datagram (k bytes at b) for link c: 1 when its tag holds and it is not a repeat; then its body is decrypted in place at
// b + MP_UDP_HDR4 (*blen bytes) and counted for the link's loss
static int udp_open4(coop_node *n, conn *c, uint8_t *b, size_t k, size_t *blen) {
    uint64_t seq = get64(b + 16);
    size_t bl = k - MP_UDP_HDR4 - CAUTH_TAG;
    uint8_t nc[12]; cauth_nonce(nc, c->lurx, seq);
    if (!seq || !caead_open(&c->kurx, nc, b, MP_UDP_HDR4, b + MP_UDP_HDR4, b + MP_UDP_HDR4, bl, b + k - CAUTH_TAG)) { n->bad_tag++; n->udp_junk++; return 0; }
    if (!cauth_replay_ok(&c->useq_max, &c->uwin, seq)) { n->replays++; return 0; }
    closs_seen(&c->loss, seq);
    *blen = bl;
    return 1;
}
static void rtt_sample(conn *c, const uint8_t *b, size_t len) {   // M_PONG with the M_PING's send time: the link's RTT, smoothed (7/8 old, 1/8 new)
    if (len < MP_PING_LEN) return;
    int64_t t = (int64_t)get64(b), s = cplat_now_ms() - t;
    if (!t || s < 0 || s > 60000) return;
    c->srtt8 = c->srtt8 < 0 ? (int32_t)(s * 8) : c->srtt8 + (int32_t)((s * 8 - c->srtt8) / 8);
}
static void pong(coop_node *n, conn *c, const uint8_t *b, size_t len) { cmp_send_frame(n, c, M_PONG, b, len >= MP_PING_LEN ? MP_PING_LEN : 0); }

// ---------- host side ----------
void cmp_host_sync(coop_node *n) {
    for (int i = 0; i < HOST_CONNS; i++) if (n->hc[i].state == CONN_READY && n->hc[i].node > 0 && !n->hc[i].accept_pending) cmp_send_frame(n, &n->hc[i], M_SYNC, n->info, LDN_NETINFO);
}
static void unjoin(conn *c) { c->node = -1; c->token = 0; c->udp_ip = 0; c->udp_port = 0; c->accept_pending = 0; cwipe(c->rtok, sizeof c->rtok); c->has_rtok = 0; }
void cmp_host_accepts(coop_node *n) {
    int64_t now = cplat_now_ms();
    for (int i = 0; i < HOST_CONNS; i++) {
        conn *c = &n->hc[i];
        if (c->state != CONN_READY || c->node <= 0 || !c->accept_pending) continue;
        int read = n->info_seen >= c->accept_gen;
        if (!read && now < c->accept_due) continue;
        uint8_t *a = n->scratch;   // also reached from the game's GetNetworkInfo: nothing big on its stack
        a[0] = (uint8_t)c->node; put64(a + 1, c->token); memcpy(a + 9, n->info, LDN_NETINFO); memcpy(a + MP_ACCEPT_LEN, c->rtok, CAUTH_RTOK);
        cmp_send_frame(n, c, M_ACCEPT, a, MP_ACCEPT_LEN + CAUTH_RTOK);
        c->accept_pending = 0; c->joined_at = now;
        coop_logf(n, "mp: node %d joined (ACCEPT sent %s)", c->node, read ? "after the game read the NetworkInfo" : "without the game reading the NetworkInfo");
    }
}
static void kicked_add(coop_node *n, conn *c, int reason) {   // a resume of a station removed just now learns why, even if it raced the KICK
    if (!c->has_rtok) return;
    int k = 0; int64_t now = cplat_now_ms();
    for (int i = 0; i < KICKED_MAX; i++) if (n->kicked[i].until < n->kicked[k].until) k = i;
    memcpy(n->kicked[k].tok, c->rtok, CAUTH_RTOK); n->kicked[k].reason = reason; n->kicked[k].until = now + RESUME_MS;
}
void cmp_host_kick(coop_node *n, conn *c, int reason) {
    uint8_t r = (uint8_t)reason;
    coop_logf(n, "mp: node %d removed (disconnect reason %d)", c->node, reason);
    kicked_add(n, c, reason);
    cmp_send_frame(n, c, M_KICK, &r, 1);   // a parked link has no socket: the kicked list tells it when it comes back
    c->leaving = 1;
    unjoin(c);
}
void cmp_host_drop(coop_node *n, conn *c) {
    if (c->node > 0) coop_logf(n, "mp: node %d left", c->node);
    unjoin(c);
    if (c->state == CONN_PARKED) conn_init(n, c, CSOCK_BAD, CONN_FREE);
    if (n->ls == COOP_LS_AP_CREATED) { cldn_host_rebuild(n); cmp_host_sync(n); cldn_notify(n); }
}
conn *cmp_host_conn_by_ip(coop_node *n, uint32_t ip) {
    for (int i = 0; i < HOST_CONNS; i++) if ((n->hc[i].state == CONN_READY || n->hc[i].state == CONN_PARKED) && n->hc[i].node > 0 && vip_of(n, n->hc[i].node) == ip) return &n->hc[i];
    return NULL;
}
static void host_welcome(coop_node *n, conn *c, int full, int proto) {   // not full: only the protocol, for a link that is closed next
    uint8_t w[MP_WELCOME_LEN] = {0}; put32(w, MP_MAGIC); put16(w + 4, (uint32_t)proto);
    if (full) { put16(w + 6, c->relay ? 0 : n->udp_port); ident_put(n, w + 8); }
    cmp_send_frame(n, c, M_WELCOME, w, sizeof w);
}
static void host_up(coop_node *n, conn *c) {
    char a[16]; ipstr(a, c->peer_ip);
    c->state = CONN_READY;
    host_welcome(n, c, 1, c->proto);
    if (c->x_rtok) cmp_send_frame(n, c, M_X_RUDP, NULL, 0);   // relay UDP extension (after WELCOME: the station waits for that first)
    if (c->relay) coop_logf(n, "mp: station link %d up through the relay (visitor %u), room code proven", (int)(c - n->hc), c->rly_id);
    else coop_logf(n, "mp: station link %d up from %s:%u%s", (int)(c - n->hc), a, c->peer_port, c->keyed ? ", room code proven" : "");
}
#ifdef COOP_TEST_HOOKS
volatile int coop_test_bad_resumed;
#endif
// M_RESUME: the station of a node whose link went down is back on this new link c (its handshake done), with the resume token its ACCEPT gave
static int resume_is(const conn *c, const uint8_t tok[CAUTH_RTOK], const uint8_t *proof) {   // proof (32 bytes) is this token's, proven on link c
    uint8_t want[32]; cauth_resume_proof(tok, c, want);
    int ok = cct_eq(want, proof, 32);
    cwipe(want, sizeof want);
    return ok;
}
static void host_resume(coop_node *n, conn *c, const uint8_t *tok) {   // tok: the station's proof of its token on c (cauth_resume_proof)
    int64_t now = cplat_now_ms(); uint8_t r[4];
    if (c->node > 0 || n->ls != COOP_LS_AP_CREATED) { put32(r, COOP_LDN_INVALID_STATE); cmp_send_frame(n, c, M_REFUSE, r, 4); return; }
    for (int i = 0; i < KICKED_MAX; i++)
        if (n->kicked[i].until > now && resume_is(c, n->kicked[i].tok, tok)) {   // removed while it was away: it hears so now
            uint8_t why = (uint8_t)n->kicked[i].reason; n->kicked[i].until = 0;
            cmp_send_frame(n, c, M_KICK, &why, 1); c->closing = 1; n->resume_fails++;
            coop_logf(n, "mp: a removed station came back: told it was removed");
            return;
        }
    conn *x = NULL;
    for (int i = 0; i < HOST_CONNS && !x; i++) {
        conn *o = &n->hc[i];
        if (o != c && (o->state == CONN_READY || o->state == CONN_PARKED) && o->node > 0 && o->has_rtok && !o->accept_pending && resume_is(c, o->rtok, tok)) x = o;
    }
    if (!x || memcmp(x->uid, c->uid, 16)) {   // a token from no node, or from another player's: nothing is given back
        put32(r, COOP_LDN_CONNECT_REJECTED); cmp_send_frame(n, c, M_REFUSE, r, 4); c->closing = 1; n->resume_fails++;
        coop_logf(n, "mp: a resume for no node in this room refused");
        return;
    }
    if (cldn_blocked(n, x->uid)) {   // blocked while it was away
        uint8_t why = COOP_DR_REJECTED; cmp_send_frame(n, c, M_KICK, &why, 1); c->closing = 1; n->resume_fails++;
        coop_logf(n, "mp: node %d's player is blocked: not taken back", x->node);
        x->leaving = 1; if (x->state == CONN_READY) x->closing = 2;
        cmp_host_drop(n, x);
        return;
    }
#ifdef COOP_TEST_HOOKS
    if (coop_test_bad_resumed) {   // a stand-in's answer: the node and the NetworkInfo right, new tokens, but no proof of the old token; nothing here changes
        uint8_t *f = n->scratch;
        f[0] = (uint8_t)x->node; cplat_random(f + 1, 8 + CAUTH_RTOK); memcpy(f + 9 + CAUTH_RTOK, n->info, LDN_NETINFO); cplat_random(f + MP_RESUMED_BODY, 32);
        cmp_send_frame(n, c, M_RESUMED, f, MP_RESUMED_LEN);
        return;
    }
#endif
    // the node moves to c, with new keys (c's handshake), a new UDP token and a new resume token; nothing in the NetworkInfo changes
    c->node = x->node; c->lcv = x->lcv; c->platform = x->platform; memcpy(c->user, x->user, sizeof c->user); c->joined_at = x->joined_at;
    if (c->srtt8 < 0) c->srtt8 = x->srtt8;
    cplat_random(&c->token, sizeof c->token); cplat_random(c->rtok, sizeof c->rtok); c->has_rtok = 1; c->accept_pending = 0; c->newer = 1;
    uint8_t *m = n->scratch;
    m[0] = (uint8_t)c->node; put64(m + 1, c->token); memcpy(m + 9, c->rtok, CAUTH_RTOK); memcpy(m + 9 + CAUTH_RTOK, n->info, LDN_NETINFO);
    cauth_resumed_proof(x->rtok, c, m, MP_RESUMED_BODY, m + MP_RESUMED_BODY);   // the old token proves this is the host that gave it
    unjoin(x);   // the old link goes without a word
    if (x->state == CONN_PARKED) conn_init(n, x, CSOCK_BAD, CONN_FREE); else x->closing = 2;
    cmp_send_frame(n, c, M_RESUMED, m, MP_RESUMED_LEN);
    n->resumes++;
    coop_logf(n, "mp: node %d is back%s", c->node, c->relay ? " through the relay" : "");
}
static void host_frame(coop_node *n, conn *c, int type, const uint8_t *b, size_t len) {
    int64_t now = cplat_now_ms();
    if (c->state == CONN_HELLO) {
        if (type != M_HELLO || len < 6 || get32(b) != MP_MAGIC) { bad_input(n, c, "a link from", "no coop HELLO"); return; }
        int proto = get16(b + 4), lan = !c->relay && lan_addr(c->peer_ip);
        int ok = proto == MP_PROTO ? lan : proto == MP_PROTO_INET && n->cfg.auth && n->cfg.room[0];
        if (!ok) {   // told the protocol this host takes from there, so the other end can say what to change
            int mine = lan || !n->cfg.auth ? MP_PROTO : MP_PROTO_INET;
            host_welcome(n, c, 0, mine); c->closing = 1;
            char a[16]; ipstr(a, c->peer_ip);
            if (proto == MP_PROTO) coop_logf(n, "mp: %s speaks coop protocol 2 from outside this network: closed (from the internet, players need the room code)", a);
            else if (proto == MP_PROTO_INET) coop_logf(n, "mp: %s speaks coop protocol 4: closed (internet play is off on this host)", a);
            else coop_logf(n, "mp: %s speaks coop protocol %d, this host %d: closed (both players need the same build of this app)", a, proto, mine);
            return;
        }
        if (len < (proto == MP_PROTO_INET ? MP_HELLO4_LEN : MP_HELLO_LEN)) { bad_input(n, c, "a link from", "a short HELLO"); return; }
        c->proto = proto; c->platform = b[6]; memcpy(c->uid, b + 7, 16);
        size_t hl = proto == MP_PROTO_INET ? MP_HELLO4_LEN : MP_HELLO_LEN;   // a flags byte after it from newer builds (older hosts read past it)
        c->newer = proto == MP_PROTO_INET || (len > hl && (b[hl] & MP_HELLO_F_RESUME));
        if (proto == MP_PROTO_INET) {   // the station proves the room code before anything else is said
            if (!auth_allowed(n, c)) { c->closing = 2; return; }
            memcpy(c->hello, b + 6, 17); memcpy(c->ns, b + MP_HELLO_LEN, CAUTH_NONCE); memcpy(c->dh_peer, b + MP_HELLO_LEN + CAUTH_NONCE, CAUTH_DH);
            cplat_random(c->nh, CAUTH_NONCE);
            if (host_dh(n, c)) { coop_logf(n, "[RED] mp: the system's random source failed: a protocol 4 link closed (no internet play without it)"); c->closing = 2; return; }
            uint8_t ch[MP_CHAL_LEN]; put32(ch, MP_MAGIC); put16(ch + 4, MP_PROTO_INET); memcpy(ch + 6, c->nh, CAUTH_NONCE); memcpy(ch + 6 + CAUTH_NONCE, c->dh_mine, CAUTH_DH);
            cmp_send_frame(n, c, M_AUTH_CHAL, ch, sizeof ch);
            c->state = CONN_AUTH;
            return;
        }
        host_up(n, c);
        return;
    }
    if (c->state == CONN_AUTH) {
        if (type != M_AUTH_PROOF || len < 32) { bad_input(n, c, "a link from", "no room-code proof"); return; }
        uint8_t want[32]; cauth_proof(n->k_auth, 0, c->ns, c->nh, c->dh_peer, c->dh_mine, c->hello, 17, want);
        int ok = cct_eq(want, b, 32);
        cwipe(want, sizeof want);
        if (!ok) { auth_failed(n, c); cmp_send_frame(n, c, M_AUTH_FAIL, NULL, 0); c->closing = 1; return; }
        uint8_t th[32]; cauth_proof(n->k_auth, 1, c->ns, c->nh, c->dh_peer, c->dh_mine, NULL, 0, th);
        cmp_send_frame(n, c, M_AUTH_OK, th, 32);   // the last frame in clear
        int bad = cauth_link_keys(c, n->k_auth, c->ns, c->nh, 1);
        cwipe(c->ns, sizeof c->ns); cwipe(c->nh, sizeof c->nh); cwipe(th, sizeof th);
        if (bad) { bad_input(n, c, "a link from", "an X25519 key that gives no shared secret"); c->closing = 2; return; }
        n->auth_ok++;
        host_up(n, c);
        return;
    }
    if (!bucket_take(&c->frames, now, RATE_FRAMES, 2 * RATE_FRAMES, 1)) { rate_drop(n, c, "frames"); return; }
    switch (type) {
    case M_SCAN_REQ: {
        if (!bucket_take(&c->scans, now, RATE_SCANS, RATE_SCANS, 1)) { rate_drop(n, c, "scan requests"); break; }
        uint8_t *r = n->scratch;   // 1 + 24 + 0x480 bytes
        r[0] = n->ls == COOP_LS_AP_CREATED && n->have_info && link_open(n, c);   // the room is not there for the internet while access is LAN
        ident_put(n, r + 1);
        if (r[0]) memcpy(r + 1 + MP_IDENT_LEN, n->info, LDN_NETINFO);
        cmp_send_frame(n, c, M_SCAN_RESP, r, 1 + MP_IDENT_LEN + (r[0] ? LDN_NETINFO : 0));
        break;
    }
    case M_JOIN: {
        if (len < MP_JOIN_LEN) { bad_input(n, c, "station", "a short JOIN"); return; }
        if (!bucket_take(&c->joins, now, RATE_JOINS, RATE_JOINS, 1)) { uint8_t r[4]; put32(r, COOP_LDN_CONNECT_REJECTED); cmp_send_frame(n, c, M_REFUSE, r, 4); rate_drop(n, c, "joins"); break; }
        char sb[17], name[40]; uint64_t sm;
        if (!ident_get(b + 0x5A, sb, &sm)) { bad_input(n, c, "station", "a JOIN with a bad build ID"); return; }
        uint16_t lcv = get16(b + 0x50);
        cldn_name(name, b + 0x20, 32);
        cldn_ident(n);
        uint32_t res;
        if (c->node > 0) res = COOP_LDN_INVALID_STATE;
        else if (!link_open(n, c)) { res = COOP_LDN_CONNECT_REJECTED; coop_logf(n, "mp: a join from the internet refused: only this network can join now"); }
        else if (cldn_blocked(n, c->uid)) { res = COOP_LDN_CONNECT_REJECTED; coop_logf(n, "mp: a blocked player's join refused"); }
        else res = cldn_host_join(n, c, b, b + 0x20, lcv, get64(b + 0x52), sb, sm);
        if (res) {
            uint8_t r[4]; put32(r, res); cmp_send_frame(n, c, M_REFUSE, r, 4);
            n->refused_join++;
            coop_logf(n, "mp: join from link %d (\"%s\", LocalCommunicationVersion %u) refused: %#x", (int)(c - n->hc), name, lcv, res);
            break;
        }
        // ACCEPT waits until the host's game has read a NetworkInfo that lists the station: KTGL knows senders only from its member table, and the
        // station sends its first datagram as soon as Connect returns
        c->accept_pending = 1; c->accept_gen = n->info_gen; c->accept_due = now + ACCEPT_WAIT_MS;
        for (int i = 0; i < HOST_CONNS; i++) if (&n->hc[i] != c && n->hc[i].state == CONN_READY && n->hc[i].node > 0 && !n->hc[i].accept_pending) cmp_send_frame(n, &n->hc[i], M_SYNC, n->info, LDN_NETINFO);
        uint32_t ip = vip_of(n, c->node);
        coop_logf(n, "mp: node %d joins (\"%s\", LocalCommunicationVersion %u, coop protocol %d%s) as 169.254.%u.%u; %u of %u nodes", c->node, name, lcv, c->proto,
                  c->relay ? ", through the relay" : "", ip >> 8 & 0xFF, ip & 0xFF, n->info[0x67], n->info[0x66]);
        break;
    }
    case M_RESUME:
        if (len < 32) { bad_input(n, c, "station", "a short RESUME"); return; }
        if (!bucket_take(&c->joins, now, RATE_JOINS, RATE_JOINS, 1)) { uint8_t r[4]; put32(r, COOP_LDN_CONNECT_REJECTED); cmp_send_frame(n, c, M_REFUSE, r, 4); rate_drop(n, c, "resumes"); break; }
        host_resume(n, c, b);
        break;
    case M_LEAVE: if (c->node > 0) { c->leaving = 1; cmp_host_drop(n, c); } break;
    case M_DGRAM: host_dgram(n, c, b, len, 0); break;
    case M_PING: pong(n, c, b, len); break;
    case M_PONG: rtt_sample(c, b, len); break;
    case M_X_RUDP: x_peer_says(n, c, b, len); break;   // relay UDP extension
    default: break;   // types of later protocols
    }
}
static void host_accept(coop_node *n) {
    csock s; uint32_t ip; uint16_t port;
    while ((s = cplat_tcp_accept(n->lsock, &ip, &port)) != CSOCK_BAD) {
        int64_t now = cplat_now_ms();
        if (!cmp_src_ok(n, ip)) { cplat_close(s); continue; }
        // A link that has not joined (node <= 0) counts toward its address's PENDING_PER_IP, whatever its state: one device cannot hold every slot by
        // answering PINGs. With every slot taken, an unjoined link makes room: one from the address with the most unjoined links, the oldest of those,
        // so a station scanning with its one link goes last. A joined station's link is never taken. An evicted socket waits in zap[] for the end of
        // this poll; with zap[] full, no more are evicted this time
        int pending = 0, unjoined[HOST_CONNS] = {0}; conn *slot = NULL, *old = NULL;
        for (int j = 0; j < HOST_CONNS; j++) {
            conn *c = &n->hc[j];
            if (c->state == CONN_FREE) { if (!slot) slot = c; continue; }
            if (c->node > 0) continue;
            if (c->peer_ip == ip) pending++;
            for (int k = 0; k < HOST_CONNS; k++) unjoined[j] += n->hc[k].state != CONN_FREE && n->hc[k].node <= 0 && n->hc[k].peer_ip == c->peer_ip;
        }
        if (!slot && n->nzap < (int)(sizeof n->zap / sizeof n->zap[0]))
            for (int j = 0; j < HOST_CONNS; j++) {
                conn *c = &n->hc[j];
                if (!unjoined[j] || c->relay || !(c->state == CONN_HELLO || c->state == CONN_AUTH || c->state == CONN_READY)) continue;
                int b = old ? unjoined[old - n->hc] : 0;
                if (!old || unjoined[j] > b || (unjoined[j] == b && c->opened < old->opened)) old = c;
            }
        if ((!slot && !old) || pending >= PENDING_PER_IP || !bucket_take(&n->accepts, now, RATE_ACCEPTS, RATE_ACCEPTS, 1)) {
            n->rate_drops++;
            if (now - n->log_junk_at >= LOG_GAP_MS) {
                char a[16], why[64]; ipstr(a, ip);
                if (pending >= PENDING_PER_IP) snprintf(why, sizeof why, "it has %d links that have not joined", PENDING_PER_IP);
                else snprintf(why, sizeof why, "%s", !slot && !old ? "every slot is taken" : "too many new links a second");
                coop_logf(n, "mp: a link from %s closed at once: %s", a, why);
                n->log_junk_at = now;
            }
            cplat_close(s); continue;
        }
        if (!slot) {   // its socket closes after this poll (zap), so its number is not reused while the poll's results are read
            char a[16]; ipstr(a, old->peer_ip);
            n->rate_drops++;
            if (now - n->log_junk_at >= LOG_GAP_MS) {
                coop_logf(n, "mp: every slot is taken: link %d from %s (the address with the most links that have not joined), closed for a new one", (int)(old - n->hc), a);
                n->log_junk_at = now;
            }
            zap(n, old->s);
            slot = old;
        }
        conn_init(n, slot, s, CONN_HELLO); slot->peer_ip = ip; slot->peer_port = port;
    }
}
int cmp_host_open(coop_node *n) {
    if (n->hosting) return 0;
    for (int i = 0; i < 25 && n->nzap && n->io_on; i++) cldn_wait(n, 2000000);   // the last network's sockets close after the I/O thread's poll
    // one room, two ways in: the host listens on the LAN, and with a relay its room opens there too while access lets the internet in (rc_timers)
    n->rc_open = 0; n->rc_next = 0; n->rc_fails = 0; n->rc_said = 0; n->rc_rtt = -1; n->rc_ping_at = 0;
    int lo = n->cfg.role == COOP_ROLE_HOST || n->cfg.bind_loopback;
    uint32_t ip = lo ? 0x7F000001u : 0;
    n->lsock = cplat_tcp_listen(ip, n->cfg.port, &n->bound_port);
    if (n->lsock == CSOCK_BAD && n->cfg.role == COOP_ROLE_AUTO && n->cfg.port) {
        coop_logf(n, "mp: port %u is taken (another instance?): the system picks one; DNS-SD tells visitors, join by address needs the port from this log", n->cfg.port);
        n->lsock = cplat_tcp_listen(ip, 0, &n->bound_port);
    }
    if (n->lsock == CSOCK_BAD) { coop_logf(n, "mp: cannot listen on port %u", n->cfg.port); return -1; }
    if (n->cfg.role == COOP_ROLE_HOST && !n->cfg.port) n->cfg.port = n->bound_port;   // a port the system picked stays this host's: stations were given it
    n->husock = cplat_udp_open(ip, n->bound_port, &n->udp_port);
    if (n->husock == CSOCK_BAD) n->husock = cplat_udp_open(ip, 0, &n->udp_port);
    if (n->husock == CSOCK_BAD) n->udp_port = 0;   // stations stay on their control links
    n->hosting = 1;
    n->disc.adv_port = n->bound_port;
    n->disc.adv_want = n->cfg.role == COOP_ROLE_AUTO && n->cfg.discovery;
    if (n->cfg.auth)
        coop_logf(n, "mp: hosting on %s:%u (TCP control), UDP datagrams on %u; LAN players (coop protocol 2) and players with the room code (4, encrypted)%s; "
                     "game build %s, mods %016llx", lo ? "127.0.0.1" : "every interface", n->bound_port, n->udp_port, n->cfg.relay_ip ? ", the room opens at the relay too" : "",
                     n->build[0] ? n->build : "unknown", (unsigned long long)n->mods);
    else coop_logf(n, "mp: hosting on %s:%u (TCP control), UDP datagrams on %u; links from %s addresses only; game build %s, mods %016llx", lo ? "127.0.0.1" : "every interface",
                   n->bound_port, n->udp_port, n->cfg.scope == COOP_SCOPE_LOOPBACK ? "loopback" : "loopback, private (RFC 1918) and link-local",
                   n->build[0] ? n->build : "unknown", (unsigned long long)n->mods);
#ifdef _WIN32
    if (!lo) coop_logf(n, "mp: Windows asks once whether to allow this app on networks: allow Private networks only");
#endif
    return 0;
}
void cmp_host_close(coop_node *n) {
    if (!n->hosting) return;
    n->hosting = 0; n->disc.adv_want = 0;
    if (n->rc.state != CONN_FREE && !n->rc.closing) { n->rc.closing = 1; coop_logf(n, "mp: the relay room closes"); }   // the relay forgets the room
    n->rc_open = 0;
    zap(n, n->lsock); zap(n, n->husock);
    n->lsock = n->husock = CSOCK_BAD; n->bound_port = n->udp_port = 0;
    int k = 0;
    for (int i = 0; i < HOST_CONNS; i++) {
        if (n->hc[i].state == CONN_PARKED) { conn_init(n, &n->hc[i], CSOCK_BAD, CONN_FREE); continue; }   // no socket, no goodbye
        if (n->hc[i].state != CONN_FREE) { if (!n->hc[i].closing) n->hc[i].closing = 1; k++; }   // after their KICKs
    }
    memset(n->kicked, 0, sizeof n->kicked);
    coop_logf(n, "mp: stopped listening; %d link(s) closed", k);
}

// ---------- station side ----------
void cmp_station_leave(coop_node *n) {
    peer *up = cmp_up(n);
    if (up && up->c.state == CONN_READY) cmp_send_frame(n, &up->c, M_LEAVE, NULL, 0);
    n->token = 0; n->udp_ok = 0; n->self = 0; n->upi = -1;
    cwipe(n->rtok, sizeof n->rtok); n->has_rtok = 0; n->lost_since = 0;
}
static void peer_code(peer *p, const char *norm) {   // the room code this station has for the host ("" none): its keys
    if (!strcmp(p->room, norm)) return;
    snprintf(p->room, sizeof p->room, "%s", norm);
    if (norm[0]) croom_keys(p->room, p->k_auth, p->room_id); else { cwipe(p->k_auth, sizeof p->k_auth); cwipe(p->room_id, sizeof p->room_id); }
}
static int peer_proto(coop_node *n, peer *p) { return n->cfg.auth && p->room[0] ? MP_PROTO_INET : MP_PROTO; }
int cmp_peer_cfg(coop_node *n) {
    peer *p = &n->pr[0];
    conn_init(n, &p->c, CSOCK_BAD, CONN_FREE);
    p->used = 1; p->src = PEER_CFG; p->ip = n->cfg.addr; p->port = n->cfg.port; p->compat = 0; p->name[0] = 0;
    peer_code(p, n->cfg.auth ? n->cfg.room : "");   // join with DM_COOP_ROOM: the host's code
    return 0;
}
static void peer_say(coop_node *n, peer *p, int what, const char *fmt, const char *why) {   // a relay or room-code problem: a line when it changes
    if (p->said == what) return;
    p->said = what;
    char t[96]; coop_logf(n, fmt, peer_tag(p, t, sizeof t), why);
}
static void peer_compat(coop_node *n, peer *p) {
    char t[96]; const char *why = NULL;
    if (n->build[0] && p->build[0] && strncmp(n->build, p->build, 16)) why = "game build";
    else if (p->mods != n->mods) why = "mods or cheats";
    int was = p->compat; p->compat = why ? -1 : 1;
    if (why && was != -1)
        coop_logf(n, "mp: host %s hidden from scans: its %s differs (host %s, mods %016llx; this one %s, mods %016llx)", peer_tag(p, t, sizeof t), why,
                  p->build[0] ? p->build : "unknown", (unsigned long long)p->mods, n->build[0] ? n->build : "unknown", (unsigned long long)n->mods);
    if (!why && was == -1) coop_logf(n, "mp: host %s matches this build again", peer_tag(p, t, sizeof t));
}
static int info_lists(coop_node *n, const uint8_t *info, int node) {   // the NetworkInfo has this station at its node id and address
    (void)n;
    if (node <= 0 || node >= LDN_NODES) return 0;   // a host's ACCEPT names any byte: no pointer past the NetworkInfo is even formed
    const uint8_t *nd = info + 0x50 + 0x18 + 0x40 * node;
    return nd[0xB] && nd[0xA] == node && get32(nd) == ((get32(info + 0x68) & 0xFFFFFF00u) | (uint32_t)(node + 1));
}
static uint32_t refuse_code(uint32_t r) {   // a host's REFUSE: only nn::ldn's Connect results reach the game
    switch (r) {
    case COOP_LDN_CONNECT_NOT_FOUND: case COOP_LDN_CONNECT_REJECTED: case COOP_LDN_VERSION_TOO_LOW: case COOP_LDN_VERSION_TOO_HIGH:
    case COOP_LDN_TOO_MANY_PLAYERS: case COOP_LDN_INVALID_STATE: return r;
    default: return COOP_LDN_CONNECT_REJECTED;
    }
}
static void station_hello(coop_node *n, peer *p, conn *c) {   // the link is up (or the relay paired it): HELLO in this link's protocol
    uint8_t h[MP_HELLO4_LEN + 1]; put32(h, MP_MAGIC); put16(h + 4, (uint32_t)c->proto); h[6] = n->cfg.platform; memcpy(h + 7, n->cfg.uid, 16);
    if (c->proto == MP_PROTO_INET) {
        memcpy(c->hello, h + 6, 17); cplat_random(c->ns, CAUTH_NONCE); memcpy(h + MP_HELLO_LEN, c->ns, CAUTH_NONCE);
        if (cauth_dh_new(c)) { coop_logf(n, "[RED] mp: the system's random source failed: no protocol 4 link (no internet play without it)"); c->closing = 2; return; }
        memcpy(h + MP_HELLO_LEN + CAUTH_NONCE, c->dh_mine, CAUTH_DH);
    }
    size_t hl = c->proto == MP_PROTO_INET ? MP_HELLO4_LEN : MP_HELLO_LEN;
    h[hl] = MP_HELLO_F_RESUME;   // this build comes back after a drop: the host keeps its place
    c->state = CONN_HELLO; c->opened = cplat_now_ms();
    cmp_send_frame(n, c, M_HELLO, h, hl + 1);
    (void)p;
}
static void station_give_up(coop_node *n, const char *why) {   // a resume that cannot work: lost as before the resume existed
    if (!n->lost_since) return;
    coop_logf(n, "mp: not back in the room: %s", why);
    n->resume_fails++;
    cldn_station_lost(n, COOP_DR_SIGNAL_LOST);
}
static void station_frame(coop_node *n, peer *p, int type, const uint8_t *b, size_t len) {
    conn *c = &p->c; int idx = (int)(p - n->pr); int64_t now = cplat_now_ms(); char t[96];
    if (c->state == CONN_HELLO && c->proto == MP_PROTO_INET && !c->keyed && type == M_AUTH_CHAL) {   // prove the room code
        if (len < MP_CHAL_LEN || get32(b) != MP_MAGIC || get16(b + 4) != MP_PROTO_INET) { bad_input(n, c, "host", "a bad room-code challenge"); return; }
        if (p->has_pin && !cct_eq(p->pin, b + 6 + CAUTH_NONCE, CAUTH_DH)) {   // not the key the lobby lists for this room: not its host, whoever has the code
            n->auth_fail++; p->fails++; p->dead_until = now + AUTH_RETRY_MS; c->closing = 2;
            peer_say(n, p, 12, "mp: host %s %s", "is not the host the room list names (another key): not joined (dialled again in 30 s)");
            if (cmp_up(n) == p) station_give_up(n, "the host is not the one the room list names");
            return;
        }
        memcpy(c->nh, b + 6, CAUTH_NONCE); memcpy(c->dh_peer, b + 6 + CAUTH_NONCE, CAUTH_DH);
        uint8_t pr[32]; cauth_proof(p->k_auth, 0, c->ns, c->nh, c->dh_mine, c->dh_peer, c->hello, 17, pr);
        cmp_send_frame(n, c, M_AUTH_PROOF, pr, 32);
        cwipe(pr, sizeof pr);
        c->state = CONN_AUTH;
        if (cmp_up(n) == p && n->lost_since && n->has_rtok) {   // getting back in: two round trips fewer. The keys are the exchange's either way;
            // the RESUME's proof is bound to this link's own value, so a host that then fails its proof (not the room's host) gets nothing it can use
            if (cauth_link_keys(c, p->k_auth, c->ns, c->nh, 0)) { bad_input(n, c, "host", "an X25519 key that gives no shared secret"); c->closing = 2; return; }
            c->keyed = 0; c->tx_keyed = 1;   // sealed out from here; in, after AUTH_OK
            uint8_t rp[32]; cauth_resume_proof(n->rtok, c, rp);
            cmp_send_frame(n, c, M_RESUME, rp, sizeof rp); cwipe(rp, sizeof rp);
            c->resume_sent = 1;
        }
        return;
    }
    if (c->state == CONN_AUTH) {   // the host's answer: its own proof, or a refusal of this one
        if (type == M_AUTH_FAIL) {
            n->auth_fail++; p->fails++; p->dead_until = now + AUTH_RETRY_MS; c->closing = 1;
            peer_say(n, p, 10, "mp: host %s refused the room code: %s", "it is not this room's code (dialled again in 30 s)");
            if (cmp_up(n) == p) station_give_up(n, "the host refused the room code");
            return;
        }
        if (type != M_AUTH_OK || len < 32) { bad_input(n, c, "host", "no answer to the room-code proof"); return; }
        uint8_t want[32]; cauth_proof(p->k_auth, 1, c->ns, c->nh, c->dh_mine, c->dh_peer, NULL, 0, want);
        int ok = cct_eq(want, b, 32);
        cwipe(want, sizeof want);
        if (!ok) {
            n->auth_fail++; p->fails++; p->dead_until = now + AUTH_RETRY_MS; c->closing = 2;
            peer_say(n, p, 11, "mp: host %s %s", "did not prove the room code: not the host this code belongs to (dialled again in 30 s)");
            if (cmp_up(n) == p) station_give_up(n, "the host did not prove the room code");
            return;
        }
        int bad = c->tx_keyed ? 0 : cauth_link_keys(c, p->k_auth, c->ns, c->nh, 0);   // made at the challenge while getting back in
        if (c->tx_keyed) { c->keyed = 1; c->tx_keyed = 0; }
        cwipe(c->ns, sizeof c->ns); cwipe(c->nh, sizeof c->nh);
        if (bad) { bad_input(n, c, "host", "an X25519 key that gives no shared secret"); c->closing = 2; return; }
        n->auth_ok++;
        c->state = CONN_HELLO;   // the WELCOME comes next, sealed
        return;
    }
    if (c->state == CONN_HELLO) {
        if (type != M_WELCOME || len < 6 || get32(b) != MP_MAGIC) { bad_input(n, c, "host", "no coop WELCOME"); return; }
        int proto = get16(b + 4);
        if (proto != c->proto) {
            // never dialled again without the code: a host that has a code speaks protocol 4, so a protocol 2 answer here is no host of this room (and a
            // clear WELCOME is what anyone on the path could send). Not dialled again while this peer lasts (a DNS-SD entry that comes back is a new one)
            if (proto == MP_PROTO && c->proto == MP_PROTO_INET) coop_logf(n, "[RED] mp: host %s answered protocol 4 with protocol 2: not dialled again without its room code", peer_tag(p, t, sizeof t));
            coop_logf(n, "mp: host %s speaks coop protocol %d, this link %d: hidden from scans (%s)", peer_tag(p, t, sizeof t), proto, c->proto,
                      proto == MP_PROTO_INET || c->proto == MP_PROTO_INET ? "internet play and the room code decide it" : "both players need the same build of this app");
            p->compat = -2; c->closing = 1;
            if (cmp_up(n) == p) station_give_up(n, "the host speaks another protocol now");
            return;
        }
        if (c->proto == MP_PROTO_INET && !c->keyed) { bad_input(n, c, "host", "a WELCOME without the room-code handshake"); return; }
        if (len < MP_WELCOME_LEN || !ident_get(b + 8, p->build, &p->mods)) { bad_input(n, c, "host", "a short or bad WELCOME"); return; }
        p->udp_port = c->relay ? 0 : get16(b + 6);   // through a relay, game datagrams stay on the link (or the relay's UDP, or the direct path)
        c->state = CONN_READY; p->fails = 0; p->dead_until = 0; p->said = 0;
        peer_compat(n, p);
        coop_logf(n, "mp: host link up: %s%s%s", peer_tag(p, t, sizeof t), c->relay ? " through the relay" : "", c->keyed ? ", room code proven" : "");
        if (c->x_rtok) cmp_send_frame(n, c, M_X_RUDP, NULL, 0);   // relay UDP extension
        if (cmp_up(n) == p && n->lost_since && !c->resume_sent) {   // back for the node this station had: its token proven on this link, never the token itself
            uint8_t pr[32]; cauth_resume_proof(n->rtok, c, pr);
            cmp_send_frame(n, c, M_RESUME, pr, sizeof pr); cwipe(pr, sizeof pr);
        }
        return;
    }
    if (!bucket_take(&c->frames, now, RATE_FRAMES, 2 * RATE_FRAMES, 1)) { rate_drop(n, c, "frames"); return; }
    switch (type) {
    case M_SCAN_RESP: {
        if (len < 1 + MP_IDENT_LEN || (b[0] && len < 1 + MP_IDENT_LEN + LDN_NETINFO)) { bad_input(n, c, "host", "a short SCAN_RESP"); return; }
        if (!ident_get(b + 1, p->build, &p->mods)) { bad_input(n, c, "host", "a SCAN_RESP with a bad build ID"); return; }
        if (!p->scan_wait) break;
        peer_compat(n, p);
        p->scan_has = 0;
        if (b[0]) {
            uint8_t *info = n->scratch; char why[96];
            memcpy(info, b + 1 + MP_IDENT_LEN, LDN_NETINFO);
            if (cldn_info_sane(info, why, sizeof why)) { memcpy(p->scan_info, info, LDN_NETINFO); p->scan_has = 1; }
            else { n->bad_input++; coop_logf(n, "mp: host %s sent a NetworkInfo the game must not read (%s): not listed", peer_tag(p, t, sizeof t), why); }
        }
        p->scan_done = 1;
        break;
    }
    case M_ACCEPT: {
        if (len < MP_ACCEPT_LEN) { bad_input(n, c, "host", "a short ACCEPT"); return; }
        if (!n->join_wait || n->join_peer != idx || n->ls != COOP_LS_STATION || n->join_done) { cmp_send_frame(n, c, M_LEAVE, NULL, 0); break; }   // Connect gave up already
        uint8_t *info = n->scratch; char why[96];
        memcpy(info, b + 9, LDN_NETINFO);
        int ok = cldn_info_sane(info, why, sizeof why);
        if (ok && !info_lists(n, info, b[0])) { ok = 0; snprintf(why, sizeof why, "node %u is not this station", b[0]); }
        if (ok && memcmp(info, p->scan_info, 0x20)) { ok = 0; snprintf(why, sizeof why, "another network than the one scanned"); }
        if (!ok) {
            n->bad_input++;
            coop_logf(n, "mp: host %s sent an ACCEPT the game must not read (%s): not joined", peer_tag(p, t, sizeof t), why);
            cmp_send_frame(n, c, M_LEAVE, NULL, 0);
            n->join_result = COOP_LDN_CONNECT_REJECTED; n->join_done = 1;
            break;
        }
        n->self = b[0]; n->token = get64(b + 1);
        n->has_rtok = len >= MP_ACCEPT_LEN + CAUTH_RTOK;   // an older host gives none: no resume, a silent link is lost after 10 s as before
        if (n->has_rtok) memcpy(n->rtok, b + MP_ACCEPT_LEN, CAUTH_RTOK);
        n->lost_since = 0; n->joined_at = now;
        memcpy(n->info, info, LDN_NETINFO); n->have_info = 1; n->info_gen++;
        n->subnet = get32(n->info + 0x68) & 0xFFFFFF00u;   // node 0's address
        n->upi = idx;
        n->udp_ok = 0; n->next_uhello = now; n->uhello_until = now + UHELLO_FOR_MS;
        if (!n->cfg.tcp_only && p->udp_port && n->susock == CSOCK_BAD)
            n->susock = cplat_udp_open(coop_addr4_class(p->ip) == COOP_ADDR_LOOPBACK ? 0x7F000001u : 0, 0, NULL);
        n->reason = COOP_DR_NONE;
        cldn_set_state(n, COOP_LS_STATION_CONNECTED);
        n->join_result = 0; n->join_done = 1;
        break;
    }
    case M_RESUMED: {
        if (len < MP_RESUMED_LEN) { bad_input(n, c, "host", "a short RESUMED"); return; }
        if (cmp_up(n) != p || !n->lost_since) break;   // not asked for: ignored
        {   // only the host that gave the resume token can prove it has it: anyone else with the room code (a stand-in while the host's link is
            // down) is not taken for the host, and the station goes on trying until RESUME_MS
            uint8_t want[32]; cauth_resumed_proof(n->rtok, c, b, MP_RESUMED_BODY, want);
            int good = cct_eq(want, b + MP_RESUMED_BODY, 32); cwipe(want, sizeof want);
            if (!good) {
                n->bad_input++; c->closing = 2;
                peer_say(n, p, 13, "mp: host %s %s", "sent a RESUMED without the proof of the resume token: not taken, still getting back in");
                return;
            }
        }
        uint8_t *info = n->scratch; char why[96];
        memcpy(info, b + 9 + CAUTH_RTOK, LDN_NETINFO);
        int ok = b[0] == n->self && cldn_info_sane(info, why, sizeof why) && info_lists(n, info, n->self) && (get32(info + 0x68) & 0xFFFFFF00u) == n->subnet &&
                 !memcmp(info, n->info, 0x20);
        if (!ok) { n->bad_input++; c->closing = 2; station_give_up(n, "the host gave back another node or network"); break; }
        int64_t away = now - n->lost_since;
        n->token = get64(b + 1); memcpy(n->rtok, b + 9, CAUTH_RTOK); n->has_rtok = 1; n->lost_since = 0;
        if (memcmp(info, n->info, LDN_NETINFO)) { memcpy(n->info, info, LDN_NETINFO); n->info_gen++; cldn_notify(n); }
        n->udp_ok = 0; n->next_uhello = now; n->uhello_until = now + UHELLO_FOR_MS;
        if (!n->cfg.tcp_only && p->udp_port && n->susock == CSOCK_BAD)
            n->susock = cplat_udp_open(coop_addr4_class(p->ip) == COOP_ADDR_LOOPBACK ? 0x7F000001u : 0, 0, NULL);
        n->resumes++;
        coop_logf(n, "mp: back in the room as node %d after %lld ms%s", n->self, (long long)away, c->relay ? " (through the relay)" : "");
        break;
    }
    case M_REFUSE:
        if (len < 4) { bad_input(n, c, "host", "a short REFUSE"); return; }
        if (n->join_wait && n->join_peer == idx && !n->join_done) { n->join_result = refuse_code(get32(b)); n->join_done = 1; }
        else if (cmp_up(n) == p && n->lost_since) { c->closing = 1; station_give_up(n, "the host has no place for this station any more"); }
        break;
    case M_SYNC:
        if (len < LDN_NETINFO) { bad_input(n, c, "host", "a short SYNC"); return; }
        if (n->ls == COOP_LS_STATION_CONNECTED && n->upi == idx) {
            uint8_t *info = n->scratch; char why[96];
            memcpy(info, b, LDN_NETINFO);
            if (!cldn_info_sane(info, why, sizeof why) || !info_lists(n, info, n->self) || (get32(info + 0x68) & 0xFFFFFF00u) != n->subnet || memcmp(info, n->info, 0x20)) {
                n->bad_input++;
                if (n->bad_input <= 8) coop_logf(n, "mp: host %s sent a NetworkInfo update the game must not read: ignored", peer_tag(p, t, sizeof t));
                break;
            }
            memcpy(n->info, info, LDN_NETINFO); n->info_gen++; cldn_notify(n);
        }
        break;
    case M_KICK:
        if (n->upi == idx) { int r = len ? b[0] : COOP_DR_DESTROYED_BY_USER; n->has_rtok = 0; cldn_station_lost(n, r >= COOP_DR_BY_USER && r <= COOP_DR_SIGNAL_LOST ? r : COOP_DR_SIGNAL_LOST); }
        break;
    case M_DGRAM: station_dgram(n, p, b, len, 0); break;
    case M_PING: pong(n, c, b, len); break;
    case M_PONG: rtt_sample(c, b, len); break;
    case M_X_RUDP: x_peer_says(n, c, b, len); break;   // relay UDP extension
    default: break;
    }
}

// ---------- relay UDP extension and the direct path ----------
static void x_token(coop_node *n, conn *c, const uint8_t *m) {   // the relay's message: this link's token
    uint64_t t = get32(m + 8) | (uint64_t)get32(m + 12) << 32;
    if (!t) return;
    if (n->x_rsock == CSOCK_BAD) n->x_rsock = cplat_udp_open(0, 0, NULL);
    if (n->x_rsock == CSOCK_BAD) { coop_logf(n, "mp: no UDP socket for relay UDP: datagrams stay on the link"); return; }
    c->x_rtok = t; c->x_next = 0; c->x_fast = cplat_now_ms() + 5000;
}
// This end asks the relay for the direct path on c: internet play, the app said who may see this device's address (coop_online_set) and it is not
// hidden, a joined station's link through the relay; the host only while anyone with the code may join (a room open to everyone stays on the relay)
static int d_want(coop_node *n, const conn *c) {
    if (!n->cfg.auth || !n->oset || (n->oflags & COOP_ONLINE_HIDE) || !c->relay || !c->keyed || c->state != CONN_READY) return 0;
    if (is_host_conn(n, c)) return c->node > 0 && !c->accept_pending && n->access == COOP_ACCESS_CODE;
    peer *up = cmp_up(n);
    return up && &up->c == c && !n->lost_since;
}
// M_X_RUDP from the other end: empty, it has a relay token (and its relay UDP arrives); one byte, whether its relay UDP arrives now
static void x_peer_says(coop_node *n, conn *c, const uint8_t *b, size_t len) {
    if (!c->x_rtok) return;
    int ok = !len || b[0];
    if (c->x_on && ok != c->x_peer_ok) coop_logf(n, "mp: the other end's relay UDP %s", ok ? "is back" : "went quiet: datagrams on the link");
    c->x_peer = 1; c->x_peer_ok = ok;
}
static void x_bind(coop_node *n, conn *c) {
    uint8_t m[RLY_X_HDR] = {0};
    put32(m, RLY_X_UMAGIC); m[4] = RLY_XU_BIND; m[5] = d_want(n, c) ? RLY_XU_DIRECT : 0; put64(m + 8, c->x_rtok);
    cplat_sendto(n->x_rsock, m, sizeof m, c->peer_ip, c->peer_port);
}
static void d_off(coop_node *n, conn *c, const char *why) {
    if (c->d_on) { coop_logf(n, "mp: datagrams through the relay again (%s)", why); c->d_since = cplat_now_ms(); }   // a new try of the same endpoint
    c->d_on = 0;
}
static void d_tick(coop_node *n, conn *c, int64_t now) {
    if (!d_want(n, c)) { if (c->d_ip) { d_off(n, c, "the direct path is not allowed now"); c->d_ip = 0; c->d_port = 0; } return; }
    if (c->d_on && now - c->d_last_rx >= DIRECT_IDLE_MS) d_off(n, c, "no direct traffic for 2 s");
    if (!c->d_ip || now < c->d_next) return;
    if (!c->d_on && c->d_since && now - c->d_since >= PROBE_GIVEUP_MS) return;   // an X_PEER's endpoint never answered: no more probes there (a new X_PEER tries again)
    uint8_t *body = n->scratch + DG_OFF; put64(body, (uint64_t)now);
    d_send(n, c, U_PROBE, link_token(n, c), 8);
    c->d_next = now + (c->d_on ? PROBE_KEEP_MS : now - c->d_since < PROBE_FAST_MS ? PROBE_MS : PROBE_SLOW_MS);
}
static void d_peer(coop_node *n, conn *c, const uint8_t *m) {   // X_PEER: the other end's public endpoint, as the relay saw it
    uint32_t ip = (uint32_t)m[0] << 24 | (uint32_t)m[1] << 16 | (uint32_t)m[2] << 8 | m[3];
    uint16_t port = (uint16_t)(m[4] << 8 | m[5]);
    int k = coop_addr4_class(ip);   // a public endpoint, or one where the relay itself is (a test relay on this machine or network): never another of this network's hosts
    if (!d_want(n, c) || !port || k == COOP_ADDR_INVALID || (k != COOP_ADDR_PUBLIC && k != coop_addr4_class(c->peer_ip))) return;   // c is through the relay: peer_ip is the relay's
    if (ip == c->d_ip && port == c->d_port) return;
    if (c->d_ip && cplat_now_ms() - c->d_since < XPEER_GAP_MS) return;   // a relay that keeps naming new targets gets one a second, no more
    int fresh = !c->d_ip;
    c->d_ip = ip; c->d_port = port; c->d_next = 0; c->d_since = cplat_now_ms();
    if (fresh) coop_logf(n, "mp: trying the direct path%s", is_host_conn(n, c) ? " to a station" : " to the host");   // never the address itself
}
static void d_rx(coop_node *n, conn *c, peer *p, int type, const uint8_t *body, size_t blen, uint32_t ip, uint16_t port) {   // a sealed datagram straight from the other end
    int64_t now = cplat_now_ms();
    if (!d_want(n, c)) {   // not allowed now: no probe is answered, so the other end goes back to the relay within DIRECT_IDLE_MS; its datagrams
        if (type != U_DGRAM) { n->udp_junk++; return; }   // until then still count (they are sealed, and its own address is no news)
        if (p) station_dgram(n, p, body, blen, 1); else host_dgram(n, c, body, blen, 1);
        return;
    }
    if (type == U_PROBE || type == U_PROBE_ACK) {
        if (!bucket_take(&c->probes, now, RATE_PROBES, RATE_PROBES, 1)) { rate_drop(n, c, "direct probes"); return; }
        c->d_ip = ip; c->d_port = port;   // where its sealed packets come from is where it is (a NAT may have moved it)
        c->d_last_rx = now;
        if (type == U_PROBE) { if (blen <= 64) { memcpy(n->scratch + DG_OFF, body, blen); d_send(n, c, U_PROBE_ACK, link_token(n, c), blen); } }
        else if (!c->d_on) { c->d_on = 1; coop_logf(n, "mp: datagrams go the direct path%s", is_host_conn(n, c) ? " (a station)" : " (to the host)"); }
        return;
    }
    if (type != U_DGRAM) { n->udp_junk++; return; }
    c->d_last_rx = now;
    if (c->d_ip != ip || c->d_port != port) { c->d_ip = ip; c->d_port = port; }
    if (p) station_dgram(n, p, body, blen, 1); else host_dgram(n, c, body, blen, 1);
}
// Binds every 100 ms for 5 s, then every second until both ends are bound and the other end offered it; then every 5 s (the NAT's mapping); every
// 500 ms while this end wants the direct path and has no X_PEER yet
static void x_tick(coop_node *n, conn *c, int64_t now) {
    if (!c->x_rtok || c->state != CONN_READY || c->closing || n->x_rsock == CSOCK_BAD) return;
    if (!c->x_on && c->x_bound && c->x_peer && c->keyed) {
        c->x_on = 1; c->x_said = 1;   // its offer (M_X_RUDP) said the other end's relay UDP arrives; the BOUND that set x_bound came to this end
        if (c->relay && c->rly_id) coop_logf(n, "mp: visitor %u datagrams over UDP through the relay", c->rly_id);
        else coop_logf(n, "mp: datagrams over UDP through the relay");
    }
    if (c->x_on) {   // this end's relay UDP went quiet or came back: the other end hears it, so neither sends where the other does not receive
        int f = x_fresh(c, now);
        if (f != c->x_said) {
            uint8_t v = (uint8_t)f; c->x_said = f;
            cmp_send_frame(n, c, M_X_RUDP, &v, 1);
            coop_logf(n, "mp: relay UDP %s", f ? "is back" : "went quiet: datagrams on the link");
        }
    }
    d_tick(n, c, now);
    int quiet = c->x_on && now - c->x_rx >= X_QUIET_MS;
    if (quiet && c->x_next > now + X_PROBE_MS) c->x_next = now + X_PROBE_MS;   // a bind soon: its BOUND says whether relay UDP still works
    if (now < c->x_next) return;
    x_bind(n, c);
    c->x_next = now + (d_want(n, c) && !c->d_ip ? 500 : quiet ? X_PROBE_MS : c->x_on ? 5000 : now < c->x_fast ? 100 : 1000);
}
static conn *x_conn(coop_node *n, uint64_t rt, peer **pp) {   // the link with this relay token
    *pp = NULL;
    if (!rt) return NULL;
    for (int j = 0; j < HOST_CONNS; j++) if (n->hc[j].state == CONN_READY && n->hc[j].x_rtok == rt) return &n->hc[j];
    for (int j = 0; j < PEERS; j++) if (n->pr[j].used && n->pr[j].c.state == CONN_READY && n->pr[j].c.x_rtok == rt) { *pp = &n->pr[j]; return &n->pr[j].c; }
    return NULL;
}
static conn *d_conn(coop_node *n, uint64_t token, peer **pp) {   // the joined link a datagram's token names (the station's token, both ways)
    *pp = NULL;
    if (!token) return NULL;
    for (int j = 0; j < HOST_CONNS; j++) { conn *c = &n->hc[j]; if (c->state == CONN_READY && c->node > 0 && c->token == token && c->keyed && c->relay) return c; }
    peer *up = cmp_up(n);
    if (up && n->token == token && up->c.state == CONN_READY && up->c.keyed && up->c.relay) { *pp = up; return &up->c; }
    return NULL;
}
// The relay UDP socket: the relay's BOUND, X_PEER and DATA (from the relay's address only), and the direct path's packets (sealed, from anywhere)
static void x_read(coop_node *n) {
    uint8_t b[RLY_X_HDR + MP_UDP_HDR4 + MP_DG_HDR + COOP_DGRAM_MAX + CAUTH_TAG + 64];   // the I/O thread's own stack
    for (int i = 0; i < UDP_READS; i++) {
        uint32_t ip; uint16_t port;
        int64_t k = cplat_recvfrom(n->x_rsock, b, sizeof b, &ip, &port);
        if (k == -1 || k == -2) break;
        if (k < 0 || k == (int64_t)sizeof b || k < 4) { n->udp_junk++; continue; }
        peer *p; conn *c; size_t dn;
        if (get32(b) == MP_UMAGIC4) {   // the direct path
            if (k < MP_UDP_HDR4 + CAUTH_TAG || !(c = d_conn(n, get64(b + 8), &p)) || c->closing) { n->udp_junk++; continue; }
            if (!udp_open4(n, c, b, (size_t)k, &dn)) continue;
            d_rx(n, c, p, b[4], b + MP_UDP_HDR4, dn, ip, port);
            continue;
        }
        if (k < RLY_X_HDR || get32(b) != RLY_X_UMAGIC || !(c = x_conn(n, get64(b + 8), &p)) || c->closing || ip != c->peer_ip || port != c->peer_port) { n->udp_junk++; continue; }
        if (b[4] == RLY_XU_BOUND && k == RLY_X_HDR) { c->x_rx = cplat_now_ms(); if (b[5] & 1) c->x_bound = 1; continue; }
        if (b[4] == RLY_XU_PEER && k == RLY_X_PEER_LEN) { c->x_rx = cplat_now_ms(); d_peer(n, c, b + RLY_X_HDR); continue; }
        uint8_t *d = b + RLY_X_HDR; size_t dl = (size_t)k - RLY_X_HDR;
        if (b[4] != RLY_XU_DATA || !c->keyed || dl < MP_UDP_HDR4 + CAUTH_TAG || get32(d) != MP_UMAGIC4 || d[4] != U_DGRAM) { n->udp_junk++; continue; }
        uint64_t token = get64(d + 8);
        if (p ? !n->token || token != n->token || cmp_up(n) != p : c->node <= 0 || token != c->token) { n->udp_junk++; continue; }
        if (!udp_open4(n, c, d, dl, &dn)) continue;
        c->x_rx = cplat_now_ms();
        if (p) station_dgram(n, p, d + MP_UDP_HDR4, dn, 1); else host_dgram(n, c, d + MP_UDP_HDR4, dn, 1);
    }
}

// ---------- the I/O thread ----------
// A host's station link that went down: the node keeps its place for the station to come back (RESUME_MS from its last word); the game sees nothing
static int host_park(coop_node *n, conn *c, const char *why) {
    int64_t now = cplat_now_ms(), until = c->last_rx + RESUME_MS;
    if (c->node <= 0 || !c->has_rtok || !c->newer || c->leaving || c->accept_pending || !n->hosting || n->ls != COOP_LS_AP_CREATED || now >= until) return 0;
    int node = c->node, proto = c->proto, relay = c->relay; uint8_t uid[16], user[0x30], plat = c->platform, rtok[CAUTH_RTOK]; uint16_t lcv = c->lcv;
    int64_t joined = c->joined_at; int32_t srtt8 = c->srtt8; uint32_t pip = c->peer_ip;
    memcpy(uid, c->uid, 16); memcpy(user, c->user, sizeof user); memcpy(rtok, c->rtok, sizeof rtok);
    cplat_close(c->s);
    conn_init(n, c, CSOCK_BAD, CONN_PARKED);
    c->node = node; c->proto = proto; c->relay = relay; c->platform = plat; c->lcv = lcv; c->joined_at = joined; c->srtt8 = srtt8; c->peer_ip = pip;
    memcpy(c->uid, uid, 16); memcpy(c->user, user, sizeof user); memcpy(c->rtok, rtok, sizeof rtok); c->has_rtok = 1; c->park_until = until;
    cwipe(rtok, sizeof rtok);
    coop_logf(n, "mp: node %d's link is down (%s): its place is kept for %lld ms", node, why, (long long)(until - now));
    return 1;
}
static void conn_close(coop_node *n, conn *c, peer *p, const char *why) {
    char t[96]; int64_t now = cplat_now_ms();
    if (p) {
        if (c->state == CONN_READY) coop_logf(n, "mp: host link down: %s (%s)", peer_tag(p, t, sizeof t), why);
        if (cmp_up(n) == p) {
            int32_t keep = c->srtt8;
            if (n->has_rtok && n->ls == COOP_LS_STATION_CONNECTED && (!n->lost_since || now - n->lost_since < RESUME_MS)) {   // dialled again at once
                if (!n->lost_since) {
                    n->lost_since = c->state == CONN_READY ? c->last_rx : now; n->lost_closed = c->closing == 3 && c->relay; n->lost_noroom = 0;
                    coop_logf(n, "mp: the link to the host is lost: getting back in");
                }
                // the loss itself: dialled again at once; a failed try keeps its pause (a relay's "no room" or "limit" set a longer one): resetting it
                // here made a guest of a host gone from the relay dial hundreds of times a second
                int64_t next = c->state == CONN_READY ? now : now + RESUME_RETRY_MS;
                if (p->dead_until < next) p->dead_until = next;
                n->udp_ok = 0; p->next_dial = p->dead_until;
            } else { cldn_station_lost(n, COOP_DR_SIGNAL_LOST); n->udp_ok = 0; }
            cplat_close(c->s);
            conn_init(n, c, CSOCK_BAD, CONN_FREE);
            c->srtt8 = keep;   // the bars keep the last RTT while the link comes back
            return;
        }
        if (p->scan_wait) p->scan_done = 1;
        if (n->join_wait && n->join_peer == (int)(p - n->pr) && !n->join_done) { n->join_result = COOP_LDN_CONNECT_NOT_FOUND; n->join_done = 1; }
    } else {
        if (c->state == CONN_READY) { char a[16]; ipstr(a, c->peer_ip); coop_logf(n, "mp: station link %d down: %s (%s)", (int)(c - n->hc), a, why); }
        if (host_park(n, c, why)) return;
        if (c->node > 0) cmp_host_drop(n, c);
    }
    cplat_close(c->s);
    conn_init(n, c, CSOCK_BAD, CONN_FREE);
}
static void conn_read(coop_node *n, conn *c, peer *p) {
    for (int round = 0; round < 64 && (c->closing == 0 || c->closing == 3); round++) {   // a link being closed after its goodbye reads nothing more
        int more = 0;
        if (c->rxn < RX_MAX && !c->closing) {   // never more than a frame and a read unparsed: a peer cannot make the buffer grow
            if (grow(&c->rx, &c->rxcap, RX_MAX)) { c->closing = 2; return; }
            int64_t k = cplat_recv(c->s, c->rx + c->rxn, RX_MAX - c->rxn);
            if (k == 0 || k < -1) c->closing = 3;   // what arrived before the end is still read
            else if (k > 0) { c->rxn += (size_t)k; c->last_rx = cplat_now_ms(); more = c->rxn == RX_MAX; }
        }
        size_t off = 0;
        // relay UDP extension: the relay's token for this link comes before the visitor's OK, or before the host's first frame
        if (c->x_rflag && ((p && c->state == CONN_RELAY) || (!p && c->x_rpend)) && c->rxn >= 4) {
            if (get32(c->rx) != RLY_MAGIC) c->x_rpend = 0;   // frames: no token (a relay without the extension, or a visitor that did not ask)
            else if (c->rxn >= RLY_MSG_LEN && c->rx[4] == RLY_X_UDP) {
                x_token(n, c, c->rx);
                memmove(c->rx, c->rx + RLY_MSG_LEN, c->rxn - RLY_MSG_LEN); c->rxn -= RLY_MSG_LEN; c->x_rpend = 0;
            } else if (!p && c->rxn >= RLY_MSG_LEN) c->x_rpend = 0;   // left to the frames (a bad frame length closes the link)
        }
        if (c->state == CONN_RELAY && p && c->rxn >= RLY_MSG_LEN) {   // the relay's answer to a station's JOIN: paired with the host, or why not
            const uint8_t *m = c->rx;
            int64_t now = cplat_now_ms();
            off = RLY_MSG_LEN;
            if (get32(m) == RLY_MAGIC && m[4] == RLY_OK) station_hello(n, p, c);
            else {
                int code = get32(m) == RLY_MAGIC && m[4] == RLY_ERR ? m[5] : RLY_E_BAD;
                peer_say(n, p, 100 + code, "mp: %s: the relay says %s", relay_err(code));
                p->fails++; p->dead_until = now + (code == RLY_E_NOROOM || code == RLY_E_TIMEOUT ? 2000 : 5000);   // within the relay's lookups a minute
                // getting back in: soon again, but no room there means the host is not back at the relay yet (once a second is enough within the 10 s),
                // and a relay at its limit gets the normal pause (every 200 ms ran a guest into the per-address limit on a device run)
                if (cmp_up(n) == p && n->lost_since && code != RLY_E_LIMIT) p->dead_until = now + (code == RLY_E_NOROOM ? 1000 : RESUME_RETRY_MS);
                c->closing = 2;
                // the host's side closed the link (the relay closes a pair when the host's link to it closes) and the relay has no room with this
                // code any more: the host's game stopped. A goodbye that did not get out before the process went (a kill) reads the same as
                // its KICK: the room ended, which the game shows as such, not a lost link it waits out. A host that only roams closes nothing
                // (its links go silent) and keeps or soon reopens its room at the relay
                // Twice, a second apart: a relay that restarted (it closed every link) may answer "no room" once before the host is back there
                if (code == RLY_E_NOROOM && cmp_up(n) == p && n->lost_since && n->lost_closed && ++n->lost_noroom >= 2) {
                    coop_logf(n, "mp: the host's link closed and the relay has no room with this code: the host ended the room");
                    n->resume_fails++;
                    cldn_station_lost(n, COOP_DR_DESTROYED_BY_USER);
                }
            }
        }
        size_t tl = c->keyed ? CAUTH_TAG : 0;
        while (c->state != CONN_RELAY && !c->x_rpend && c->rxn - off >= 5 && (c->closing == 0 || c->closing == 3)) {
            uint32_t fl = get32(c->rx + off);
            if (fl < 1 + tl || fl > MP_FRAME_MAX) { bad_input(n, c, p ? "host" : "a link from", "a bad frame length"); break; }
            if (c->rxn - off < 4 + (size_t)fl) break;
            uint8_t *b = c->rx + off + 5;
            size_t bl = fl - 1 - tl;
            if (tl) {   // protocol 4: opened in place with this direction's frame count as the nonce; the header is the associated data
                uint8_t nc[12]; cauth_nonce(nc, c->lrx, c->seq_rx);
                if (c->seq_rx == UINT64_MAX || !caead_open(&c->krx, nc, c->rx + off, 5, b, b, bl, b + bl)) {
                    n->bad_tag++; bad_input(n, c, p ? "host" : "a link from", "a frame that does not open (changed on the way, repeated or dropped)"); break;
                }
                c->seq_rx++;
            }
            if (p) station_frame(n, p, c->rx[off + 4], b, bl); else host_frame(n, c, c->rx[off + 4], b, bl);
            off += 4 + fl;
            if (c->state == CONN_FREE) return;
            tl = c->keyed ? CAUTH_TAG : 0;   // keyed from the frame after AUTH_OK on
        }
        if (off) { memmove(c->rx, c->rx + off, c->rxn - off); c->rxn -= off; }
        if (!more) break;
    }
}
// Protocol 4 on the host's or station's own UDP socket: the token finds the link, its key opens the packet, the window refuses repeats. A sealed
// datagram from a new endpoint moves the link there (a NAT that changed its mapping), since nobody without the key can make one
static void udp_read4(coop_node *n, int host, uint8_t *b, size_t k, int cut, uint32_t ip, uint16_t port) {
    if (k < MP_UDP_HDR4 + CAUTH_TAG || cut) { n->udp_junk++; return; }
    int type = b[4]; uint64_t token = get64(b + 8);
    conn *c = NULL; peer *up = NULL; size_t blen;
    if (host) {
        for (int j = 0; j < HOST_CONNS && !c; j++) {
            conn *o = &n->hc[j];
            if (o->state == CONN_READY && o->node > 0 && o->token == token && !o->closing && o->keyed && o->proto == MP_PROTO_INET) c = o;
        }
    } else if ((up = cmp_up(n)) && n->token && token == n->token && up->c.state == CONN_READY && up->c.keyed && up->c.proto == MP_PROTO_INET) c = &up->c;
    if (!c) { n->udp_junk++; return; }
    if (!udp_open4(n, c, b, k, &blen)) return;
    const uint8_t *body = b + MP_UDP_HDR4;
    if (host) {
        if (type == U_HELLO) {
            if (!c->udp_port) coop_logf(n, "mp: node %d datagrams over UDP", c->node);
            c->udp_ip = ip; c->udp_port = port;
            send_udp(n, n->husock, c, U_ACK, token, ip, port, 0);
        } else if (type == U_DGRAM) {
            if (c->udp_port && (c->udp_ip != ip || c->udp_port != port)) {
                int64_t now = cplat_now_ms();
                if (now - n->log_roam_at >= LOG_GAP_MS) { char a[16]; ipstr(a, ip); coop_logf(n, "mp: node %d's datagrams now come from %s:%u", c->node, a, port); n->log_roam_at = now; }
                c->udp_ip = ip; c->udp_port = port;
            }
            if (c->udp_port) host_dgram(n, c, body, blen, 1);
        } else n->udp_junk++;
    } else {
        if (ip != up->ip || port != up->udp_port) { n->udp_junk++; return; }   // the host's own endpoint (it does not move)
        if (type == U_ACK && !n->udp_ok) { n->udp_ok = 1; coop_logf(n, "mp: datagrams over UDP"); }
        else if (type == U_DGRAM) station_dgram(n, up, body, blen, 1);
    }
}
static void seen24(conn *c, const uint8_t *b) {   // protocol 2's u24 sequence number (0: an older build, none) for the link's loss
    uint32_t s = b[5] | (uint32_t)b[6] << 8 | (uint32_t)b[7] << 16;
    if (!s) return;
    if (!c->loss.hi) { closs_seen(&c->loss, s); return; }
    int32_t d = (int32_t)((s - (uint32_t)(c->loss.hi & 0xFFFFFF)) << 8) >> 8;   // the step from the highest, within +-2^23
    if ((int64_t)c->loss.hi + d > 0) closs_seen(&c->loss, (uint64_t)((int64_t)c->loss.hi + d));
}
static void udp_read(coop_node *n, int host) {
    uint8_t b[MP_UDP_HDR4 + MP_DG_HDR + COOP_DGRAM_MAX + CAUTH_TAG + 64];   // the I/O thread's own stack
    csock s = host ? n->husock : n->susock;
    for (int i = 0; i < UDP_READS; i++) {
        uint32_t ip; uint16_t port;
        int64_t k = cplat_recvfrom(s, b, sizeof b, &ip, &port);
        if (k == -1 || k == -2) break;
        if (k < 0) { n->udp_junk++; continue; }   // over-long (dropped by the system) or an ICMP report
        if (host && !cmp_src_ok(n, ip)) continue;
        if (k >= 4 && get32(b) == MP_UMAGIC4) { udp_read4(n, host, b, (size_t)k, k == (int64_t)sizeof b, ip, port); continue; }
        if (k < MP_UDP_HDR || k == (int64_t)sizeof b || get32(b) != MP_UMAGIC) { n->udp_junk++; continue; }   // short, over-long (cut) or not ours
        int type = b[4]; uint64_t token = get64(b + 8);
        const uint8_t *body = b + MP_UDP_HDR; size_t blen = (size_t)k - MP_UDP_HDR;
        if (host) {   // protocol 2: only links that speak it, so only from the LAN (their HELLO came from there)
            conn *c = NULL;
            for (int j = 0; j < HOST_CONNS && !c; j++) if (n->hc[j].state == CONN_READY && n->hc[j].node > 0 && n->hc[j].token == token && !n->hc[j].closing && n->hc[j].proto == MP_PROTO) c = &n->hc[j];
            if (!c) { n->udp_junk++; continue; }
            if (type == U_HELLO) {
                if (ip != c->peer_ip) { n->udp_junk++; continue; }   // the endpoint must be the control link's own device
                if (!c->udp_port) coop_logf(n, "mp: node %d datagrams over UDP", c->node);
                c->udp_ip = ip; c->udp_port = port;
                send_udp(n, n->husock, c, U_ACK, token, ip, port, 0);
            } else if (type == U_DGRAM && c->udp_ip == ip && c->udp_port == port) { seen24(c, b); host_dgram(n, c, body, blen, 1); }
            else n->udp_junk++;
        } else {
            peer *up = cmp_up(n);
            if (!up || up->c.proto != MP_PROTO || ip != up->ip || port != up->udp_port || !n->token || token != n->token) { n->udp_junk++; continue; }
            if (type == U_ACK && !n->udp_ok) { n->udp_ok = 1; coop_logf(n, "mp: datagrams over UDP"); }
            else if (type == U_DGRAM) { seen24(&up->c, b); station_dgram(n, up, body, blen, 1); }
        }
    }
    int64_t now = cplat_now_ms();
    static const char *what = "mp: %llu UDP packets ignored so far (not ours, an unknown token or not the proven endpoint)";
    if (n->udp_junk && now - n->log_junk_at >= LOG_GAP_MS) { coop_logf(n, what, (unsigned long long)n->udp_junk); n->log_junk_at = now; }
}
static void peer_free(coop_node *n, peer *p) {
    if (p->c.state != CONN_FREE) { cplat_close(p->c.s); }
    conn_init(n, &p->c, CSOCK_BAD, CONN_FREE);
    cwipe(p->k_auth, sizeof p->k_auth);
    memset(p, 0, sizeof *p);
    p->c.s = CSOCK_BAD; p->c.node = -1; p->c.srtt8 = -1;
}
static void peer_failed(coop_node *n, peer *p) {
    int64_t now = cplat_now_ms();
    if (cmp_up(n) == p && n->lost_since) { p->fails++; p->dead_until = p->next_dial = now + RESUME_RETRY_MS; return; }   // getting back in: again at once
    if (p->src == PEER_DISC && p->nalt > 1) {   // a host on several networks: its next address right away; the back-off counts whole rounds
        char was[16], next[16]; ipstr(was, p->ip);
        p->alti = (p->alti + 1) % p->nalt; p->ip = p->alt[p->alti]; ipstr(next, p->ip);
        if (!p->fails) coop_logf(n, "mp: host %s does not answer at %s: trying %s", p->name, was, next);
        if (p->alti) { p->dead_until = p->next_dial = now; return; }
    }
    p->fails++;
    int64_t back = (int64_t)DIAL_RETRY_MS * p->fails, cap = p->src == PEER_CFG ? 1000 : DIAL_BACKOFF_MS;   // the configured host comes back quickly
    p->dead_until = now + (back > cap ? cap : back);
    if (p->src == PEER_DISC && p->fails == 6) { char t[96]; coop_logf(n, "mp: host %s does not answer", peer_tag(p, t, sizeof t)); }
}
static void disc_sync(coop_node *n) {   // the station's peers follow what DNS-SD (or the app) knows while it browses
    cdisc_entry e[DISC_MAX];
    cplat_lock(&n->dlk); memcpy(e, n->disc.e, sizeof e); cplat_unlock(&n->dlk);
    int present[PEERS] = {0};
    for (int i = 0; i < DISC_MAX; i++) {
        if (!e[i].used || !e[i].ip || !e[i].port || !coop_addr_allowed(COOP_SCOPE_LAN, coop_addr4_class(e[i].ip))) continue;
        int k = -1, fr = -1;
        for (int j = 0; j < PEERS; j++) {   // the same host: its address, or its instance name while a dial tries its other addresses
            peer *q = &n->pr[j];
            if (q->used && q->src != PEER_ROOM && q->port == e[i].port && (q->ip == e[i].ip || (q->src == PEER_DISC && !strcmp(q->name, e[i].name)))) { k = j; break; }
            if (!q->used && fr < 0) fr = j;
        }
        if (k >= 0 && n->pr[k].src == PEER_DISC) {   // new addresses (the host moved networks): from the best one again
            peer *p = &n->pr[k]; int known = 0;
            for (int x = 0; x < p->nalt; x++) known |= p->alt[x] == e[i].ip;
            if (!known) {
                memcpy(p->alt, e[i].addrs, sizeof p->alt); p->nalt = e[i].naddrs; p->alti = 0;
                if (p->c.state == CONN_FREE) p->ip = e[i].ip;
            }
            if (strcmp(p->room, e[i].room) && k != n->upi) {   // another code (the host started again): its link speaks the right protocol next time
                peer_code(p, e[i].room);
                if (p->c.state != CONN_FREE && !p->c.closing) p->c.closing = 1;
                p->compat = 0;
            }
        }
        if (k < 0 && fr >= 0) {
            peer *p = &n->pr[fr]; peer_free(n, p);
            p->used = 1; p->src = PEER_DISC; p->ip = e[i].ip; p->port = e[i].port;
            memcpy(p->alt, e[i].addrs, sizeof p->alt); p->nalt = e[i].naddrs;
            snprintf(p->name, sizeof p->name, "%s", e[i].name);
            peer_code(p, e[i].room);
            if (e[i].has_txt && e[i].proto != MP_PROTO) {   // the TXT says it speaks another protocol: not dialled
                p->compat = -2; char t[96];
                coop_logf(n, "mp: host %s speaks coop protocol %d, this build %d: hidden from scans", peer_tag(p, t, sizeof t), e[i].proto, MP_PROTO);
            }
            k = fr;
        }
        if (k >= 0) present[k] = 1;
    }
    for (int j = 0; j < PEERS; j++) {
        peer *p = &n->pr[j];
        if (p->used && p->src == PEER_DISC && !present[j] && j != n->upi && !p->scan_wait && n->join_peer != j) peer_free(n, p);
    }
}
static void station_timers(coop_node *n, int64_t now) {
    int active = n->cfg.role != COOP_ROLE_HOST && (n->ls == COOP_LS_INITIALIZED || n->ls == COOP_LS_STATION || n->ls == COOP_LS_STATION_CONNECTED);
    if (n->cfg.role == COOP_ROLE_AUTO) {
        if (n->browse && active) disc_sync(n);
        else for (int j = 0; j < PEERS; j++) if (n->pr[j].used && n->pr[j].src == PEER_DISC && j != n->upi) peer_free(n, &n->pr[j]);
    }
    if (n->lost_since && now - n->lost_since >= RESUME_MS) {   // not back within 10 s: lost, as before the resume existed
        peer *up = cmp_up(n);
        n->has_rtok = 0;
        if (up && up->c.state != CONN_FREE) { cplat_close(up->c.s); conn_init(n, &up->c, CSOCK_BAD, CONN_FREE); }
        station_give_up(n, "the host did not take this station back within 10 s");
    }
    for (int j = 0; j < PEERS; j++) {
        peer *p = &n->pr[j]; conn *c = &p->c;
        if (!p->used) continue;
        int up = j == n->upi && n->ls == COOP_LS_STATION_CONNECTED;
        // a link to every host while the game may scan or join; an online room's only while the game looks (one listed from the lobby: only to join)
        int want = active && (up || j == n->join_peer || (!p->listed && (!p->relay || n->browse)));
        if (c->state == CONN_FREE) {
            if (want && p->compat != -2 && now >= p->next_dial && now >= p->dead_until) {
                p->next_dial = now + DIAL_RETRY_MS;
                // getting back in with a code: every other dial goes through the relay (the player may have left this network)
                int via = p->relay || (up && n->lost_since && p->room[0] && n->cfg.relay_ip && n->cfg.auth && (p->fails & 1));
                uint32_t ip = via && !p->relay ? n->cfg.relay_ip : p->ip; uint16_t port = via && !p->relay ? n->cfg.relay_port : p->port;
                csock s = cplat_tcp_connect(ip, port);
                if (s != CSOCK_BAD) { conn_init(n, c, s, CONN_CONNECTING); c->peer_ip = ip; c->peer_port = port; c->relay = via; c->proto = peer_proto(n, p); p->via_relay = via; }
                else peer_failed(n, p);
            }
        } else if (!want && j != n->upi && !c->closing) c->closing = 1;
        else if (c->state == CONN_CONNECTING && now - c->opened > CONNECT_TIMEOUT_MS) { conn_close(n, c, p, "connect timeout"); peer_failed(n, p); }
    }
    peer *up = cmp_up(n);
    if (up && n->ls == COOP_LS_STATION_CONNECTED && !n->lost_since && up->c.state == CONN_READY && !n->cfg.tcp_only && !n->udp_ok && n->token && up->udp_port &&
        n->susock != CSOCK_BAD && now < n->uhello_until && now >= n->next_uhello) {
        n->next_uhello = now + UHELLO_MS;
        send_udp(n, n->susock, &up->c, U_HELLO, n->token, up->ip, up->udp_port, 0);
    }
}
static void link_timers(coop_node *n, conn *c, peer *p, int64_t now) {
    x_tick(n, c, now);   // relay UDP extension and the direct path
    if (c->state == CONN_PARKED) {
        if (now >= c->park_until) {
            coop_logf(n, "mp: node %d did not come back in time: it left", c->node);
            n->resume_fails++;
            cmp_host_drop(n, c);
        }
        return;
    }
    if (c->state == CONN_READY) {
        int64_t quiet = p && cmp_up(n) == p && n->has_rtok ? LOST_MS : LINK_TIMEOUT_MS;   // a station that can resume does not wait 10 s
        // in a session (a game datagram from the host within SESSION_MS) a station pings every PLAY_PING_MS, so its PONGs come back several times a
        // second whatever the game sends, and a second without any frame or datagram is a lost link (a game gives up on a peer after a few seconds:
        // Mario Kart 8 Deluxe at about 4)
        int play = quiet == LOST_MS && n->dg_rx_at && now - n->dg_rx_at < SESSION_MS;
        if (now - c->ping_at >= (play ? PLAY_PING_MS : PING_MS)) { uint8_t t[MP_PING_LEN]; put64(t, (uint64_t)now); cmp_send_frame(n, c, M_PING, t, sizeof t); c->ping_at = now; }
        int64_t heard = c->last_rx;
        if (play) { quiet = LOST_PLAY_MS; if (n->dg_rx_at > heard) heard = n->dg_rx_at; }
        if (now - heard >= quiet) conn_close(n, c, p, quiet == LOST_PLAY_MS ? "nothing for 1 s while playing" : quiet == LOST_MS ? "silent for 2 s" : "silent for 10 s");
        else if (!p && c->relay && c->node <= 0 && !c->accept_pending && now - c->opened >= RELAY_JOIN_MS) conn_close(n, c, NULL, "through the relay 30 s without joining");
    } else if ((c->state == CONN_HELLO || c->state == CONN_AUTH || c->state == CONN_RELAY) &&
               now - c->opened >= (p && cmp_up(n) == p && n->lost_since ? RESUME_DIAL_MS :   // getting back in: a stuck try makes room for the next
                                   c->state == CONN_RELAY ? RELAY_WAIT_MS : c->proto == MP_PROTO_INET || c->relay ? AUTH_HELLO_MS : HELLO_TIMEOUT_MS)) {
        if (!p) { n->bad_input++; }
        conn_close(n, c, p, c->state == CONN_RELAY ? "the relay did not pair this link in time" : "no HELLO / WELCOME in time");
        if (p) peer_failed(n, p);
    } else if (c->state == CONN_CONNECTING && !p && now - c->opened > CONNECT_TIMEOUT_MS) conn_close(n, c, NULL, "connect timeout");   // a host's link to the relay
}

// ---------- host through a relay: the control link that keeps the room open while the game hosts and access lets the internet in ----------
static void rc_close(coop_node *n, const char *why, int quiet) {
    conn *c = &n->rc; int64_t now = cplat_now_ms();
    if (!quiet && n->hosting) {
        if (n->rc_open || now - n->rc_said_at >= LOG_GAP_MS) { coop_logf(n, "mp: the link to the relay closed (%s): dialled again", why); n->rc_said_at = now; }
        n->rc_fails++;
        int64_t back = (int64_t)RELAY_RETRY_MS * n->rc_fails; if (back > 15000) back = 15000;
        if (n->rc_next < now + back) n->rc_next = now + back;
    }
    cplat_close(c->s); conn_init(n, c, CSOCK_BAD, CONN_FREE);
    n->rc_open = 0; n->rc_ping_at = 0;
}
static void rc_msg(coop_node *n, const uint8_t *m) {
    int64_t now = cplat_now_ms();
    if (get32(m) != RLY_MAGIC) { n->bad_input++; n->rc.closing = 2; return; }
    switch (m[4]) {
    case RLY_OK:
        if (!n->rc_open) {
            n->rc_open = 1; n->rc_fails = 0; n->rc_said = 0;
            coop_logf(n, "mp: the relay opened the room: players with the room code reach this host through it");
        }
        break;
    case RLY_VISITOR: {   // a visitor asks for this room: a link of its own to the relay, which pairs the two
        uint32_t id = get32(m + 8), cookie = get32(m + 12);
        if (n->access < COOP_ACCESS_CODE) break;   // the room is closing at the relay
        conn *slot = NULL; int waiting = 0;
        for (int i = 0; i < HOST_CONNS; i++) {
            if (n->hc[i].state == CONN_FREE) { if (!slot) slot = &n->hc[i]; }
            else if (n->hc[i].relay && n->hc[i].node <= 0) waiting++;
        }
        if (!slot || waiting >= RELAY_UNJOINED) {   // a code holder's visitors that never join cannot take every slot: Wi-Fi players and joins keep theirs
            n->rate_drops++;
            if (now - n->log_visit_at >= LOG_GAP_MS) { coop_logf(n, "mp: visitor %u through the relay not answered: %s", id, !slot ? "every link slot is taken" : "too many relay links not in the room yet"); n->log_visit_at = now; }
            break;
        }
        csock s = cplat_tcp_connect(n->cfg.relay_ip, n->cfg.relay_port);
        if (s == CSOCK_BAD) break;
        conn_init(n, slot, s, CONN_CONNECTING);
        slot->peer_ip = n->cfg.relay_ip; slot->peer_port = n->cfg.relay_port; slot->relay = 1; slot->rly_id = id; slot->rly_cookie = cookie;
        break;
    }
    case RLY_ERR:
        if (n->rc_said != m[5]) { coop_logf(n, "mp: the relay refused the room: %s", relay_err(m[5])); n->rc_said = m[5]; }
        n->rc.closing = 2; n->rc_open = 0; n->rc_said_at = now;   // said: the close that follows adds no line
        if (m[5] == RLY_E_TAKEN && n->rc_next < now + 10000) n->rc_next = now + 10000;
        break;
    case RLY_PONG:
        if (n->rc_ping_at) { int64_t s = now - n->rc_ping_at; if (s >= 0 && s < 60000) n->rc_rtt = n->rc_rtt < 0 ? (int32_t)s : n->rc_rtt + (int32_t)((s - n->rc_rtt) / 4); n->rc_ping_at = 0; }
        break;
    default: break;   // RLY_GONE (the relay closes that visitor's link itself)
    }
}
static void rc_io(coop_node *n, csock s, int got) {
    conn *c = &n->rc;
    if (c->state == CONN_FREE || c->s != s) return;
    if (c->state == CONN_CONNECTING) {
        if (cplat_tcp_connected(c->s) != 1) { rc_close(n, "the relay cannot be reached", 0); return; }
        c->state = CONN_READY; c->opened = c->last_rx = cplat_now_ms();
        relay_hello(c, RLY_HOST, n->room_id, 0, 0);
        return;
    }
    for (int round = 0; round < 16 && (got & (CP_IN | CP_ERR)) && !c->closing; round++) {
        if (grow(&c->rx, &c->rxcap, 1024)) { c->closing = 2; break; }
        int64_t k = cplat_recv(c->s, c->rx + c->rxn, 1024 - c->rxn);
        if (k == 0 || k < -1) { c->closing = 3; break; }
        if (k < 0) break;
        c->rxn += (size_t)k; c->last_rx = cplat_now_ms();
        size_t off = 0;
        while (c->rxn - off >= RLY_MSG_LEN && !c->closing) { rc_msg(n, c->rx + off); off += RLY_MSG_LEN; }
        memmove(c->rx, c->rx + off, c->rxn - off); c->rxn -= off;
    }
    if (c->state != CONN_FREE && (got & CP_OUT)) conn_flush(c);
}
static int rc_wanted(coop_node *n) { return n->hosting && n->cfg.relay_ip && n->cfg.auth && n->cfg.room[0] && n->access >= COOP_ACCESS_CODE; }
int cmp_relay_state(coop_node *n) { return !rc_wanted(n) ? 0 : n->rc_open ? 2 : 1; }
static void rc_timers(coop_node *n, int64_t now) {
    conn *c = &n->rc;
    if (!rc_wanted(n)) {   // not hosting, or only this network may join now: the relay forgets the room (players in it stay on their links)
        if (c->state != CONN_FREE && !c->closing) { c->closing = 1; if (n->hosting) coop_logf(n, "mp: the relay room closes: only this network can join now"); }
    } else if (c->state == CONN_FREE) {
        if (now >= n->rc_next) {
            n->rc_next = now + RELAY_RETRY_MS;
            csock s = cplat_tcp_connect(n->cfg.relay_ip, n->cfg.relay_port);
            if (s != CSOCK_BAD) { conn_init(n, c, s, CONN_CONNECTING); c->peer_ip = n->cfg.relay_ip; c->peer_port = n->cfg.relay_port; }
        }
    } else if (c->state == CONN_CONNECTING && now - c->opened > CONNECT_TIMEOUT_MS) rc_close(n, "the relay does not answer", 0);
    else if (c->state == CONN_READY && !c->closing) {
        if (now - c->last_tx >= RELAY_PING_MS) {
            uint8_t m[RLY_MSG_LEN] = {0}; put32(m, RLY_MAGIC); m[4] = RLY_PING; conn_raw(c, m, sizeof m); c->last_tx = now;
            n->rc_ping_at = now;   // a PONG that never came does not stretch the next sample
        }
        if (now - c->last_rx >= RELAY_TIMEOUT_MS) rc_close(n, "the relay went silent", 0);
    }
    if (c->state != CONN_FREE && c->closing) {
        if (c->closing == 1 && !c->close_by) c->close_by = now + CLOSE_FLUSH_MS;
        if (c->closing >= 2 || !c->txn || now >= c->close_by) rc_close(n, c->closing == 3 ? "closed by the relay" : "an error", c->closing == 1);
    }
}

static void timers(coop_node *n) {
    int64_t now = cplat_now_ms();
    if (!n->profile_said && (n->cfg.scope == COOP_SCOPE_LAN || n->cfg.scope == COOP_SCOPE_INTERNET) &&
        ((n->hosting && !n->cfg.bind_loopback) || n->browse || n->cfg.role == COOP_ROLE_JOIN)) {
        n->profile_said = 1;   // once per Initialize: a Public network keeps other devices out, silently. Only the LAN ones count (not a phone's USB link
        caddr mine[16]; int nm = cplat_local_addrs(mine, 16, 1), lan = 0, pub = 0; char pubs[64] = "", oks[64] = "";   // beside the Wi-Fi, say)
        for (int i = 0; i < nm; i++) {
            int cls = coop_addr4_class(mine[i].ip); char a[16]; ipstr(a, mine[i].ip);
            if (cls != COOP_ADDR_PRIVATE && cls != COOP_ADDR_LINKLOCAL) continue;
            char *to = mine[i].is_public ? pubs : oks; size_t l = strlen(to);
            if (l + 17 < sizeof pubs) snprintf(to + l, sizeof pubs - l, "%s%s", l ? ", " : "", a);
            lan++; pub += mine[i].is_public;
        }
        if (lan && pub == lan)
            coop_logf(n, "mp: this PC's network is set to Public: Windows Firewall keeps other devices out (visitors cannot reach a host here, DNS-SD answers may not "
                         "arrive). Make it Private: Settings, Network & internet, your connection, Network profile type: Private");
        else if (pub) coop_logf(n, "mp: %s is on a Public network (Windows Firewall keeps visitors out there); visitors reach this PC at %s", pubs, oks);
    }
    if (n->cfg.role != COOP_ROLE_HOST) station_timers(n, now);
    if (n->hosting) cmp_host_accepts(n);
    rc_timers(n, now);
    for (int i = 0; i < HOST_CONNS; i++) if (n->hc[i].state != CONN_FREE) link_timers(n, &n->hc[i], NULL, now);
    for (int j = 0; j < PEERS; j++) if (n->pr[j].used) link_timers(n, &n->pr[j].c, &n->pr[j], now);
}
static void conn_io(coop_node *n, conn *c, peer *p, csock s, int got) {
    if (c->state == CONN_FREE || c->state == CONN_PARKED || c->s != s) return;   // closed or replaced since the poll set was made
    if (c->state == CONN_CONNECTING) {
        if (cplat_tcp_connected(c->s) != 1) { cplat_close(c->s); conn_init(n, c, CSOCK_BAD, CONN_FREE); if (p) peer_failed(n, p); return; }
        c->opened = c->last_rx = cplat_now_ms();
        if (!p) { c->state = CONN_HELLO; c->x_rflag = c->x_rpend = x_enabled(n); relay_hello(c, RLY_ATTACH, n->room_id, c->rly_id, c->rly_cookie); return; }   // the host's link for one visitor
        if (c->relay) { c->state = CONN_RELAY; c->x_rflag = x_enabled(n); relay_hello(c, RLY_JOIN, p->room_id, 0, 0); return; }   // HELLO once the relay pairs it
        station_hello(n, p, c);
        return;
    }
    if (got & (CP_IN | CP_ERR)) conn_read(n, c, p);
    if (c->state != CONN_FREE && (got & CP_OUT)) conn_flush(c);
}
static void close_due(coop_node *n, conn *c, peer *p, int64_t now) {
    if (c->state == CONN_FREE || c->state == CONN_PARKED || !c->closing) return;
    if (c->closing == 1 && !c->close_by) c->close_by = now + CLOSE_FLUSH_MS;
    if (c->closing >= 2 || !c->txn || now >= c->close_by) {
        int early = p && c->relay && c->state != CONN_READY && cmp_up(n) != p;   // the relay closed a try before the room took it: the normal pause, not 500 ms
        conn_close(n, c, p, c->closing == 3 ? "closed" : c->closing == 2 ? "error" : "done");
        if (early) peer_failed(n, p);
    }
}
enum { PK_LISTEN = 1, PK_HUDP, PK_SUDP, PK_DISC, PK_HC, PK_PEER, PK_RELAY, PK_XRLY };   // PK_XRLY: relay UDP extension and the direct path
static void io_main(void *arg) {
    coop_node *n = arg;
    enum { NF = 6 + HOST_CONNS + PEERS };   // 6: relay UDP extension (x_rsock)
    cpollfd f[NF]; int kind[NF], idx[NF];
    cnode_lock(n);
    for (;;) {
        int k = 0, stopping = n->io_stop, pending = 0;
        int64_t now = cplat_now_ms();
        if (stopping && !n->stop_until) n->stop_until = now + FLUSH_ON_STOP_MS;
#define ADD(K, I, S, W) do { f[k].s = (S); f[k].want = (W); kind[k] = (K); idx[k] = (I); k++; } while (0)
        if (!stopping) {
            if (n->lsock != CSOCK_BAD) ADD(PK_LISTEN, 0, n->lsock, CP_IN);
            if (n->husock != CSOCK_BAD) ADD(PK_HUDP, 0, n->husock, CP_IN);
            if (n->susock != CSOCK_BAD) ADD(PK_SUDP, 0, n->susock, CP_IN);
            csock d = cdisc_fd(n); if (d != CSOCK_BAD) ADD(PK_DISC, 0, d, CP_IN);
            if (n->x_rsock != CSOCK_BAD) ADD(PK_XRLY, 0, n->x_rsock, CP_IN);   // relay UDP extension
        }
        for (int i = 0; i < HOST_CONNS; i++) {
            conn *c = &n->hc[i];
            if (c->state == CONN_FREE || c->state == CONN_PARKED || (stopping && !c->txn)) continue;
            ADD(PK_HC, i, c->s, (stopping ? 0 : CP_IN) | (c->state == CONN_CONNECTING || c->txn ? CP_OUT : 0)); pending |= c->txn != 0;
        }
        for (int i = 0; i < PEERS; i++) {
            conn *c = &n->pr[i].c;
            if (!n->pr[i].used || c->state == CONN_FREE || (stopping && !c->txn)) continue;
            ADD(PK_PEER, i, c->s, (stopping ? 0 : CP_IN) | (c->state == CONN_CONNECTING || c->txn ? CP_OUT : 0)); pending |= c->txn != 0;
        }
        if (n->rc.state != CONN_FREE && !stopping) ADD(PK_RELAY, 0, n->rc.s, CP_IN | (n->rc.state == CONN_CONNECTING || n->rc.txn ? CP_OUT : 0));
#undef ADD
        if (stopping && (!pending || now >= n->stop_until)) break;   // Finalize: queued goodbyes (KICK, LEAVE) had their moment
        cnode_unlock(n);
        cplat_poll(f, k, IO_TICK_MS);
        cnode_lock(n);
        for (int i = 0; i < k; i++) {
            if (!f[i].got) continue;
            switch (kind[i]) {
            case PK_LISTEN: if (f[i].s == n->lsock) host_accept(n); break;
            case PK_HUDP: if (f[i].s == n->husock) udp_read(n, 1); break;
            case PK_SUDP: if (f[i].s == n->susock) udp_read(n, 0); break;
            case PK_DISC: if (f[i].s == cdisc_fd(n)) cdisc_process(n); break;
            case PK_HC: conn_io(n, &n->hc[idx[i]], NULL, f[i].s, f[i].got); break;
            case PK_PEER: if (n->pr[idx[i]].used) conn_io(n, &n->pr[idx[i]].c, &n->pr[idx[i]], f[i].s, f[i].got); break;
            case PK_RELAY: rc_io(n, f[i].s, f[i].got); break;
            case PK_XRLY: if (f[i].s == n->x_rsock) x_read(n); break;   // relay UDP extension
            }
        }
        for (int i = 0; i < n->nzap; i++) cplat_close(n->zap[i]);   // sockets a game thread let go while the poll had them
        n->nzap = 0;
        if (stopping) continue;
        now = cplat_now_ms();
        for (int i = 0; i < HOST_CONNS; i++) close_due(n, &n->hc[i], NULL, now);
        for (int i = 0; i < PEERS; i++) if (n->pr[i].used) close_due(n, &n->pr[i].c, &n->pr[i], now);
        timers(n);
        cdisc_tick(n);
        if (n->notify) { cnode_unlock(n); cnode_lock(n); }   // state callbacks owed by what the links did
    }
    cdisc_stop(n);
    cnode_unlock(n);
}

int cmp_start(coop_node *n) {
    n->io_stop = 0; n->stop_until = 0; n->udp_ok = 0; n->token = 0; n->upi = -1; n->nzap = 0; n->browse = 0; n->scan_logged = -1; n->profile_said = 0;
    n->scan_busy = n->join_wait = n->join_done = 0; n->join_peer = -1; n->has_rtok = 0; n->lost_since = 0;
    n->hosting = 0; n->lsock = n->husock = n->susock = CSOCK_BAD; n->bound_port = n->udp_port = 0;
    n->x_rsock = CSOCK_BAD;   // relay UDP extension
    memset(&n->accepts, 0, sizeof n->accepts); memset(n->kicked, 0, sizeof n->kicked);
    n->disc.adv_want = n->disc.browse_want = 0;
    for (int i = 0; i < HOST_CONNS; i++) conn_init(n, &n->hc[i], CSOCK_BAD, CONN_FREE);
    // online rooms the app gave before the game used local wireless stay (coop_rooms_set); every other host is found again
    for (int i = 0; i < PEERS; i++) { if (n->pr[i].used && n->pr[i].src == PEER_ROOM) { conn_init(n, &n->pr[i].c, CSOCK_BAD, CONN_FREE); n->pr[i].next_dial = n->pr[i].dead_until = 0; } else peer_free(n, &n->pr[i]); }
    conn_init(n, &n->rc, CSOCK_BAD, CONN_FREE); n->rc_open = 0; n->rc_next = 0; n->rc_fails = 0; n->rc_said = 0; n->rc_rtt = -1; n->rc_ping_at = 0;
    char a[16]; ipstr(a, n->cfg.addr);
    if (n->cfg.role == COOP_ROLE_JOIN) { cmp_peer_cfg(n); coop_logf(n, "mp: joining %s:%u%s", a, n->cfg.port, n->pr[0].room[0] ? " with the room code" : ""); }
    else if (n->cfg.role == COOP_ROLE_HOST) coop_logf(n, "mp: hosts on 127.0.0.1:%u while the game hosts", n->cfg.port);
    else coop_logf(n, "mp: auto: hosts on %s (port %u) while the game hosts%s%s", n->cfg.auth ? "every interface, the room code for the internet" : "the LAN",
                   n->cfg.port, n->cfg.relay_ip ? ", its room opens at the relay too" : "",
                   n->cfg.discovery ? ", finds LAN hosts with DNS-SD while it scans" : "; DNS-SD off (DM_COOP_DISCOVERY=0)");
    if (cplat_thread_start(&n->io, io_main, n)) return -1;
    n->io_on = 1;
    return 0;
}
void cmp_stop(coop_node *n) {
    cnode_lock(n);
    if (!n->io_on) { cnode_unlock(n); return; }
    n->io_stop = 1;
    cnode_unlock(n);
    cplat_thread_join(n->io);
    cnode_lock(n);
    for (int i = 0; i < HOST_CONNS; i++) { cplat_close(n->hc[i].s); conn_init(n, &n->hc[i], CSOCK_BAD, CONN_FREE); }
    for (int i = 0; i < PEERS; i++) { if (n->pr[i].used && n->pr[i].src == PEER_ROOM) { cplat_close(n->pr[i].c.s); conn_init(n, &n->pr[i].c, CSOCK_BAD, CONN_FREE); } else peer_free(n, &n->pr[i]); }
    cplat_close(n->rc.s); conn_init(n, &n->rc, CSOCK_BAD, CONN_FREE); n->rc_open = 0;
    for (int i = 0; i < n->nzap; i++) cplat_close(n->zap[i]);
    n->nzap = 0;
    cplat_close(n->lsock); cplat_close(n->husock); cplat_close(n->susock); n->lsock = n->husock = n->susock = CSOCK_BAD;
    cplat_close(n->x_rsock); n->x_rsock = CSOCK_BAD;   // relay UDP extension
    n->io_on = 0; n->hosting = 0; n->bound_port = n->udp_port = 0; n->udp_ok = 0; n->token = 0; n->upi = -1;
    cwipe(n->rtok, sizeof n->rtok); n->has_rtok = 0; n->lost_since = 0;
    cnode_unlock(n);
}

// ---------- goodbyes out before a kill (coop.h coop_flush) ----------
static int tx_waiting(const conn *c) { return c->state != CONN_FREE && c->state != CONN_PARKED && c->s != CSOCK_BAD && c->txn > 0 && c->closing != 2 && c->closing != 3; }
int coop_flush(coop_node *n, int ms) {
    if (!n) return 1;
    int64_t end = cplat_now_ms() + ms;
    for (;;) {
        int busy = 0;
        cnode_lock(n);
        for (int i = 0; i < HOST_CONNS; i++) busy |= tx_waiting(&n->hc[i]);
        for (int i = 0; i < PEERS; i++) busy |= n->pr[i].used && tx_waiting(&n->pr[i].c);
        cnode_unlock(n);
        if (!busy) return 1;
        if (cplat_now_ms() >= end) return 0;
        cplat_sleep_ns(5 * 1000000LL);
    }
}

// ---------- online rooms (coop.h coop_rooms_set) ----------
int coop_rooms_set(coop_node *n, const coop_room *rooms, int count) {
    if (!n) return -1;
    cnode_lock(n);
    if (!n->cfg.auth || n->cfg.role != COOP_ROLE_AUTO) { cnode_unlock(n); return -2; }
    int keep[PEERS] = {0}, k = 0, was = 0;
    for (int j = 0; j < PEERS; j++) was += n->pr[j].used && n->pr[j].src == PEER_ROOM;
    for (int i = 0; i < count && k < ROOMS_MAX; i++) {
        const coop_room *r = &rooms[i]; char norm[COOP_ROOM_LEN + 1];
        if (!coop_room_normalize(r->code, norm) || !r->relay_port || coop_addr4_class(r->relay_ip) == COOP_ADDR_INVALID) continue;
        peer *p = NULL;
        for (int j = 0; j < PEERS && !p; j++)
            if (n->pr[j].used && n->pr[j].src == PEER_ROOM && n->pr[j].ip == r->relay_ip && n->pr[j].port == r->relay_port && !strcmp(n->pr[j].room, norm)) p = &n->pr[j];
        if (p && keep[p - n->pr]) continue;   // listed twice
        if (!p) {
            for (int j = 0; j < PEERS && !p; j++) if (!n->pr[j].used) p = &n->pr[j];
            if (!p) break;   // every peer slot is taken (LAN hosts first)
            peer_free(n, p);
            p->used = 1; p->src = PEER_ROOM; p->ip = r->relay_ip; p->port = r->relay_port; p->relay = 1;
            peer_code(p, norm);
        }
        snprintf(p->name, sizeof p->name, "online room %d", i + 1);   // logs: never the code
        if ((int)(p - n->pr) == n->upi) { keep[p - n->pr] = 1; k++; continue; }   // the room this station is in keeps what it had
        if (r->host_key) { memcpy(p->pin, r->host_key, CAUTH_DH); p->has_pin = 1; }   // a key once listed stays for this peer: never dropped by a later list
        p->listed = 0;
        if (r->info) {
            uint8_t *info = n->scratch; char why[96];
            memcpy(info, r->info, LDN_NETINFO);
            if (cldn_info_sane(info, why, sizeof why)) { memcpy(p->scan_info, info, LDN_NETINFO); p->listed = 1; }
            else { n->bad_input++; coop_logf(n, "online: room %d's NetworkInfo from the lobby is not one the game may read (%s): found only by dialling", i + 1, why); }
        }
        keep[p - n->pr] = 1; k++;
    }
    for (int j = 0; j < PEERS; j++) {
        peer *p = &n->pr[j];
        if (p->used && p->src == PEER_ROOM && !keep[j] && j != n->upi && j != n->join_peer && !p->scan_wait) {
            if (p->c.state != CONN_FREE) { zap(n, p->c.s); p->c.s = CSOCK_BAD; }   // the app's thread: the I/O thread may be polling it
            peer_free(n, p);
        }
    }
    if (k != was) coop_logf(n, "online: %d online room(s) from the app (were %d)", k, was);
    cnode_unlock(n);
    return k;
}

// ---------- the room's links for the app ----------
static const char *route_name(coop_node *n, const conn *c) {
    (void)n;
    if (c->relay) return d_ready(c, cplat_now_ms()) ? "direct" : "relay";
    return lan_addr(c->peer_ip) ? "lan" : "direct";
}
static int ms_of(int32_t srtt8) { return srtt8 < 0 ? -1 : (srtt8 + 4) / 8; }
void cmp_node_stats(coop_node *n, clink_stat st[LDN_NODES]) {
    int64_t now = cplat_now_ms();
    memset(st, 0, sizeof(clink_stat) * LDN_NODES);
    if (n->ls == COOP_LS_AP_CREATED) {
        st[0] = (clink_stat){1, 0, 0, "self", (now - n->net_at) / 1000, 1, {0}, 0}; memcpy(st[0].uid, n->cfg.uid, 16);
        for (int i = 0; i < HOST_CONNS; i++) {
            conn *c = &n->hc[i];
            if ((c->state != CONN_READY && c->state != CONN_PARKED) || c->node <= 0 || c->node >= LDN_NODES) continue;
            clink_stat *s = &st[c->node];
            s->has = 1; s->ms = ms_of(c->srtt8); s->loss = closs_permille(&c->loss); s->route = route_name(n, c);
            s->joined_s = c->joined_at ? (now - c->joined_at) / 1000 : 0; s->has_uid = 1; memcpy(s->uid, c->uid, 16);
            // dropped, not left: parked (silent since its last word), or still linked but quiet as long as a station takes to call itself lost
            s->lost_ms = c->state == CONN_PARKED ? now - (c->park_until - RESUME_MS) : now - c->last_rx >= LOST_MS ? now - c->last_rx : 0;
        }
    } else if (n->ls == COOP_LS_STATION_CONNECTED && n->self > 0 && n->self < LDN_NODES) {
        peer *up = cmp_up(n);
        if (!up) return;
        const conn *c = &up->c;
        clink_stat l = {1, ms_of(c->srtt8), closs_permille(&c->loss), c->state == CONN_FREE ? (up->via_relay ? "relay" : "lan") : route_name(n, c), -1, 0, {0},
                        n->lost_since ? now - n->lost_since : 0};
        st[0] = l;
        l.joined_s = (now - n->joined_at) / 1000; l.has_uid = 1; memcpy(l.uid, n->cfg.uid, 16);
        st[n->self] = l;
    }
}

void coop_get_stats(coop_node *n, coop_stats *s) {
    memset(s, 0, sizeof *s);
    cnode_lock(n);
    int64_t now = cplat_now_ms();
    for (int i = 0; i < HOST_CONNS; i++) if (n->hc[i].state == CONN_READY) {
        conn *c = &n->hc[i];
        s->links++; s->udp_links += c->node > 0 && c->udp_port; s->direct += d_ready(c, now); s->encrypted += c->keyed;
    }
    for (int i = 0; i < PEERS; i++) if (n->pr[i].used && n->pr[i].c.state == CONN_READY) {
        conn *c = &n->pr[i].c;
        s->links++; s->udp_links += i == n->upi && n->udp_ok; s->direct += d_ready(c, now); s->encrypted += c->keyed;
    }
    s->udp_tx = n->st_udp_tx; s->udp_rx = n->st_udp_rx; s->tcp_tx = n->st_tcp_tx; s->tcp_rx = n->st_tcp_rx;
    s->refused_src = n->refused_src; s->refused_join = n->refused_join; s->bad_input = n->bad_input + n->udp_junk; s->rate_drops = n->rate_drops;
    s->auth_ok = n->auth_ok; s->auth_fail = n->auth_fail; s->bad_tag = n->bad_tag; s->replays = n->replays; s->relay_up = n->rc_open;
    s->resumes = n->resumes; s->resume_fails = n->resume_fails;
    cplat_lock(&n->dlk);
    for (int i = 0; i < DISC_MAX; i++) s->discovered += n->disc.e[i].used;
    s->bad_input += n->disc.bad;
    cplat_unlock(&n->dlk);
    s->advertising = n->disc.adv_on;
    cnode_unlock(n);
}
