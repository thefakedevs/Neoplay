# Replay formats

Neoplay supports three recording modes.

## Replay Mod

Set `"default_encoding": "replay_mod"` to save `*.mcpr` files.

- View replays on the server with `/replay view`.
- Download replays with `/replay download`.
- Open files in a client with Replay Mod.
- Include resource packs when configured.

## Flashback

Set `"default_encoding": "flashback"` to save `*.zip` files.

- Record from the server and download the result.
- Save Flashback replay chunks, tick actions, chunk caches, and markers.
- Open the downloaded ZIP in a client with Flashback.

## Dual format

Set `"default_encoding": "both"` to write both formats during the same recording.

Example output

```text
2026-07-10--00-30-00-both-replay_mod.mcpr
2026-07-10--00-30-00-both-flashback.zip
```

`/replay view` opens the MCPR. `/replay download` can retrieve either file. Recovery tracks the two temporary recording paths separately after an unexpected interruption.

## Which format to choose

- For the server-side viewer, choose `replay_mod`.
- For Flashback playback, choose `flashback`.
- To distribute both formats, choose `both`.

Dual format writes the same server packet stream to two formats and requires more resources than recording a single format.

## Automatic CMagic recordings

When CMagic integration is enabled, automatic recordings use the current default format and are stored separately from manual recordings.

The default directory is `recordings/cmagic/<session>/<role>/<name>/`, and the default filename prefix is `cmagic-`.

An example in Replay Mod format

```text
recordings/cmagic/2026-07-10--21-00-00/majo/Dev_<uuid>/cmagic-2026-07-10--21-00-05.mcpr
```
