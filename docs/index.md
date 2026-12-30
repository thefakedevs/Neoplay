# Neoplay

Neoplay is a server-side replay recording mod for Minecraft 1.21.1 and NeoForge 21.1.x, ported from senseiwells' ServerReplay. It uses native NeoForge APIs and runs without Fabric Loader, Fabric API, or a runtime compatibility layer.

It records players and fixed chunk areas on the server, with support for Replay Mod MCPR, Flashback ZIP, or both.

## Features

- Record players without requiring them to install a replay client.
- Record fixed areas for events, builds, and redstone machines.
- Open Replay Mod `.mcpr` files in-game using `/replay view`.
- Download Flashback `.zip` files using `/replay download` and open them in Flashback.
- Save both formats at once with the `both` recording mode.
- Add markers, query recording status, and recover recordings after an unexpected shutdown.
- Use compatibility integrations for C2ME, Carpet, VMP, Servux, and Syncmatica.

## Playback support

The server's `/replay view` command opens Replay Mod MCPR files. Download Flashback ZIP files and open them on a client with Flashback.

## Quick start

1. Install Minecraft 1.21.1, NeoForge 21.1.x, and Kotlin for Forge 5.x.
2. Place `neoplay-<version>-1.21.1-neoforge-all.jar` in the server's `mods` directory.
3. Start the server to generate the configuration.
4. Give your test account operator permission level 4.
5. Run `/replay start players <player>` to start recording.
6. Run `/replay stop players <player>` to stop and save.

Open the saved MCPR with `/replay view players <player> <replay>`. Use Tab to select the player directory and replay name.
