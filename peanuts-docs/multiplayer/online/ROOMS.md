# Peanuts Online: online rooms

Online rooms, one of Peanuts Online's [providers](README.md#providers), take a game's local play over the internet. A room the game creates in its local play (in Mario Kart 8 Deluxe:
"Wireless Play") is on your Wi-Fi as with [Peanuts Local](../local/README.md), and with online rooms on it is open on the internet
too: friends anywhere join it with its code, and players on your Wi-Fi join it as before. One room, two ways in. No account is
needed: your name is the one of the user you play as (Settings › Users).

Every device runs the game itself, with its own copy and save; only the game's own network traffic goes between them, encrypted.

Labels in bold are the words the app shows.

## Turn them on

Nothing goes online until you say so, once per device. Until then every room stays **This Wi-Fi only**, and Peanuts sends nothing
to the internet for rooms, not even a name lookup.

The page **Play online** says who sees what (below) and asks with **Turn on online rooms** and **Not now**. It opens only when you
ask for it: from a game's **Peanuts Online** area (its **Online rooms** switch or **Check connection**), from Settings › Console ›
Online, or from the quick menu's **Play online too**. It never comes up by itself when a game starts.

A game's **Peanuts Online** area then has:

- **ONLINE ROOMS**: **Online rooms**, this game's switch (off: this Wi-Fi only), and **Who can join new rooms**.
- **CONNECTION**: **Check connection**, which tries the internet and Peanuts' room list and keeps the result in its line, for
  example whether friends reach you directly or only through Peanuts' relay. It does not try the relay itself, so a network that
  blocks the relay's port still shows the room list as reached. **Hide my internet address** sends every online room through the
  relay, with a bit more delay.
- **IN ROOMS**: the name others see, and **Blocked players**, with **Unblock**.

Settings › Console › Online has **Online rooms** for every game and **Hide my internet address**.

## Who can join

The host chooses, for the next room and for the one that is open; a change applies at once:

- **This Wi-Fi only**: players on the same Wi-Fi or hotspot. Nothing goes over the internet.
- **Friends with the code**: anyone you give the code to, here or online. Your room is listed nowhere. This is the default.
- **Everyone**: your room shows in Peanuts' online room list and in the game's own room list. You can remove anyone.

## Host a room

1. Start the game with Play as always and create a room in its local play.
2. In the quick menu, **Players** shows your **Room code**: 16 letters and digits. **Share code** sends it to a friend; the hosting
   notification has **Copy code**.
3. Keep the screen on while others play (Peanuts keeps it on while guests are in the room). When the host's game stops, the room
   closes for everyone.

## Join a room

- **Join with code** in the quick menu's **Players** tab takes a friend's online code (16 letters and digits) as well as a code from
  this Wi-Fi, and finds the code in a pasted message. Then open the game's local play and pick the host's room.
- **Online rooms** lists the rooms everyone can join for this game, the ones that fit first, then by delay. A room that does not fit
  says why: **Other version**, **Other mods**, **Other Peanuts**, **Build first**, **Full** or **Not open**.
- The game's own room list shows rooms everyone can join beside the ones on your Wi-Fi, when they have the same game version and
  mods and are less than 150 ms away. A room further away stays out of it; its details under **Online rooms** offer
  **Show in the game anyway**.

After a room ended, **Join Lena's room again** (with the host's name) sits above everything.

## In the room

The **Players** tab lists everyone with **Same Wi-Fi** or **Online**, and each connection in bars and milliseconds: **Good**,
OK or **Weak**, never in colour alone. The host opens a player's details with A: **Connection**, **Data lost on the way**,
**Route** (**Direct** or **Through Peanuts' relay**), **Remove** and **Remove and block**. Removed players can come back with the
code; blocked ones can't join your rooms again, in any game.

Short pop-ups at the top tell the host who joined or left, and everyone when their own connection is weak. A link that goes silent
for 2 seconds says **Connection lost** and gets back into the room by itself; after 10 seconds the game ends the session on its own.
In a race only a small weak mark shows, and nothing shows while the quick menu is open.

## Which games

Online rooms work for the games Peanuts Local works for. The game page says **Tested** or **Not tested yet**.

| Game | Version | State |
|---|---|---|
| Mario Kart 8 Deluxe | 4.0.1 | Tested: an AYN Thor (Android 13) hosts a room everyone can join, a phone (Android 17) with its Wi-Fi off finds it in the game's own list and joins through the relay; Remove and joining again work |

## Who sees what

- **Peanuts' room server** (the relay and the room list): the game and its version, your name, the players of your room and your
  internet address, while the room is open. Nothing is kept after it ends, and its log holds counts only, never an address or a code.
  The relay knows a room only by a value derived one way from its code. The room list knows the code of a room everyone can join,
  so others can join it.
- **Players in your room**: your name, and on a direct connection your internet address. Rooms everyone can join, and every room
  while **Hide my internet address** is on, go through the relay, so other players never see your address.
- **Everything else**: the game's data is encrypted between the players. Every link proves the room code before it gets anything, makes
  its own key exchange (X25519) and seals every message (ChaCha20-Poly1305), so the relay forwards what it cannot read. No saves,
  files or accounts leave the device. The room code and the keys never appear in a log.

What this does not cover, in plain words: anyone with the code can join, which is what the code is for. A room everyone can join is
listed with its host's key, and a player who joins it from the list takes only that host, so the relay's operator cannot put itself
between two players; whoever runs the room list is trusted not to list another key. For a room shared only by its code, the operator
never has the code. Only watching what passes through reads nothing either way. The relay is reached over IPv4 only: on a mobile
network with IPv6 alone, rooms stay on this Wi-Fi. The exact threat model is in [the room server's page](SERVER.md#the-threat-model-exactly).

## Run a room server

Peanuts' room server is one small program with the relay (TCP and UDP port 47610) and the room list (HTTP on port 47620, behind TLS on
a public server). It needs any Linux machine with Docker, no account, no database and no outbound connection, and it keeps
everything in memory. What it needs and how to run it: [the room server](SERVER.md).

- The app takes the relay (`host:port`) and the room list (`https://` base URL) as two build values, so the room list can sit behind a
  proxy while the relay's name points straight at the server (behind Cloudflare, DNS only).
- Online rooms are in a build only with `-PnxRooms=true` (off by default). A test build can name another server in its files folder
  (`online-server.txt`); a release never does.

---

Peanuts Online was designed and built by [davdxpx](https://github.com/davdxpx).
