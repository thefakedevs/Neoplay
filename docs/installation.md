# Installation and dependencies

## Requirements

- Minecraft `1.21.1`
- NeoForge `21.1.x`
- Java `21`
- Kotlin for Forge `5.x`

Neoplay runs on the server. Players can be recorded without installing Replay Mod or Flashback.

## Choose a JAR

Use this artifact for server installation

```text
neoplay-<version>-1.21.1-neoforge-all.jar
```

The `-all.jar` bundles ReplayStudio. The slim development JAR requires ReplayStudio on the classpath.

Keep the Kotlin runtime in Kotlin for Forge to avoid conflicting Kotlin package exports in the Java module layer.

## Installation steps

1. Install a NeoForge server for Minecraft 1.21.1.
2. Install Kotlin for Forge.
3. Place Neoplay's `-all.jar` in `mods`.
4. Start the server once to generate the configuration.
5. Set recording directories, the download port, and the default format in `config/Neoplay/config.json`.
6. Run `/replay reload` or restart the server.

## Default paths

| Purpose | Path |
| --- | --- |
| Configuration | `config/Neoplay/config.json` |
| Player recordings | `recordings/players` |
| Area recordings | `recordings/chunks` |
