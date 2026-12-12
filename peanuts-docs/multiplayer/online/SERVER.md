# Peanuts Online: the room server

What the server behind [online rooms](ROOMS.md) needs, how to run it, and exactly what its operator can and cannot see. It is
written for whoever hosts it. The server is one small program with two parts:

- the **relay**, where a host keeps its room open and guests reach it, and which copies the game's encrypted traffic between them;
- the **lobby**, the list of rooms everyone can join, per game.

## Where the code lives

The server is not in this repository. Its code is in the private `peanuts-web` repository, folder `online/` (a Go program with
the standard library only, a Dockerfile, a compose file and its own README with every setting). The protocol it speaks is
defined here, in the Co-op module: `PKR1` and `PRU1` in [coop_int.h](../../../engine/peanuts/coop/coop_int.h), described in
[engine/peanuts/coop/README.md](../../../engine/peanuts/coop/README.md).

The app knows the server by one name, `OnlinePrefs.SERVER` in `app/src/main/java/dev/peanuts/online/OnlinePrefs.java`. It
is a placeholder (`rooms.peanuts.invalid`, which never resolves) until the server has a home. While it is, a release shows no
online rooms at all; a test build can name another server in its files folder (`online-server.txt`).

## What it needs

| | |
|---|---|
| Machine | Any Linux server with Docker, or Go 1.24 or later to build it without Docker. No database, no account, no outbound connection. |
| Size | Small. With the relay held to two cores, 50 rooms of 8 players (about 35,000 datagrams a second) passed with nothing lost; the relay used 1.1 to 1.7 cores and 15 to 31 MiB of memory. One room of two players carried about 35 KB/s in a game's menus and 10 KB/s in a race, both directions together. |
| Disk | None besides the image: nothing is written while it runs. |
| Ports | TCP and UDP 47610 (relay), open to the internet. TCP 47620 (lobby, plain HTTP) on loopback only, behind TLS on 443. TCP 47621 (counts for Prometheus) stays unpublished. |
| Name | One DNS name for both parts: the app reaches the lobby at `https://<name>` and the relay at `<name>:47610`. It must point straight at the server (behind Cloudflare: DNS only, since its proxy carries neither TCP nor UDP on 47610). |
| TLS | For the lobby only, from a proxy in front of it (the compose file has a Caddy service that gets and renews the certificate; or a proxy already on 80 and 443). The relay needs no TLS: what it carries is encrypted end to end. |
| Addresses | Players' addresses must reach the relay unchanged: its limits count per address. Docker's published ports keep them for IPv4. Behind a proxy of your own, `TRUST_PROXY` names it, so only it may name the client in `X-Forwarded-For`. On a machine with several public addresses, bind the relay to the one players use (`RELAY_ADDR`). |
| Kernel | On a busy server, larger UDP buffers: `sysctl -w net.core.rmem_max=4194304 net.core.wmem_max=4194304`. |

## Running it

On the server, in the `online/` folder:

1. Point the name at the server. Open TCP and UDP 47610.
2. With nothing on 80 and 443 yet: a `.env` with `LOBBY_DOMAIN=<name>` and `LOBBY_PORT=127.0.0.1:47620`, then
   `docker compose --profile tls up -d --build`, and open TCP 80 and 443 for the certificate.
   With a proxy already on 80 and 443: a `.env` with `LOBBY_PORT=127.0.0.1:47620` and `TRUST_PROXY=<the proxy's address as the
   container sees it>`, then `docker compose up -d --build`, and a site for the name in the proxy that hands it to `127.0.0.1:47620`.
3. Check: `curl https://<name>/healthz` answers `ok`. The relay's own checks are in its README (`make check`, `make interop` against
   this repository's Co-op module, `make load`).
4. Tell the app's maintainers the name: it goes into `OnlinePrefs.SERVER`, and online rooms show from the next release on.

It stops on SIGINT or SIGTERM: rooms close at once, and running pairs get a few seconds to finish. A restart loses every room; hosts
open theirs again and the app publishes it again within seconds.

Every setting is optional and comes from the environment (limits per address, per room and in total, a room's longest age, 24 h by
default). Bad values stop the start with a message naming the variable.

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
  code alone, so an operator who has the code and runs its own handshake towards each end passes both proofs, as a player with the
  code would, and can then read and change that room's traffic. For a room everyone can join, the operator has the code from the
  lobby. The same holds for anyone who has the code and sits on the network path between a player and the relay. For a room shared
  only by its code, the operator never sees the code, so this is not possible unless the code reaches them another way.
- **Someone with the code can also stand in for the host** while the host's own link to the relay is down for a moment: guests
  who come back then reach them instead, and they can read what those guests send while it lasts, as in the point above. A
  guest's way back in (its resume token) is never sent in a form that works at the real host, so nobody takes a player's place.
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
