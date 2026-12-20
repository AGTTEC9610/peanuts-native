# Peanuts Online: the room server

What the app expects from the server behind [online rooms](ROOMS.md), what such a server needs, and exactly what its operator can
and cannot see. The server is one small program with two parts:

- the **relay**, where a host keeps its room open and guests reach it, and which copies the game's encrypted traffic between them;
- the **lobby**, the list of rooms everyone can join, per game.

## The contract

The server is not in this repository: Peanuts' own runs from a repository of its own, with its operator's documents. What the app
expects of any room server is defined here:

- **The relay** speaks the Co-op module's relay protocol: `PKR1` on TCP (a 32-byte hello, then 16-byte messages, then the paired
  links' bytes copied unread) and `PRU1` on UDP (BIND, BOUND, DATA and the direct path's PEER), both in
  [coop_int.h](../../../engine/peanuts/coop/coop_int.h) and described in
  [engine/peanuts/coop/README.md](../../../engine/peanuts/coop/README.md). The relay never sees a room code: a room is a 16-byte
  value derived one way from it.
- **The lobby** answers the calls in `app/src/main/java/dev/peanuts/online/Lobby.java` over HTTPS with JSON: `GET /v1/ping`,
  `GET /v1/rooms?title=`, `POST /v1/rooms`, `PUT` and `DELETE /v1/rooms/{id}`. A room is the fields `Lobby.body` writes and
  `OnlineRooms.room` checks, among them `host_key`, the host's X25519 public key, which the lobby must keep and list unchanged.

The app gets the server from its build, as two values, because the lobby may sit behind a proxy while the relay needs a name that
points straight at the server: the relay's `host:port` (`-PnxRoomsRelay` or `NX_ROOMS_RELAY`) and the lobby's `https://` base URL
(`-PnxRoomsLobby` or `NX_ROOMS_LOBBY`). Online rooms are compiled in only with `-PnxRooms=true`, off by default; such a build without
either value takes Peanuts' own room server. A build without them shows no online rooms at all and points nowhere
(`rooms.peanuts.invalid`, which never resolves, is never looked up); a test build can name another server in its files folder
(`online-server.txt`).

## What it needs

| | |
|---|---|
| Machine | Any Linux server with Docker, or Go 1.24 or later to build it without Docker. No database, no account, no outbound connection. |
| Size | Small. With the relay held to two cores, 50 rooms of 8 players (about 35,000 datagrams a second) passed with nothing lost; the relay used 1.1 to 1.7 cores and 15 to 31 MiB of memory. One room of two players carried about 35 KB/s in a game's menus and 10 KB/s in a race, both directions together. |
| Disk | None besides the image: nothing is written while it runs. |
| Ports | TCP and UDP 47610 (relay), open to the internet. TCP 47620 (lobby, plain HTTP) on loopback only, behind TLS on 443. TCP 47621 (counts for Prometheus) stays unpublished. |
| Names | The relay's name must point straight at the server (behind Cloudflare: DNS only, since its proxy carries neither TCP nor UDP on 47610). The lobby may have a name of its own behind a proxy or a tunnel; the app takes the two as separate build values. |
| TLS | For the lobby only, from a proxy in front of it (the compose file has a Caddy service that gets and renews the certificate; or a proxy already on 80 and 443). The relay needs no TLS: what it carries is encrypted end to end. |
| Addresses | Players' addresses must reach the relay unchanged: its limits count per address. Docker's published ports keep them for IPv4. Behind a proxy of your own, `TRUST_PROXY` names it, so only it may name the client in `X-Forwarded-For`. On a machine with several public addresses, bind the relay to the one players use (`RELAY_ADDR`). |
| Kernel | On a busy server, larger UDP buffers: `sysctl -w net.core.rmem_max=4194304 net.core.wmem_max=4194304`. |

## Running one

How to install and run a server is in its own repository. What the app needs from it:

1. The relay's name points straight at the server, with TCP and UDP 47610 open.
2. The lobby answers `https://<lobby name>/v1/ping` with a 2xx and closes a connection that asked for `Connection: close`.
3. A restart may lose every room: hosts open theirs again and the app publishes it again within seconds.
4. The two values go into the build (`NX_ROOMS_RELAY`, `NX_ROOMS_LOBBY`) of a build with `-PnxRooms=true`.

## What the operator can and cannot see

The game's traffic is end to end between the players. Every internet link between two players starts with a handshake in which
each end makes a fresh X25519 key pair (RFC 7748). The link's keys come from HKDF over two things together: a key derived from the
room's code and the X25519 shared secret. Both ends prove they know the code with an HMAC over both nonces and both public keys,
and every frame and datagram after that is sealed with ChaCha20-Poly1305 (RFC 8439), one key per direction and path, a nonce never
used twice. A link that would give no shared secret (a low-order key) is refused.

| | The relay | The lobby |
|---|---|---|
| The room code | Never. A room is known by a 16-byte value derived one way from the code (HKDF), from which neither the code nor its key can be got back. The code is 16 random symbols of 32 (80 bits), made new for every start. | The code of a room everyone can join, so that others can join it. Rooms shared only by their code are never sent to it. |
| The game's data | Ciphertext only, copied unread. | Nothing. |
| Who plays | Each link's internet address, while the link lives, and the sizes and times of what passes. | For a room everyone can join: the game, its build and mods fingerprint, the app's version, the host's name, the player count, the room's network description, and the host's round trip to the relay. |
| Kept | Nothing: everything is in memory and goes when the room ends. The log holds counts only, never an address, a code or a room ID. | The same. Its limits key addresses by a salted hash; the salt is made at start and never stored. |

### The threat model, exactly

- **Someone who only watches**, the relay's operator included, cannot read a room, with or without its code: the keys need the
  X25519 shared secret, which never crosses the wire. This also holds for traffic recorded now and attacked later with the code.
- **Someone who knows the code can join.** That is what the code is for. A player with the code joins as any guest does, and the
  host can remove and block them.
- **An active operator who knows an open room's code can put itself in the middle.** The handshake authenticates both ends by the
  code, so whoever has the code and runs its own handshake towards each end passes the code's proofs. For a room everyone can join,
  the code is in the lobby, so the lobby also lists the host's X25519 public key (`host_key`, one key for the whole game start), and
  a guest that took the room from the list refuses a host with any other key before it proves the code. The relay's operator and
  anyone on the network path therefore cannot stand in for the host of a listed room. Whoever runs the lobby itself could list
  another key, so for such a room the lobby's operator is trusted as much as the code's holder. A player who types the code of a
  room that is not listed has no key to check: for a room shared only by its code, the operator never has the code, so this is not
  possible unless the code reaches them another way.
- **Nobody can stand in for the host while its link is down.** A guest whose link dropped asks for its place back with its resume
  token, proven over the new link, and takes the host's answer only with the host's own proof of that token (an HMAC keyed with it
  over the new link's value and the answer). Someone who has the code but not the token can neither take a player's place nor give
  a guest a place back.
- **On the same Wi-Fi, a room is as open as it is on a console.** Players there join without the code, and a room that is also
  online shows its code in its local announcement, so a station there joins it with the code and the same encryption. A guest
  without the code (an older build) plays as Peanuts Local always has, unencrypted on that network.
- **The operator can always stop a room**: drop, delay or refuse its traffic, or refuse to list it. The module notices a link that
  goes silent and says so; it cannot make a refused room work.
- **Addresses.** The relay sees every player's address. On the direct path (a room shared by its code, neither end hiding) the
  relay gives each end the other's address, so the two players see each other's address too. A room everyone can join, and every
  room while **Hide my internet address** is on, stays on the relay, so other players never learn it.
- **Blocking is by player ID**, the ID each device sends in its handshake. It stops a player who keeps their device as it is; a
  determined player can come back under another ID with the code, as on a console's local play.

What a room server never gets: saves, files, accounts, passwords, the Peanuts user's sign-ins, or anything outside the game's own
local play traffic.

---

Peanuts Online was designed and built by [davdxpx](https://github.com/davdxpx).
