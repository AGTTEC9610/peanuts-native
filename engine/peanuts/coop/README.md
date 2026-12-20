# Peanuts Co-op: local wireless (nn::ldn) over IP

Peanuts Co-op carries a game's local wireless mode between devices on the same network, each device running its own copy of the game:

| File | What |
|---|---|
| `coop.h` | the interface the host calls: roles, configuration, the nn::ldn calls, the virtual sockets |
| `coop_ldn.c` | the nn::ldn state machine and the 0x480-byte NetworkInfo the host builds; scan and connect over the transport |
| `coop_vnet.c` | the game's UDP sockets on a virtual 169.254.S.0/24 (descriptors 0x100 and up; the host is .1, a station with node id k is .k+1) |
| `coop_mpnet.c` | the transport between the devices: a star of TCP control links around the host, game datagrams over UDP |
| `coop_auth.c` | internet play's room code, handshake and encryption (SHA-256, HMAC-SHA256, HKDF, ChaCha20-Poly1305), link loss counting |
| `coop_disc.c` | DNS-SD discovery (Apple and Windows; Peanuts Local finds rooms through the app's own beacon instead) |
| `coop_plat.c` | sockets, threads, locks, time and randomness |
| `coop_int.h` | what the files share; not for the host |

## How it is used

- `engine/host/hle_coop.c` wires it to the host's nn::ldn, nn::socket and nn::pctl hooks. Nothing happens unless `DM_COOP` is set
  (`engine/host/hle_coop.h`): without it every hook keeps its offline answer.
- `app/host/CMakeLists.txt` compiles it (`NX_COOP_VENDOR_DIR` defaults to this folder), and so does `engine/host/tests/Makefile`
  (`COOP_DIR`). Without the folder the host builds with `NX_COOP_VENDOR=0` and local wireless stays offline.
- Peanuts Local (`dev.peanuts.local`) writes the start lines: `DM_COOP=auto` to host or `join:<address>:<port>` to join, `DM_UID` (each
  device its own player), `DM_COOP_MODS` (the mods value) and `DM_COOP_DISCOVERY=0`. `engine/peanuts/peanuts_local.c` reads the room for the
  app (`Bridge.localRoom`, the in-game Players tab) and carries out the host's kick.
- Peanuts Online adds, only with the player's consent: `DM_COOP_INTERNET=1`, `DM_COOP_ROOM` (a new code each start), `DM_COOP_RELAY`
  (the relay's IPv4 and port) and `DM_COOP_ACCESS=lan|code|public`. While the game runs the app sets who can join, the blocked player IDs
  and the online rooms for the game's room list, and reads the room's NetworkInfo for the lobby (`Bridge.onlineSet`, `onlineBlock`,
  `onlineRooms`, `onlineNetinfo`; `peanuts_local.h` describes the calls and the room lines).

## The protocol

- **Roles.** The host is the LDN access point and listens on its control port (47600 unless the start line names another) only while the
  game hosts. A station dials it, asks for its NetworkInfo, then joins; the host checks the network, the passphrase, the game build and the
  mods value before it accepts. Game datagrams between the virtual addresses go over UDP; broadcasts reach every other node.
- **Names on the wire.** The DNS-SD service type (`COOP_SERVICE`), its instance names and the room code's key salt (`coop_auth.c`) are the
  protocol's own and stay as they are: other builds of the protocol, the PC hosts of Link Play among them, use the same.
- **What games ask of the sockets.** Datagram sockets only (a stream socket stays offline). `fcntl`'s `O_NONBLOCK` is Linux's 0x800, as
  `nn::socket` numbers it (FreeBSD's 4 is taken too); `MSG_DONTWAIT` and the socket options are FreeBSD's. `connect` gives a
  socket its default destination, and then only that peer's datagrams are received (`AF_UNSPEC` takes it back); `getpeername` answers it.
  `ioctl` answers `FIONREAD` (the next datagram's size, as BSD; Unreal Engine's socket layer asks it before it reads) and `FIONBIO`.
  `SO_RCVTIMEO` ends a blocking read with `EAGAIN` after that long, `SO_RCVBUF` / `SO_SNDBUF` answer a size (64 KiB until the game sets
  one), and `MSG_TRUNC` gives a datagram's full length.
- **Private networks and the accept filter.** `CreateNetworkPrivate` takes the session and data of a SecurityParameter the stations know in
  advance; `ConnectPrivate` scans and joins the network of that session and local communication id,
  and waits up to 4 seconds (nn::ldn's connect timeout) when no host answers yet. `AddAcceptFilterEntry` lists devices for
  the BlackList and WhiteList policies: a station is matched by its MAC's first 4 bytes, which name the device in every network.
- **Protection.** Links and packets only from loopback and LAN addresses (coop protocol 2), unless internet play is on (`DM_COOP_INTERNET=1`,
  only in a build with `COOP_INTERNET_PLAY` defined, as the APK is). Then a station that has a room's code speaks coop protocol 4 to it: the
  station proves the code, the host proves it back, and every frame and datagram is sealed with ChaCha20-Poly1305 (RFC 8439) under keys
  of that link alone, with a nonce of a direction label and the message's number, so nothing on the way can read, change, repeat or drop a
  message unnoticed. The code only proves who may join: each link also makes an X25519 exchange (RFC 7748), with a fresh key pair of the
  station's for each link and the host's one pair for the game start, both proofs bind its public keys, and the link's keys come from the
  code and the exchange together. So even whoever knows the code and sees every byte (the relay's or the lobby's operator: a room open to
  everyone publishes its code through the lobby) gets no key of the link, also later, as long as the host's private key for that start
  stays secret (it is only in the host's memory); the relay
  itself only ever sees a room ID derived one way from the code. Keys are wiped when a link closes; a link whose numbers run out closes before a nonce could come twice. The host takes
  protocol 2 only from LAN addresses and protocol 4 from wherever its access mode lets players in.
- **One room, two ways in.** A host with a relay listens on the LAN and keeps its room open at the relay at the same time (while access is
  `code` or `public`); LAN players and online players sit in one room. A station is given online rooms by the app (`coop_rooms_set`): with
  the lobby's NetworkInfo a scan lists them without a link, and Connect dials the relay with the room's code.
- **Link stats.** Every link pings each second with its send time (older builds answer without it): the RTT, smoothed. Each datagram's
  sequence number shows the gaps, over the last 256: the loss. The route is `lan`, `relay` or `direct`.
- **Resume.** A host gives each station a resume token in ACCEPT. A station whose link is silent for 2 s (1 s in a session, while the host's datagrams come and the station pings every 250 ms) dials again at once (its room's
  relay, or with a code every other try through the relay: it may have left the network) and asks for its node with the token, proven over a
  value of the new link's own keys (never the token itself, so someone with the code who stands in for the host meanwhile learns nothing that
  works at the real host); the host
  kept the node's place for 10 s and gives it back on new keys (its RESUMED ends with its own proof of the old token over the new link, which a
  stand-in without the token cannot make, so the station takes no node back from anyone else), and the game sees nothing. A station removed or blocked meanwhile learns it
  when it comes back. After 10 s it is lost as before. Only stations whose HELLO says they resume (a flags byte older hosts read past) have their place kept;
  an older guest's node goes when its link does. On protocol 2 the token travels in clear, as everything there does: anyone on the LAN can
  join such a room anyway.
- **Direct path.** For a room with a code (not one open to everyone), when neither end hides its address, the relay tells each end the
  other's public UDP endpoint (`X_PEER`), both send sealed probes, and once one is answered the datagrams go end to end; the control link
  stays on the relay, and after 2 s without direct traffic the datagrams go through the relay again. Only a public address is tried (or one where
  the relay itself is), one new endpoint a second at most, and one that never answers gets no probes after a minute.
- **Limits.** Wrong room codes count per address (a relay link's address is the relay's, which counts its own); there is no budget for all links
  together, which anyone could use up to refuse every handshake. A host dials at most 4 relay links that are not in the room yet, and closes
  one that has not joined within 30 s, so visitors that only hold a link cannot take every slot.
- **Block list.** Player IDs the app lists are refused at JOIN (the station's Connect gets `CONNECT_REJECTED`) and at a resume.
- **Logs** never hold a room code or a key; `hle_coop.c` takes addresses and anything that looks like a code out of each line as well, and the
  launcher writes `DM_COOP_ROOM` into the run log as `(hidden)`.
- Through a relay, the relay UDP extension (marked in `coop_int.h` and `coop_mpnet.c`) sends game datagrams over UDP when the host, the
  visitor and the relay all support it; on the LAN it does nothing. While it is on, each end watches that the relay still sends it something
  over UDP: after 2 s of quiet its datagrams go on the control link and it tells the other end (`M_X_RUDP` with one byte), and both go back
  to relay UDP once a BOUND or a datagram comes again.
- **The host's key.** The host's X25519 key pair is one for the whole game start (the process). Its public key is in the room's lines
  (`host_key=`) and in the lobby with a room everyone can join; a station given that key with the room refuses a host with any other key in
  the handshake, so someone who has the code from the lobby cannot answer as the host.

## The passphrase hash

nn::ldn's SecurityConfig is 0x44 bytes: u16 SecurityMode, u16 PassphraseSize, u8 Passphrase[64], and only the first PassphraseSize bytes of
the passphrase are the game's; the rest is whatever its buffer held. Host (`coop_ldn_create_network`) and station (`coop_ldn_connect`) hash
the mode, the size and the first PassphraseSize bytes (at most 64) in a zeroed 0x44-byte buffer, through one helper (`sec_config_hash`).
Hashing all 0x44 bytes made two devices running the same game disagree: Mario Kart 8 Deluxe 4.0.1 sets 32 of the 64 bytes, the other 32
differed between an AYN Thor and a Xiaomi 15, and every join came back `CONNECT_REJECTED` (0x86cb in the game). A config whose unused bytes
are zero hashes the same either way, so other builds of the protocol agree for such games.

## Tests

`make -C engine/host/tests` with `CLANG` set to a C compiler:

- `coop-sec-hash` (`t_coop_sec_hash.c`): the passphrase hash; the same passphrase with other leftovers hashes the same, another passphrase,
  mode or length does not.
- `net-coop` (`t_net_coop.c`): the host's hooks over the module, every `DM_COOP` mode.
- `peanuts-local` (`t_peanuts_local.c`): the room's lines and the host's kick, with a host and a station on 127.0.0.1; a private network with
  WhiteList and BlackList, and the datagram sockets' `connect`, `getpeername`, `FIONREAD`, `FIONBIO`, `O_NONBLOCK`, `SO_RCVTIMEO`,
  `SO_RCVBUF` and `MSG_TRUNC`.
- `coop-links` (`t_coop_links.c`, Linux, with ASan and UBSan): a station that stops reading (its datagrams dropped past 64 KiB, the link kept),
  links that never join (4 per address; in a full host the address with the most of them gives up its oldest, at most 8 a poll), and malformed frames and NetworkInfos fed straight to
  `host_frame`, `station_frame`, `conn_read` and `cldn_info_sane`; then a 3 s fuzz. `coop-fuzz SECS=60` fuzzes longer.
- `coop-online` (`t_coop_online.c`, about a minute): ChaCha20-Poly1305 against RFC 8439's vectors, the loss count, the log scrubber, then
  nodes on 127.0.0.1 with a minimal relay of the test's own: protocol 4 beside protocol 2, an online room listed without a link, the
  direct path, the resume and what races it (a kick, a block, a wrong token, another player's ID, a new address, the relay gone), access
  switched while a room is open, 8 players and a ninth refused, hostile input, counters at their end, and a game payload that never shows
  in clear on the relay. `tests/test_coop_online.py` builds and runs it with the system's C compiler.

`LICENSE` is in this folder. The relay UDP extension parts come from Recompia (GPL-3.0); the folder ships as part of the GPL-3.0-or-later APK.
