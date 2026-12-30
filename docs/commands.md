# Commands

Top-level commands require permission level `4`.

## Administration

```mcfunction
/replay enable
/replay disable
/replay reload
/replay status
```

`/replay status` reports active recordings, their durations, and file sizes.

## CMagic integration

```mcfunction
/replay cmagic
/replay cmagic status
/replay cmagic enable
/replay cmagic disable
```

CMagic integration is disabled by default. When enabled, Neoplay starts recording online majo and operator players at the start of a performance. It stops and saves those recordings when the performance ends.

## Recording formats

```mcfunction
/replay encoding
/replay mode
/replay encoding replay
/replay encoding replay_mod
/replay encoding flashback
/replay encoding both
/replay mode replay
/replay mode replay_mod
/replay mode flashback
/replay mode both
```

- `replay_mod` saves MCPR files that `/replay view` can open.
- `replay` is an alias for `replay_mod`.
- `flashback` saves ZIP files for playback in Flashback. Use `/replay download` to retrieve them.
- `both` writes MCPR and ZIP files. The server-side viewer opens the MCPR.

Run `/replay encoding` or `/replay mode` without arguments to show the current format. Changes are saved to `config/Neoplay/config.json`, persist across restarts, and apply to new recordings.

## Player recordings

```mcfunction
/replay start players <players>
/replay stop players <players> [save]
/replay stop all [save]
```

`save` defaults to `true`. Set it to `false` to discard the recording when it stops.

## Area recordings

```mcfunction
/replay start chunks from <fromX> <fromZ> to <toX> <toZ>
/replay start chunks from <fromX> <fromZ> to <toX> <toZ> in <dimension>
/replay start chunks from <fromX> <fromZ> to <toX> <toZ> in <dimension> named <name>
/replay start chunks around <x> <z> radius <radius>
/replay start chunks around <x> <z> radius <radius> in <dimension>
/replay start chunks around <x> <z> radius <radius> in <dimension> named <name>
/replay stop chunks named <name> [save]
/replay stop chunks all [save]
```

Enter positions and radii in Minecraft chunks.

## Viewing and downloading

```mcfunction
/replay view players <name> <replay>
/replay view chunks <area> <replay>
/replay view cmagic <session> <role> <name> <replay>
/replay download players <name> <replay>
/replay download chunks <area> <replay>
/replay download cmagic <session> <role> <name> <replay>
```

Use `/replay view` for MCPR files and `/replay download` to retrieve Flashback ZIP files.

Automatic CMagic recordings are stored separately and use the dedicated `cmagic` commands. The default directory layout is

```text
recordings/cmagic/<session>/<role>/<name>/
```

## Markers

```mcfunction
/replay marker add players <players> [marker]
/replay marker add chunks named <name> [marker]
```

Markers are saved with the current recording in both Replay Mod and Flashback formats.
