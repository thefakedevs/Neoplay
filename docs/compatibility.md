# Compatibility

Neoplay targets NeoForge 1.21.1 and includes optional integrations. Each compatibility mixin loads only when its corresponding mod is installed.

## C2ME

C2ME changes how the server processes chunks. Neoplay adapts its chunk load, unload, and recording initialization hooks to avoid unsafe access to server state during asynchronous work.

To verify the integration

1. Install C2ME and Neoplay.
2. Start an area recording.
3. Move quickly, teleport, or load new chunks.
4. Stop the recording and check that the expected MCPR and ZIP files were saved.

## Carpet

Neoplay handles recording for Carpet's fake player connections and view distance updates.

## VMP

When VMP manages entity tracking, Neoplay updates the entity tracking range for area recordings.

## Servux and Syncmatica

These mods send auxiliary packets to clients. Neoplay filters packets that cannot be replayed to avoid encoding failures.

## CMagic

CMagic integration is disabled by default. Enable it with `/replay cmagic enable` or `cmagic_compat.enabled`.

Once enabled, Neoplay listens for CMagic's `OperaEvent.PerformStateChangeEvent` events.

- A transition from idle to performing starts recording online majo and operator players.
- A transition back to idle stops and saves those automatic recordings.
- Players with an existing manual recording are skipped. Their recording continues independently.

Automatic recordings go to `recordings/cmagic/<session>/<role>/<name>/`. Their default filename prefix is `cmagic-`.

```mcfunction
/replay view cmagic <session> <role> <name> <replay>
/replay download cmagic <session> <role> <name> <replay>
```

## Troubleshooting

Include the following information when reporting compatibility issues.

1. `latest.log`
2. `debug.log`
3. Neoplay version
4. NeoForge version
5. The server's mod list
6. Recording format (`replay_mod`, `flashback`, or `both`)
7. For automatic CMagic recordings, the session name, role, and player directory

For a playback error, include the file extension. The server-side viewer expects an MCPR file. Flashback ZIP files open in a client with Flashback.
