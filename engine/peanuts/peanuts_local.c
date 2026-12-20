// Peanuts Local and Peanuts Online: the room's state up to the app, the host's kick, the rooms the app found, who can join, the block list and the
// online rooms (peanuts_local.h). Read from the co-op node of hle_coop.c; nothing here runs without one.
#include "peanuts_local.h"
#include "hle_coop.h"
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#if NX_COOP_VENDOR
#include "coop_int.h"   // the node's state and NetworkInfo, read without the public call's side effect (snap)

// One line and its '\n' at out + at when they fit with the final NUL; else nothing, now or later (it returns cap): a reader never sees half a line or a gap
static size_t add_line(char *out, size_t cap, size_t at, const char *line) {
    size_t k = strlen(line);
    if (at >= cap || at + k + 2 > cap) return cap;
    memcpy(out + at, line, k); out[at + k] = '\n'; out[at + k + 1] = 0;
    return at + k + 1;
}

// A NodeInfo userName (n bytes, at most 32) as one field of a line: to the first NUL, a control character (the line's own tab and newline among them) as a
// space, a byte that does not start a well-formed UTF-8 sequence as '?', and a sequence the end of the field cut off dropped. Never longer than the input
static size_t clean_name(char *out, const uint8_t *in, size_t n) {
    size_t len = 0, k = 0, o = 0;
    while (len < n && in[len]) len++;
    while (k < len) {
        uint8_t c = in[k];
        if (c < 0x80) { out[o++] = c < 0x20 || c == 0x7F ? ' ' : (char)c; k++; continue; }
        // the sequence's length and the range of its second byte (RFC 3629: no overlong forms, no surrogates, nothing past U+10FFFF)
        size_t need = c >= 0xC2 && c <= 0xDF ? 2 : c >= 0xE0 && c <= 0xEF ? 3 : c >= 0xF0 && c <= 0xF4 ? 4 : 0;
        uint8_t lo = c == 0xE0 ? 0xA0 : c == 0xF0 ? 0x90 : 0x80, hi = c == 0xED ? 0x9F : c == 0xF4 ? 0x8F : 0xBF;
        size_t got = need ? 1 : 0;
        while (got && got < need && k + got < len && in[k + got] >= (got == 1 ? lo : 0x80) && in[k + got] <= (got == 1 ? hi : 0xBF)) got++;
        if (need && got == need) { memcpy(out + o, in + k, need); o += need; k += need; }
        else if (need && k + got == len) break;   // cut off by the end of the field
        else { out[o++] = '?'; k++; }
    }
    out[o] = 0;
    return o;
}

// Base64 (RFC 4648, the standard alphabet with padding) for the NetworkInfo the lobby carries
static const char B64[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
static size_t b64_enc(const uint8_t *in, size_t n, char *out, size_t cap) {   // the length, 0 when it does not fit (with its NUL)
    size_t need = (n + 2) / 3 * 4;
    if (need + 1 > cap) { if (cap) out[0] = 0; return 0; }
    size_t o = 0;
    for (size_t i = 0; i < n; i += 3) {
        uint32_t v = (uint32_t)in[i] << 16 | (i + 1 < n ? (uint32_t)in[i + 1] << 8 : 0) | (i + 2 < n ? in[i + 2] : 0);
        out[o++] = B64[v >> 18 & 63]; out[o++] = B64[v >> 12 & 63];
        out[o++] = i + 1 < n ? B64[v >> 6 & 63] : '='; out[o++] = i + 2 < n ? B64[v & 63] : '=';
    }
    out[o] = 0;
    return o;
}
static int b64_val(char c) { const char *p = c ? strchr(B64, c) : NULL; return p ? (int)(p - B64) : -1; }
static int b64_dec(const char *in, size_t n, uint8_t *out, size_t want) {   // exactly want bytes from n characters (padding as it must be), else -1
    if (n != (want + 2) / 3 * 4) return -1;
    size_t o = 0;
    for (size_t i = 0; i < n; i += 4) {
        int v[4];
        for (int j = 0; j < 4; j++) v[j] = in[i + j] == '=' && i + 4 == n && j >= 2 ? -2 : b64_val(in[i + j]);
        if (v[0] < 0 || v[1] < 0 || v[2] == -1 || v[3] == -1 || (v[2] == -2 && v[3] != -2)) return -1;
        uint32_t x = (uint32_t)v[0] << 18 | (uint32_t)v[1] << 12 | (uint32_t)(v[2] < 0 ? 0 : v[2]) << 6 | (uint32_t)(v[3] < 0 ? 0 : v[3]);
        uint8_t b[3] = {(uint8_t)(x >> 16), (uint8_t)(x >> 8), (uint8_t)x}; int k = v[2] < 0 ? 1 : v[3] < 0 ? 2 : 3;
        for (int j = 0; j < k; j++) { if (o >= want) return -1; out[o++] = b[j]; }
    }
    return o == want ? 0 : -1;
}

// What the room is now, read in one go under the node's lock: its LDN state, disconnect reason, own node and NetworkInfo (when there is a network), and
// the links' stats. Not through coop_ldn_network_info: that call also marks the NetworkInfo as read by the game, and on the host the mark releases a joining
// station's ACCEPT, which the module holds until the host's game has read a NetworkInfo listing the station (coop_mpnet.c, the JOIN case: "KTGL knows
// senders only from its member table", and the station sends its first datagram as soon as Connect returns). An app that polls the room would let that
// ACCEPT go before the game knows the new node, and the module would log "the game read the NetworkInfo" for a read the game never made
typedef struct {
    int ls, reason, self, have, browse, auth, access, relay, relay_ms, lost_ms, has_key;
    char code[COOP_ROOM_LEN + 1];
    uint8_t key[CAUTH_DH];
    uint8_t info[LDN_NETINFO];
    clink_stat st[LDN_NODES];
} room_snap;
static void snap(coop_node *n, room_snap *s) {
    cnode_lock(n);
    s->ls = n->ls; s->reason = n->reason; s->self = n->self; s->browse = n->browse;
    s->have = (n->ls == COOP_LS_AP_CREATED || n->ls == COOP_LS_STATION_CONNECTED) && n->have_info;
    if (s->have) memcpy(s->info, n->info, LDN_NETINFO);
    s->auth = n->cfg.auth; s->access = n->access; s->relay = cmp_relay_state(n); s->relay_ms = n->rc_open ? n->rc_rtt : -1;
    snprintf(s->code, sizeof s->code, "%s", n->cfg.auth && n->cfg.role == COOP_ROLE_AUTO ? n->cfg.room : "");
    s->has_key = s->code[0] && cmp_host_key(n, s->key);
    s->lost_ms = n->lost_since ? (int)(cplat_now_ms() - n->lost_since) : 0;
    cmp_node_stats(n, s->st);
    cnode_unlock(n);
}
static const uint8_t *node_at(const room_snap *s, int i) { return s->info + 0x68 + 0x40 * i; }   // NodeInfo i: u32 Ipv4 (host order), MAC, NodeId, IsConnected (+0xB), UserName (+0xC)

static size_t local_room(coop_node *n, char *out, size_t cap) {
    if (!cap) return 0;
    out[0] = 0;
    if (!n) return 0;
    room_snap s; snap(n, &s);   // about 1.6 KiB: the JNI's and the tests' threads, never a game thread
    int station = s.ls == COOP_LS_STATION || s.ls == COOP_LS_STATION_CONNECTED || (s.ls != COOP_LS_AP && s.ls != COOP_LS_AP_CREATED && coop_role(n) == COOP_ROLE_JOIN);
    const char *phase = s.have ? (s.ls == COOP_LS_AP_CREATED ? "open" : "joined") : s.reason != COOP_DR_NONE ? "left" : "none";
    int max = 0, count = 0;
    for (int i = 0; s.have && i < LDN_NODES; i++) count += node_at(&s, i)[0xB] != 0;
    if (s.have) max = s.info[0x66] > LDN_NODES ? LDN_NODES : s.info[0x66];
    char line[192]; size_t at = add_line(out, cap, 0, "v=2");
    snprintf(line, sizeof line, "role=%s", station ? "station" : "host"); at = add_line(out, cap, at, line);
    snprintf(line, sizeof line, "phase=%s", phase); at = add_line(out, cap, at, line);
    if (!s.have && s.reason != COOP_DR_NONE) { snprintf(line, sizeof line, "reason=%d", s.reason); at = add_line(out, cap, at, line); }
    // an auto node's game looks for rooms: from its first OpenStation or Scan to OpenAccessPoint or Finalize (coop_ldn.c browse), between its scans too
    // (Mario Kart 8 Deluxe closes the station after each Scan), so the app hands it the rooms it found (local_hosts) the whole time
    if (s.browse && s.ls != COOP_LS_STATION_CONNECTED) at = add_line(out, cap, at, "looking=1");
    snprintf(line, sizeof line, "port=%u", (unsigned)coop_port(n)); at = add_line(out, cap, at, line);
    snprintf(line, sizeof line, "max=%d", max); at = add_line(out, cap, at, line);
    snprintf(line, sizeof line, "count=%d", count); at = add_line(out, cap, at, line);
    snprintf(line, sizeof line, "self=%d", s.have ? s.self : -1); at = add_line(out, cap, at, line);
    if (!station) {   // the host's online room: its code, who may join, the room at the relay
        if (s.code[0]) { snprintf(line, sizeof line, "code=%s", s.code); at = add_line(out, cap, at, line); }
        snprintf(line, sizeof line, "access=%s", s.access == COOP_ACCESS_PUBLIC ? "public" : s.access == COOP_ACCESS_CODE ? "code" : "lan"); at = add_line(out, cap, at, line);
        snprintf(line, sizeof line, "relay=%s", s.relay == 2 ? "up" : s.relay == 1 ? "down" : "off"); at = add_line(out, cap, at, line);
        if (s.relay == 2 && s.relay_ms >= 0) { snprintf(line, sizeof line, "relay_ms=%d", s.relay_ms); at = add_line(out, cap, at, line); }
        if (s.has_key) {
            int o = snprintf(line, sizeof line, "host_key=");
            for (int i = 0; i < CAUTH_DH; i++) o += snprintf(line + o, sizeof line - (size_t)o, "%02x", s.key[i]);
            at = add_line(out, cap, at, line);
        }
    }
    if (s.have && s.info[0x50 + 0x12] == 1) at = add_line(out, cap, at, "closed=1");   // StationAcceptPolicy 1: the game takes no joins
    if (station && s.have && s.self > 0 && s.self < LDN_NODES && s.st[s.self].has) {
        const clink_stat *l = &s.st[s.self];
        snprintf(line, sizeof line, "link=%d\t%d\t%s\t%d", l->ms, l->loss, l->route, s.lost_ms); at = add_line(out, cap, at, line);
    }
    for (int i = 0; s.have && i < LDN_NODES; i++) {
        const uint8_t *nd = node_at(&s, i);
        if (!nd[0xB]) continue;
        uint32_t a = get32(nd);
        char name[33], uid[33] = "-";
        clean_name(name, nd + 0xC, 32);
        const clink_stat *l = &s.st[i];
        if (l->has && l->has_uid) snprintf(uid, sizeof uid, "%016llx%016llx", (unsigned long long)get64(l->uid), (unsigned long long)get64(l->uid + 8));
        if (l->has) snprintf(line, sizeof line, "node=%d\t%u.%u.%u.%u\t%s\t%s\t%d\t%d\t%s\t%lld\t%lld", i, a >> 24, a >> 16 & 0xFF, a >> 8 & 0xFF, a & 0xFF, name, uid,
                             l->ms, l->loss, l->route, (long long)l->joined_s, (long long)l->lost_ms);
        else snprintf(line, sizeof line, "node=%d\t%u.%u.%u.%u\t%s\t-\t-1\t-1\t-\t-1\t-1", i, a >> 24, a >> 16 & 0xFF, a >> 8 & 0xFF, a & 0xFF, name);
        at = add_line(out, cap, at, line);
    }
    return strlen(out);
}

static int local_kick(coop_node *n, int node) {
    if (!n) return (int)COOP_LDN_DEVICE_DISABLED;
    if (node < 1 || node >= LDN_NODES) return (int)COOP_LDN_INVALID_ARGUMENT;
    uint32_t ip = 0; int r = 0;
    cnode_lock(n);
    if (n->ls != COOP_LS_AP_CREATED || !n->have_info) r = (int)COOP_LDN_INVALID_STATE;
    else if (!n->info[0x68 + 0x40 * node + 0xB]) r = (int)COOP_LDN_INVALID_ARGUMENT;
    else ip = get32(n->info + 0x68 + 0x40 * node);
    cnode_unlock(n);
    return r ? r : (int)coop_ldn_reject(n, ip);   // an address the station had a moment ago: the module finds its link by it, or does nothing
}

// "<name>\t<a.b.c.d>\t<port>[\t<room code>]" lines into the module's host set (coop_disc_set_ex); a line that does not fit is left out
// The player stops the game: the app then kills the process, and a killed process tells nobody (the guests saw only a lost link, the host a station it keeps
// 10 s for a resume). The game's own calls, as if it ended its network itself: the host's stations hear it ended (KICK, destroyed), a station says it leaves
static int local_end(coop_node *n) {
    int s = n ? coop_ldn_state(n) : COOP_LS_NONE, told = 0;
    if (s == COOP_LS_AP_CREATED) told = coop_ldn_destroy_network(n) == 0;
    else if (s == COOP_LS_STATION_CONNECTED) told = coop_ldn_disconnect(n) == 0;
    if (told) coop_flush(n, 600);   // the KICKs or the LEAVE in the kernel before the kill: over a 300 ms relay link a fixed short wait was not enough
    return told;
}

static int local_hosts(coop_node *n, const char *spec) {
    if (!n) return -1;
    enum { MAX = 16 };
    char name[MAX][64], code[MAX][24]; const char *names[MAX] = {0}, *codes[MAX] = {0}; uint32_t ips[MAX] = {0}; uint16_t ports[MAX] = {0}; int k = 0;
    for (const char *p = spec ? spec : ""; *p && k < MAX;) {
        size_t len = strcspn(p, "\n");
        char l[160]; unsigned a, b, c, d, port; int end = 0;
        if (len < sizeof l) {
            memcpy(l, p, len); l[len] = 0;
            char *tab = strchr(l, '\t');
            if (tab && tab > l && tab - l < 64 && sscanf(tab + 1, "%3u.%3u.%3u.%3u\t%5u%n", &a, &b, &c, &d, &port, &end) == 5 && (!tab[1 + end] || tab[1 + end] == '\t')
                && a < 256 && b < 256 && c < 256 && d < 256 && port && port < 65536) {
                const char *rc = tab[1 + end] == '\t' ? tab + 2 + end : "";   // the 4th field: the room's code from its beacon (Peanuts Online), may be empty
                if (strlen(rc) < sizeof code[k]) {
                    memcpy(name[k], l, (size_t)(tab - l)); name[k][tab - l] = 0;
                    snprintf(code[k], sizeof code[k], "%s", rc);
                    names[k] = name[k]; codes[k] = code[k]; ips[k] = a << 24 | b << 16 | c << 8 | d; ports[k] = (uint16_t)port; k++;
                }
            }
        }
        p += len + (p[len] == '\n');
    }
    int r = coop_disc_set_ex(n, names, ips, ports, codes, k);
    for (int i = 0; i < k; i++) memset(code[i], 0, sizeof code[i]);
    return r;
}

// Peanuts Online. "<32 hex>" lines (the player IDs, as DM_UID writes them) into coop_block_set; a line that is not one is left out
static int online_block(coop_node *n, const char *spec) {
    if (!n) return -1;
    static uint8_t uids[BLOCK_MAX][16];   // 4 KiB, not on a JNI thread's stack; the lock keeps two calls apart
    static cmutex mu = CMUTEX_INIT;
    cplat_lock(&mu);
    int k = 0;
    for (const char *p = spec ? spec : ""; *p && k < BLOCK_MAX;) {
        size_t len = strcspn(p, "\n");
        if (len && p[len - 1] == '\r') len--;
        if (len == 32) {
            uint64_t w[2] = {0, 0}; int ok = 1;
            for (int i = 0; i < 32 && ok; i++) {
                char ch = p[i]; int v = ch >= '0' && ch <= '9' ? ch - '0' : ch >= 'a' && ch <= 'f' ? ch - 'a' + 10 : ch >= 'A' && ch <= 'F' ? ch - 'A' + 10 : -1;
                if (v < 0) ok = 0; else w[i / 16] = w[i / 16] << 4 | (uint64_t)v;
            }
            if (ok && (w[0] || w[1])) { put64(uids[k], w[0]); put64(uids[k] + 8, w[1]); k++; }
        }
        p += strcspn(p, "\n"); if (*p) p++;
    }
    int r = coop_block_set(n, (const uint8_t (*)[16])uids, k);
    cplat_unlock(&mu);
    return r;
}

static int hex_val(char c) { return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1; }
// "<code>\t<relay a.b.c.d:port>\t<NetworkInfo base64, may be empty>[\t<host key, 64 hex>]" lines into coop_rooms_set; a line that does not fit is left out
static int online_rooms(coop_node *n, const char *spec) {
    if (!n) return -1;
    static uint8_t infos[ROOMS_MAX][LDN_NETINFO];   // 9 KiB, not on a JNI thread's stack; the lock keeps two calls apart
    static uint8_t keys[ROOMS_MAX][CAUTH_DH];
    static cmutex mu = CMUTEX_INIT;
    cplat_lock(&mu);
    coop_room rooms[ROOMS_MAX]; int k = 0;
    for (const char *p = spec ? spec : ""; *p && k < ROOMS_MAX;) {
        size_t len = strcspn(p, "\n");
        const char *t1 = memchr(p, '\t', len), *t2 = t1 ? memchr(t1 + 1, '\t', len - (size_t)(t1 + 1 - p)) : NULL;
        if (t1 && t2 && t1 - p < 40) {
            coop_room *r = &rooms[k]; char cbuf[40], rbuf[32]; unsigned a, b, c, d, port; int end = 0;
            memcpy(cbuf, p, (size_t)(t1 - p)); cbuf[t1 - p] = 0;
            size_t rl = (size_t)(t2 - t1 - 1), il = len - (size_t)(t2 + 1 - p);
            if (il && p[len - 1] == '\r') il--;
            const char *t3 = memchr(t2 + 1, '\t', il);   // the host's key, after the NetworkInfo
            size_t kl = t3 ? il - (size_t)(t3 + 1 - (t2 + 1)) : 0;
            if (t3) il = (size_t)(t3 - (t2 + 1));
            int ok = coop_room_normalize(cbuf, r->code) && rl < sizeof rbuf && (!t3 || kl == 2 * CAUTH_DH);
            for (size_t j = 0; ok && t3 && j < 2 * CAUTH_DH; j += 2) {
                int hi = hex_val(t3[1 + j]), lo = hex_val(t3[2 + j]);
                if (hi < 0 || lo < 0) ok = 0; else keys[k][j / 2] = (uint8_t)(hi << 4 | lo);
            }
            if (ok) { memcpy(rbuf, t1 + 1, rl); rbuf[rl] = 0; }
            ok = ok && sscanf(rbuf, "%3u.%3u.%3u.%3u:%5u%n", &a, &b, &c, &d, &port, &end) == 5 && !rbuf[end] && a < 256 && b < 256 && c < 256 && d < 256 && port && port < 65536;
            if (ok) {
                r->relay_ip = a << 24 | b << 16 | c << 8 | d; r->relay_port = (uint16_t)port;
                r->info = il && !b64_dec(t2 + 1, il, infos[k], LDN_NETINFO) ? infos[k] : NULL;   // a NetworkInfo that does not decode: dialled to find out
                r->host_key = t3 ? keys[k] : NULL;
                k++;
            }
            memset(cbuf, 0, sizeof cbuf);
        }
        p += len + (p[len] == '\n');
    }
    int r = coop_rooms_set(n, rooms, k);
    memset(rooms, 0, sizeof rooms);
    cplat_unlock(&mu);
    return r;
}

// The host's open room's NetworkInfo as base64 (the lobby lists it, and other stations' scans show it without dialling); "" without one
static size_t online_netinfo(coop_node *n, char *out, size_t cap) {
    if (!cap) return 0;
    out[0] = 0;
    if (!n) return 0;
    static uint8_t info[LDN_NETINFO];
    static cmutex mu = CMUTEX_INIT;
    cplat_lock(&mu);
    cnode_lock(n);
    int have = n->ls == COOP_LS_AP_CREATED && n->have_info;
    if (have) memcpy(info, n->info, LDN_NETINFO);
    cnode_unlock(n);
    size_t r = have ? b64_enc(info, LDN_NETINFO, out, cap) : 0;
    cplat_unlock(&mu);
    return r;
}

// dm_coop_node_made, never dm_coop_node: the app may ask before the start's environment holds DM_COOP (the room beacon's first poll, the game's
// notification), and making the node then would leave the whole run without one
size_t nxhost_peanuts_local_room(char *out, size_t cap) { return local_room(dm_coop_node_made(), out, cap); }
int nxhost_peanuts_local_kick(int node) { return local_kick(dm_coop_node_made(), node); }
int nxhost_peanuts_local_hosts(const char *spec) { return local_hosts(dm_coop_node_made(), spec); }
int nxhost_peanuts_local_end(void) { return local_end(dm_coop_node_made()); }
int nxhost_peanuts_online(int access, int flags) { return coop_online_set(dm_coop_node_made(), access, flags); }
int nxhost_peanuts_block(const char *uids) { return online_block(dm_coop_node_made(), uids); }
int nxhost_peanuts_rooms(const char *spec) { return online_rooms(dm_coop_node_made(), spec); }
size_t nxhost_peanuts_netinfo(char *out, size_t cap) { return online_netinfo(dm_coop_node_made(), out, cap); }
#else
// Built without the co-op module (NX_COOP_VENDOR=0): there is never a node
size_t nxhost_peanuts_local_room(char *out, size_t cap) { if (cap) out[0] = 0; return 0; }
int nxhost_peanuts_local_kick(int node) { (void)node; return (int)COOP_LDN_DEVICE_DISABLED; }
int nxhost_peanuts_local_hosts(const char *spec) { (void)spec; return -1; }
int nxhost_peanuts_local_end(void) { return 0; }
int nxhost_peanuts_online(int access, int flags) { (void)access; (void)flags; return -1; }
int nxhost_peanuts_block(const char *uids) { (void)uids; return -1; }
int nxhost_peanuts_rooms(const char *spec) { (void)spec; return -1; }
size_t nxhost_peanuts_netinfo(char *out, size_t cap) { if (cap) out[0] = 0; return 0; }
#endif
