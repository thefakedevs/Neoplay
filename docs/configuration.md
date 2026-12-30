# Configuration

The configuration file is `config/Neoplay/config.json`. To apply changes while the server is running, use

```mcfunction
/replay reload
```

## Common settings

| Setting | Description |
| --- | --- |
| `enabled` | Enables automatic recording. |
| `default_encoding` | Default recording format. Accepts `replay_mod`, `flashback`, or `both`. |
| `player_predicate` | Selects players for automatic recording. |
| `chunks` | Configures automatic area recordings. |
| `player_recording_path` | Output directory for player recordings. |
| `chunk_recording_path` | Output directory for area recordings. |
| `allow_downloading_replays` | Enables replay downloads over HTTP. |
| `replay_http_port` | Port for the replay download service. |
| `include_resource_packs` | Includes resource packs in Replay Mod recordings. |
| `recover_unsaved_replays` | Attempts to recover interrupted recordings on the next startup. |
| `cmagic_compat.enabled` | Enables automatic recording for CMagic performances. Off by default. |
| `cmagic_compat.recording_path` | Root directory for automatic CMagic recordings. Defaults to `recordings/cmagic`. |
| `cmagic_compat.file_prefix` | Filename prefix for automatic CMagic recordings. Defaults to `cmagic-`. |

## Default recording format

```json
{
  "default_encoding": "replay_mod"
}
```

- `replay_mod` writes MCPR files.
- `flashback` writes ZIP files.
- `both` writes MCPR and ZIP files.

Dual-format recording uses more CPU, disk space, and I/O. Measure the impact on a test server before enabling it for long-running automatic recordings.

## HTTP downloads

To allow HTTP replay downloads, use

```json
{
  "allow_downloading_replays": true,
  "replay_http_port": 0
}
```

With port `0`, Neoplay selects a port automatically. Use a fixed port if a firewall or reverse proxy needs to route traffic to the download service.

## CMagic integration

Default configuration

```json
{
  "cmagic_compat": {
    "enabled": false,
    "recording_path": "recordings/cmagic",
    "file_prefix": "cmagic-"
  }
}
```

Manage it in-game with

```mcfunction
/replay cmagic enable
/replay cmagic disable
```

Changes are saved and persist across server restarts. Automatic recording applies to new recordings started by CMagic. When a performance ends, existing manual recordings continue independently.
