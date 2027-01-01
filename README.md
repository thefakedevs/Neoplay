# Neoplay

Neoplay is a server-side replay recording mod for Minecraft 1.21.1 on NeoForge. It records individual players or fixed areas and can save Replay Mod `.mcpr` replays, Flashback `.zip` replays, or both. It also provides an in-game MCPR viewer and optional replay downloads.

Neoplay ports [ServerReplay by senseiwells](https://github.com/senseiwells/ServerReplay) to NeoForge. It uses NeoForge events, ModDevGradle, access transformers, and `neoforge.mods.toml` metadata. It runs without Fabric Loader, Fabric API, or a server-side compatibility layer.

## SvoCraft

For Minecraft 1.21.1, NeoForge 21.1.211 or later, and Kotlin for Forge 5.x, use the `-all.jar` from the [SvoCraft fork releases](https://github.com/thefakedevs/Neoplay/releases). Stop the server, replace the previous Neoplay JAR in `mods/`, and start the server again.

The SvoCraft build resynchronizes TaCZ gun packs when opening an MCPR and returning to the live game. It writes NeoForge registry snapshots to new Flashback ZIPs and supports seeking while MCPR playback is paused. Use Flashback NeoForge Fixed 1.0.27 to view new ZIPs with modded items. Older ZIPs need a new recording to include these snapshots. Players can use the server's `/replay view` command without installing Neoplay on their clients.

Use `/replay encoding both` to record in both formats. Use `/replay enable` to enable automatic recording on a fresh installation.

## Features

- Record one or more players from the server.
- Record a named, fixed area of chunks.
- Save Replay Mod `.mcpr` files, Flashback `.zip` files, or both.
- Watch saved MCPR replays in-game using `/replay view`.
- Add markers while recording.
- Share optional HTTP download links for MCPR and Flashback ZIP files.
- Get command feedback in English.
- Use optional compatibility with C2ME, Carpet, VMP, Servux, and Syncmatica.
- Use optional CMagic integration to record online majo and operator players when a performance starts and save their recordings when it ends.

## Requirements

- Minecraft `1.21.1`
- NeoForge `21.1.x`
- Java `21`
- [Kotlin for Forge](https://www.curseforge.com/minecraft/mc-mods/kotlin-for-forge) `5.x`

Use the `-all.jar` for server installation. The slim development JAR omits ReplayStudio.

## Installation

1. Build or download `neoplay-<version>-1.21.1-neoforge-all.jar`.
2. Install Kotlin for Forge on the server.
3. Put Neoplay's `-all.jar` in the server's `mods` directory.
4. Start the server to generate `config/Neoplay/config.json`.

By default, recordings are saved to `recordings/players` and `recordings/chunks`.

## Commands

Main commands require permission level `4`.

```mcfunction
/replay enable
/replay disable
/replay reload
/replay status
/replay encoding
/replay mode
/replay encoding replay
/replay encoding replay_mod
/replay encoding flashback
/replay encoding both
/replay cmagic
/replay cmagic enable
/replay cmagic disable
```

Both `/replay encoding` and `/replay mode` show the active default recording format. Changes are saved to `config/Neoplay/config.json` and persist across restarts. `replay` and `replay_mod` both select Replay Mod MCPR output.

Record players

```mcfunction
/replay start players <players>
/replay stop players <players> [save]
/replay stop all [save]
```

Record an area

```mcfunction
/replay start chunks from <fromX> <fromZ> to <toX> <toZ> [in <dimension>] [named <name>]
/replay start chunks around <x> <z> radius <radius> [in <dimension>] [named <name>]
/replay stop chunks named <name> [save]
/replay stop chunks all [save]
```

View or download saved replays

```mcfunction
/replay view players <name> <replay>
/replay view chunks <area> <replay>
/replay view cmagic <session> <role> <name> <replay>
/replay download players <name> <replay>
/replay download chunks <area> <replay>
/replay download cmagic <session> <role> <name> <replay>
```

Add replay markers

```mcfunction
/replay marker add players <players> [marker]
/replay marker add chunks named <name> [marker]
```

During in-game playback, use the commands under `/replay view` to pause, change playback speed, seek, show or hide progress, reset the camera, list markers, or close the replay.

`/replay view` opens MCPR files. Download Flashback ZIPs using `/replay download` and open them in a client with Flashback. The `both` mode saves `*-replay_mod.mcpr` and `*-flashback.zip`.

## Replay Mod

Players can be recorded and can use Neoplay's server-side viewer without installing Replay Mod. Install Replay Mod on the client to open exported MCPR files in its local viewer.

## Compatibility

Neoplay loads optional compatibility mixins when their corresponding mods are present.

- C2ME uses dedicated chunk load and unload hooks.
- Carpet compatibility covers fake player connections and recording view distance.
- VMP compatibility updates the entity tracking range for area recordings.
- Servux and Syncmatica auxiliary packets that cannot be replayed are filtered out.
- CMagic integration is disabled by default. When enabled, it records online majo and operator players from the start of a performance until its end. These recordings go to `recordings/cmagic/<session>/<role>/<name>/` and use the `cmagic-` prefix by default. Use `/replay download cmagic ...` or `/replay view cmagic ...` to access them.

## Configuration

The server generates `config/Neoplay/config.json`. Common settings include

- `enabled` controls automatic recording.
- `default_encoding` accepts `replay_mod`, `flashback`, and `both`. The default is `replay_mod`.
- `player_predicate` selects players for automatic recording.
- `chunks` configures automatic area recordings.
- `chunk_recording_path` and `player_recording_path` set the output directories.
- `replay_http_port` and `allow_downloading_replays` configure HTTP replay downloads.
- `include_resource_packs` controls whether resource packs are included in replay files.
- `cmagic_compat.enabled` enables automatic CMagic recording. The default is off.
- `cmagic_compat.recording_path` defaults to `recordings/cmagic`.
- `cmagic_compat.file_prefix` defaults to `cmagic-`.

Use `/replay reload` after editing the configuration while the server is running.

## Flashback fragment export

`FlashbackExporter` exports a self-contained ZIP with two minutes before a report tick, one minute after it, and a rebased report marker. It can also be run manually with the `flashbackExport` Gradle task; no report plugin is required. See [the export API and time contract](docs/flashback-export.md).

To capture a report ID/tick on an active recorder and later obtain that recorder's exact closed Flashback ZIP, see [Flashback report capture and saved output](docs/flashback-reporting.md).

## Build

On Windows

```powershell
.\gradlew.bat build
```

On Linux or macOS

```bash
./gradlew build
```

Build output goes to `build/libs`. The server artifact is `build/libs/neoplay-<version>-1.21.1-neoforge-all.jar`.

## Documentation site

The root MkDocs configuration builds the English documentation in `docs/`. To preview it locally

```powershell
python -m pip install mkdocs
python -m mkdocs serve
```

Select GitHub Actions as the source in the repository's Pages settings to publish the site with `.github/workflows/docs.yml`.

## Development

- The project uses Kotlin and Java 21.
- NeoForge mod metadata is generated from `src/main/templates/META-INF/neoforge.mods.toml`.
- The `-all.jar` bundles ReplayStudio. Kotlin for Forge supplies the Kotlin runtime.
- Git excludes local build outputs, run directories, recordings, logs, temporary upstream checkouts, and workspace metadata.

## License

Neoplay is licensed under the MIT License. It includes code from senseiwells' ServerReplay, which is also licensed under the MIT License.
