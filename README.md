<p align="center">
  <img src="app/images/logo.svg" alt="Peanuts Native" width="128">
</p>

<h1 align="center">Peanuts Native</h1>

<p align="center">
  Nintendo Switch games running natively on Android dual-screen handhelds, with a live companion on the second screen.
</p>

<p align="center">
  <img alt="status" src="https://img.shields.io/badge/release-0.2.2.1-brightgreen">
  <img alt="license" src="https://img.shields.io/badge/license-GPL--3.0--or--later-blue">
  <img alt="platform" src="https://img.shields.io/badge/platform-Android%2013%2B-green">
</p>

<div align="center">
  <a href="https://discord.gg/r6vBWKAqCK"><img src="https://img.shields.io/badge/Discord-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Discord"></a>&nbsp;<a href="https://ko-fi.com/igawa6"><img src="https://img.shields.io/badge/Support_me_on_Ko--fi-F16061?style=for-the-badge&logo=ko-fi&logoColor=white" alt="Ko-fi"></a>
</div>

> [!NOTE]
> Peanuts Native is in development. The current release is on the [releases page](https://github.com/igawa6/peanuts-native/releases). It is not affiliated with Nintendo.

## Contents

[Supported games](#supported-games) | [Features](#features) | [What you need](#what-you-need) | [Getting started](#getting-started) | [Settings](#settings-worth-knowing) | [Companions](#companions) | [FAQ](#faq) | [Contributing](#contributing) | [Credits](#credits-and-license)

## What it is

Peanuts Native turns a dump of a Switch 1 game you own into an Android app on your phone. It is not an emulator. The
game's own ARM64 code is rewritten to run directly on the phone's CPU, its graphics are replayed on Vulkan, and its
shaders are translated on the device. Everything happens on the phone: you pick the game file, tap Build, and play.

On a dual-screen handheld such as the AYN Thor, the game plays on the top screen and the bottom screen shows a
companion for that game: a map, your party, items or quests, read live from the running game and touchable. Companions
use the same package format as [Eden Duo](https://github.com/igawa6/eden-duo), so every Eden Duo companion works here
too.

## Supported games

The full searchable table of supported games, with title IDs, supported updates, kit versions, companions, and contributors, is maintained in [peanuts-kits](https://github.com/davdxpx/peanuts-kits#supported-games). The local list for this release is also kept in [peanuts-docs/players/supported-games.md](peanuts-docs/players/supported-games.md).

Highlights include:

- Super Mario Odyssey (`0100000000010000`)
- Mario Kart 8 Deluxe (`0100152000022000`)
- The Legend of Zelda: Breath of the Wild (`01007EF00011E000`)
- The Legend of Zelda: Tears of the Kingdom (`0100F2C0115B6000`)
- Animal Crossing: New Horizons (`01006F8002326000`)
- Metroid Dread (`010093801237C000`)
- Super Smash Bros. Ultimate (`01006A800016E000`)
- Persona 5 Royal (`01005CA01580E000`)
- Hollow Knight: Silksong (`010013C00E930000`)

0.2.2.1 was checked on an AYN Thor (Adreno 740): a build from scratch of DAVE THE DIVER, the game 0.2.2 stopped at "Making shaders for this phone", made its shaders and finished. 0.2.2 was checked there before: the update from 0.2.1 kept every build kit and the games' history, and Super Mario Odyssey and Mario Kart 8 Deluxe were played at 60 fps along their whole test route.

## Features

What Peanuts Native has beyond running a game, and who made it. Everyone's work is under [Credits](#credits-and-license).

The features, each with what it is, who made it and its pull requests:
[CONTRIBUTORS.md, Features](peanuts-docs/project/CONTRIBUTORS.md#features).

## What you need

- An Android phone or handheld. A dual-screen Android handheld is recommended: the companion runs on its second
  screen. Peanuts Native is developed and tested on the AYN Thor. On a single-screen phone the game runs too, without
  the companion.
- Android 13 or later, a Snapdragon GPU with Vulkan 1.3, and 12 GB of RAM recommended (less is fine
  when the game runs fine on your phone). A Turnip Vulkan driver is
  recommended; the app can download one.
- Android 12 (experimental): the app installs and opens, and the library, settings, imports and saves work, but games
  need Android 13. Starting a game says so.
- Free storage for the game and its build. Plan for the size of the game plus a few GB.
- Your own `prod.keys`, your own firmware dump (a folder or a `.zip`) and your own game dump (NSP, XCI, either compressed
  as NSZ or XCZ, or a dump folder), with its update.

## Your keys and games

Peanuts Native only runs games you dumped from your own console, with keys from that console. It contains no Nintendo
code, firmware or keys, never downloads any, and does not link to places that offer them. Nobody from this project
will ever ask you for money, keys or game files.

## Getting started

1. Install the APK and allow All files access when asked.
2. On the first screen, add your **Keys** (`prod.keys`), pick your **Game folder**, and add your **Firmware**. Both
   keys and firmware are needed before the first build. A build folder is optional (Settings, Library, **Build
   folder**): pick one, on the phone or the microSD card, to keep every build there, organized by title ID.
3. Open a game from the library and tap **Build**. The app imports the game, rewrites its code, translates its
   shaders and installs its companion. Most games take 5 to 40 minutes on the Thor.
4. Tap the game to play. The companion starts on the bottom screen.

Hold a game's cover to open its own page: picture and speed settings, mods, the companion, saves and storage.
After an app update, rebuilding every game is strongly recommended: hold the cover, open **Storage**, tap
**Build again**, then **Rebuild**.

## Settings worth knowing

- **Console mode**: Docked or Handheld, for all games in Settings and per game on its page. It can also be changed
  while the game runs, from the in-game panel.
- **Resolution scale** (first version): 0.5x to 2x of the size the game draws at. Not every effect follows it.
- **Mods & Cheats**: hold the cover, then **Mods & Cheats**. Add cheats or mods from a file, zip or folder; each one
  has its own switch, also in the in-game panel's **Mods** tab. A mod that changes the game's code gets its own build,
  and **Play** waits for it, so a modded save never opens without its mod.
- **Saves**: back up, restore, import and **Delete save data** on the game's **Saves** tab.
- **Saves folder**: Settings › Library › Add folder › **Saves** puts every game's save in one folder you pick, each in a
  folder named after its title ID (`0100…`), so a sync app such as Syncthing can reach them. Your saves are copied there first
  (nothing is deleted), and a game with a different save in each place asks which one to keep. **Turn off** copies them back
  the same way. A game with its own save folder (its **Folders**) keeps that one. Needs All files access. Beside each save the app
  keeps working files that a sync app should leave out: `*.lock`, `*.work`, `*.new`, `*.re`, `*.restore`, `*.restore-set`, `*.old`,
  `*.pend1`, `*.pend2` and `.*.copying` (in Syncthing, the folder's Ignore Patterns).

A game can also be built on a computer and copied to the device. On Windows and Linux,
[Peanuts Native Builder](https://github.com/davdxpx/peanuts-native-builder), the official Peanuts Native Builder, does it
in one window: drop the game on it, and it builds the game and copies it to the device over USB. Get it from its
[latest release](https://github.com/davdxpx/peanuts-native-builder/releases/latest). On macOS a script does the
same: see [BUILDER.md](peanuts-docs/development/BUILDER.md).

## Companions

Open Settings, then Screens, then Dual-screen companions, to see every companion and every release of it. You can install, update, remove or
roll back to an earlier release, and each download is checked against its published checksum before it is used.
Without the internet, **Install from file** there takes a companion's `.dsmod.zip` from the device, with the same checks. A
game without a companion shows its live stats on the bottom screen, or its cover, or leaves the screen to Android
(Settings, Screens, **Games without a companion**). Companion screens give haptic feedback when you
tap them.

The companions themselves are published in
[eden-duo-companions](https://github.com/igawa6/eden-duo-companions), with screenshots and what each one shows.

## FAQ

**Is this piracy?** No. It runs only a dump of a game you own, made from your own console, and ships no game code,
firmware or keys.

**My game update is different from [the table](https://github.com/davdxpx/peanuts-kits#supported-games). Will it work?** The game's page tells you. Some games support more than
one update; others need the exact one listed. For an unsupported update the app asks before building, and the result
may not start.

**Can I share my built game or its shaders?** No. Both are made from your own game's files. Share nothing derived
from a game, and point other players to their own dump instead.

**Does the companion slow the game down?** Very little. The [supported games](https://github.com/davdxpx/peanuts-kits#supported-games) hold
their frame rate with the companion running.

More questions and troubleshooting: [Questions and answers](peanuts-docs/players/faq/README.md).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for reporting problems, fixing bugs, and testing on a device.
Game profiles, game-specific issues, and build kits are managed in [peanuts-kits](https://github.com/davdxpx/peanuts-kits).
Run `sh scripts/install-hooks.sh` once after cloning.

Which folder holds what: the table in [AGENTS.md](AGENTS.md#the-repository). Every doc, for players and for developers, is in
`peanuts-docs/` ([the index](peanuts-docs/README.md)).

## Credits and license

Peanuts Native is based on [Banana Native](https://git.eden-emu.dev/moceure/BananaNative) by moceure, built on
[nxnative](https://github.com/seedds/nxnative) by seedds (MIT). The companion runtime and package format come from
[Eden Duo](https://github.com/igawa6/eden-duo).

The `.pnk` build kit format and Ed25519 signature verification library ([pnk-crates](https://github.com/davdxpx/pnk-crates)),
[peanuts-kits](https://github.com/davdxpx/peanuts-kits),
[Peanuts Native Builder](https://github.com/davdxpx/peanuts-native-builder), and
[Mistel](https://github.com/davdxpx/mistel) (`.mncf` cheat files, with the Mistel contributors, MIT) are developed by
[davdxpx](https://github.com/davdxpx).

Some fixes are adapted from [nx2android](https://github.com/shirai91/nx2android) (MIT). Miis are drawn with
[vee](https://github.com/j0lol/vee) and [bcdec](https://github.com/iOrange/bcdec) (both MIT). Animal Crossing: New
Horizons' 60 fps choice uses [ACNH 60 FPS + SpeedFix](https://github.com/tmouh/acnh-60fps) v1.4.5 by tmouh
(CC BY-NC 4.0). Frame generation is ported from Eden and lsfg-vk.

### Contributors

- **[@intermission88](https://github.com/intermission88)** | Core team & community manager
- **[@davdxpx](https://github.com/davdxpx)** | Co-maintainer & release manager
- **[@tapionallanaire](https://github.com/tapionallanaire)** | Core team & backend developer

<details>
<summary>Contributions</summary>

- **[@intermission88](https://github.com/intermission88):** 20 game profiles, the builder for PC, Mac and Linux (multi-threaded Windows packing, Oodle and Unreal shaders on macOS and Apple Silicon), bottom-screen stats and in-game overlay pills, Sort on Home, Dot matrix and LCD3x CRT filter looks (including on the companion screen), the `NEW-GAME.md` guide, and graphics, speed, and game fixes (Kirby and the Forgotten Land, EA SPORTS FC 27, Mario Kart 8 Deluxe, Frostbite games, Minecraft Dungeons II, AO Tennis 2, and more).
- **[@davdxpx](https://github.com/davdxpx):** [pnk-crates](https://github.com/davdxpx/pnk-crates) and the `.pnk` signed build kit format (Ed25519 trust, delegation, revocation, and feed verification), [peanuts-kits](https://github.com/davdxpx/peanuts-kits) signed kit catalog with CI validation and rolling releases, [Peanuts Native Builder](https://github.com/davdxpx/peanuts-native-builder), [Mistel](https://github.com/davdxpx/mistel) (`.mncf`), Peanuts Local and Peanuts Online, Controllers and the `.pnc` on-screen controller (with skins and RetroArch/ARMSX2 layouts), CTGP Deluxe and Mod kits, amiibo, Home, Themes and pictures, Game page, Settings, Users and Miis, First-run setup, Frontends, Menu sounds, App updates, Incremental builds, Build queue, Yaz0 in C and `.nsz`/`.xcz` builds, Build kits and shader updates, Cheats, exlaunch code mods and `.pchtxt` patches, Dual-screen launcher, Swap screens, Companions and TV support, GPU driver page, GPU clock floor, audio pacing, Tomodachi Life: Living the Dream, and build and runtime fixes.
- **[@tapionallanaire](https://github.com/tapionallanaire):** 16 game profiles (including Xenoblade Chronicles: Definitive Edition, 2 and 3, Hogwarts Legacy, the Trails series, FANTASY LIFE i, and Batman: Arkham Knight), loading uncompressed NSP and XCI files directly, Guest Vulkan presentation, EGL and OpenGL ES forwarding, Level-5, PH3, Unreal Engine 3, Oodle LZNA/Bitknit, 2K, and RAGE build and archive readers, Android replay CPU optimizations, audio pacing and clock fixes, Windows APK builds, `pr_ready` checks, and game and graphics fixes (DOOM Eternal, Monster Hunter Rise, NBA 2K26, Castlevania: Belmont's Curse, Fire Emblem Engage, and more).

</details>

Everyone who brought code, games and tools to Peanuts Native, with what they made, is in
[CONTRIBUTORS.md](peanuts-docs/project/CONTRIBUTORS.md). The pull requests are named for the larger contributions. Thank you all.

### License

The project is licensed GPL-3.0-or-later. The APK is distributed under GPL-3.0 only, as a whole: its Rust library links the `pnk` crates,
which are GPL-3.0-only. Bundled components keep their own licenses: see `app/NOTICE.md` and `third_party/README.md`.
