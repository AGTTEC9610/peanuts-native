// Peanuts Local: the room's state up to the app and the host's kick, for the in-game Players tab and the room beacon (dev.peanuts.Bridge.localRoom /
// localKick, read through dev.peanuts.local.RoomState). Exported like the launcher interface (libnxhost.map nxhost_*); engine/peanuts/peanuts_jni.c calls them weakly.
#pragma once
#include <stddef.h>

// The room as "key=value" lines, each ended by '\n', into out (always NUL-terminated); returns the length. "" when this run has no co-op node (DM_COOP unset).
// v=2 (Peanuts Online's lines below; v=1 had the rest), role=host|station, phase=none|open|joined|left, reason=<the module's disconnect reason> (only with phase=left), looking=1 (while an auto node's game
// looks for rooms, between its scans too), port=<the control port this device
// listens on, 0 when it does not host>, max=<NodeCountMax> and count=<connected nodes> (0 without a network), self=<own node index, -1 without a network>, then
// node=<i>\t<a.b.c.d>\t<name> for each connected node (0 = the host; the room's virtual 169.254 address; the name as the game set it, UTF-8, cut at its first
// NUL, control characters as spaces, a byte that is not UTF-8 as '?', at most 32 bytes, a sequence the field cut off dropped). A line that does not fit is left
// out whole. Callable from any thread at any time: it takes the node's lock briefly and never waits on the network
__attribute__((visibility("default"))) size_t nxhost_peanuts_local_room(char *out, size_t cap);
// The host removes station node 1..7: the module's KICK (coop_ldn_reject with that node's address), and the game sees the station rejected. 0 when done;
// COOP_LDN_INVALID_ARGUMENT (0xC0CB) for node 0, a node out of range or one that is not connected; COOP_LDN_INVALID_STATE (0x40CB) when this device does not
// host an open network; COOP_LDN_DEVICE_DISABLED (0x2CCB) without a co-op node
__attribute__((visibility("default"))) int nxhost_peanuts_local_kick(int node);
// The rooms the app found on the network (dev.peanuts.local.LocalGame: NsdManager, or a room code typed in the Players tab), as "<name>\t<a.b.c.d>\t<port>"
// lines: the co-op node's station dials them while the game looks for rooms (coop_disc_set). Each call replaces the last set; "" forgets them. Returns how many
// were kept, -1 without a co-op node yet (the game has not used local wireless or sockets): the app sends them again
__attribute__((visibility("default"))) int nxhost_peanuts_local_hosts(const char *spec);
// The player stops the game (the app kills the process next): a host's stations hear the network ended (destroyed by the user), a station tells the host
// it leaves. 1 when a room was told, 0 when there was none (or no co-op node)
__attribute__((visibility("default"))) int nxhost_peanuts_local_end(void);

// Peanuts Online (v=2 of the room lines adds these; a reader skips keys it does not know):
//   code=<16 symbols>                 host, internet play: its room code (the start's DM_COOP_ROOM)
//   access=lan|code|public            host: who can join (DM_COOP_ACCESS, then nxhost_peanuts_online)
//   relay=off|down|up                 host: its room at the relay (off: no relay, no internet play, no room, or access lan); relay_ms=<ms> its RTT there
//   host_key=<64 hex>                 host, internet play: its X25519 public key for this start, which the lobby lists with a room everyone can join
//   closed=1                          both: the game takes no joins (its accept policy)
//   link=<ms>\t<loss>\t<route>\t<lost ms>   station, joined: its link to the host; ms -1 until measured, loss per mille over the last 256 datagrams,
//                                     route lan|relay|direct, lost ms 0 while up, else how long it has been down (given up at 10 s: phase=left)
//   node=<i>\t<ip>\t<name>\t<uid>\t<ms>\t<loss>\t<route>\t<joined s>\t<lost ms>   uid: the player ID as DM_UID writes it (32 lowercase hex
//                                     digits). lost ms: 0 while the node's link is up, else how long it has been silent (the host keeps a dropped
//                                     station's node for 10 s, so a drop shows here before the node goes; a node that left goes at once). The host
//                                     fills every node (its own: ms 0, loss 0, route self, lost 0); a station its own and the host's (both with its
//                                     link's lost ms; the host's uid and joined: - and -1); a node this device knows nothing of: -, -1, -1, -, -1, -1
// Hosts lines (nxhost_peanuts_local_hosts) take a 4th field, the room's code from its beacon: with internet play the station speaks the encrypted
// protocol to it and can come back to it through the relay.
// Who can join this device's room, at once for new joins: access 0 this network only, 1 anyone with the code, 2 everyone (through the relay only);
// flags 1 (hide): no direct path for this device. 0, -1 without a co-op node, -2 bad values
__attribute__((visibility("default"))) int nxhost_peanuts_online(int access, int flags);
// The blocked player IDs, one 32-hex-digit ID per line: refused at join and at a resume. How many are kept (at most 256), -1 without a node
__attribute__((visibility("default"))) int nxhost_peanuts_block(const char *uids);
// The online rooms for the game's room list: "<code>\t<relay a.b.c.d:port>\t<NetworkInfo base64>" lines (the NetworkInfo may be empty: a typed code,
// dialled while the game looks); each call replaces the last set, "" forgets them. How many are kept (at most 8), -1 without a node, -2 without internet play
__attribute__((visibility("default"))) int nxhost_peanuts_rooms(const char *spec);
// This device's open room's NetworkInfo (0x480 bytes) as base64 into out (NUL-terminated) for the lobby; its length, 0 ("") without an open room
__attribute__((visibility("default"))) size_t nxhost_peanuts_netinfo(char *out, size_t cap);

// The length of a network address to take out of a co-op log line at p (line: the line's start), else 0. Run logs are shared on issues (DESIGN 4.4 of
// Peanuts Local), and the module logs the devices' own addresses ("mp: joining a.b.c.d:47600"). A dotted IPv4 of four parts 0..255, not after a letter,
// digit or dot and not followed by a digit or a fifth part, counts unless it is loopback (127/8), the room's virtual network (169.254/16) or 0.0.0.0;
// a port after it stays (it says which socket, not who)
static inline size_t pn_local_ipv4_at(const char *line, const char *p) {
    if (p > line) { char b = p[-1]; if ((b >= '0' && b <= '9') || b == '.' || (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z')) return 0; }
    unsigned o[4]; const char *q = p;
    for (int i = 0; i < 4; i++) {
        unsigned v = 0; int d = 0;
        while (*q >= '0' && *q <= '9') { if (++d > 3) return 0; v = v * 10 + (unsigned)(*q++ - '0'); }
        if (!d || v > 255) return 0;
        o[i] = v;
        if (i < 3) { if (*q != '.') return 0; q++; }
    }
    if ((*q >= '0' && *q <= '9') || (*q == '.' && q[1] >= '0' && q[1] <= '9')) return 0;   // a longer number (a version a.b.c.d.e)
    if (o[0] == 127 || (o[0] == 169 && o[1] == 254) || (o[0] == 0 && o[1] == 0 && o[2] == 0 && o[3] == 0)) return 0;
    return (size_t)(q - p);
}
// The same for a room code (Peanuts Online): 16 symbols of its alphabet (upper case Crockford base32, 0-9 A-Z without I L O U), together or as four
// groups of four joined by '-', not after or before a letter, digit, '-' or '_'. The module never logs one; this keeps one out of a log line anyway.
// Lower case hex (build IDs, Uids, mods values) never matches
static inline int pn_local_code_sym(char c) { return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z' && c != 'I' && c != 'L' && c != 'O' && c != 'U'); }
static inline int pn_local_word_char(char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-' || c == '_'; }
static inline size_t pn_local_code_at(const char *line, const char *p) {
    if (p > line && pn_local_word_char(p[-1])) return 0;
    const char *q = p;   // the reads stop at the first byte that is not a symbol, the line's NUL among them
    int grouped = pn_local_code_sym(q[0]) && pn_local_code_sym(q[1]) && pn_local_code_sym(q[2]) && pn_local_code_sym(q[3]) && q[4] == '-';
    for (int k = 0; k < 16; k++) {
        if (grouped && k && k % 4 == 0) { if (*q != '-') return 0; q++; }
        if (!pn_local_code_sym(*q)) return 0;
        q++;
    }
    return pn_local_word_char(*q) ? 0 : (size_t)(q - p);
}

// The room's text as UTF-16 for the JNI's NewString (peanuts_jni.c): its names are UTF-8 of any plane, which NewStringUTF's modified UTF-8 does not take as it is.
// Writes at most cap units (a pair is never split) and returns how many; a byte that does not start or continue a sequence, or a sequence that is cut off, too
// large or a surrogate, is U+FFFD (the host sends none: clean_name in peanuts_local.c)
#include <stdint.h>
static inline size_t pn_local_utf16(const char *s, uint16_t *u, size_t cap) {
    size_t k = 0;
    for (const unsigned char *p = (const unsigned char *)s; *p && k + 2 <= cap;) {
        uint32_t c = *p++;
        int more = c >= 0xF0 ? 3 : c >= 0xE0 ? 2 : c >= 0xC0 ? 1 : 0, bad = (c >= 0x80 && c < 0xC0) || c >= 0xF8;
        if (more) c &= 0x3Fu >> more;
        for (; more && (*p & 0xC0) == 0x80; more--) c = c << 6 | (*p++ & 0x3Fu);
        if (bad || more || c > 0x10FFFF || (c >= 0xD800 && c <= 0xDFFF)) c = 0xFFFD;
        if (c >= 0x10000) { c -= 0x10000; u[k++] = (uint16_t)(0xD800 | c >> 10); u[k++] = (uint16_t)(0xDC00 | (c & 0x3FF)); }
        else u[k++] = (uint16_t)c;
    }
    return k;
}
