# Flashback fragment export

`FlashbackExporter` creates a new, self-contained Flashback ZIP around a report tick. It does not use LittleMice, the report plugin, Velocity, a website, or a running Minecraft server.

For capturing a report tick on an active recorder and obtaining that recorder's closed Flashback ZIP, see [Flashback report capture and saved output](flashback-reporting.md).

## API

Kotlin:

```kotlin
val result = FlashbackExporter.export(
    input = Paths.get("match.zip"),
    complaintTick = 10_200L,
    reportId = "report-123",
    output = Paths.get("report-123.zip"),
)
```

Java signature:

```java
public static FlashbackExportResult FlashbackExporter.export(
    Path input,
    long complaintTick,
    String reportId,
    Path output
) throws FlashbackExportException
```

Import `com.miofeather.neoplay.util.flashback.FlashbackExporter`, `FlashbackExportResult`, and `FlashbackExportException`.

The result contains `input`, `output`, `reportId`, `sourceTotalTicks`, `startTick`, `endTick`, `markerTick`, and the derived `durationTicks`.

## Time contract

- The timeline uses 20 ticks per second. Inputs and results are integer ticks; there is no seconds rounding.
- `complaintTick` is zero-based and must be in `0 until sourceTotalTicks`.
- `startTick = max(0, complaintTick - 2400)` (two minutes before).
- `endTick = min(sourceTotalTicks, complaintTick + 1200)` (one minute after).
- The exported range is half-open: `startTick` inclusive, `endTick` exclusive.
- `markerTick = complaintTick - startTick`; `durationTicks = endTick - startTick`.

Call the exporter only after the recorder's save future has completed and the source ZIP is closed. Do not pass a file that is still being written.

## Input requirements

- A readable Neoplay Flashback ZIP with `metadata.json` (at most 16 MiB) and every declared `cN.flashback` entry.
- `total_ticks` must equal the sum of chunk durations. Every included chunk must contain exactly its declared number of `NextTick` actions; snapshots must not contain `NextTick`.
- Every cache reference used by the exported snapshots/timeline must have a corresponding record in `level_chunk_caches/N`. Missing or truncated active references are errors.
- Unknown non-optional actions and external `distantHorizonPaths` are rejected. Optional actions and NeoForge registry snapshots are preserved.
- The automated and real-recording tests use protocol 767 / Minecraft 1.21.1. New modded recordings still require a compatible client, currently Flashback 0.39.10 with Flashback NeoForge Fixed 1.0.27.

The source is opened read-only. The exporter streams chunk and cache payloads and does not extract ZIP entries to arbitrary paths. Validation covers ZIP/action lengths, tick structure, metadata, and active cache references; modded packet payloads remain opaque and are not protocol-decoded, so structural verification is not a substitute for playback in a compatible client.

## Output, errors, and repeated calls

- `output` must be a new path different from `input`; an existing file is never overwritten. Its filesystem must support atomic hard-link publication (NTFS and common Linux filesystems do); otherwise the call fails without publishing a partial file.
- `reportId` must be non-blank, at most 256 characters, and contain no control characters.
- Invalid ticks, corrupt ZIPs, inconsistent metadata, unsupported actions, and missing active cache data throw `FlashbackExportException` with a descriptive message.
- A temporary ZIP is completely written and verified before publication. Failures do not leave a partial ZIP at `output`.
- Repeating a call with the same output path fails. Use a distinct output path for each report; separate outputs receive separate replay UUIDs and report markers.
- Existing markers inside the range are rebased by `-startTick`; markers outside it are omitted. The new report marker wins if an old marker occupies the same tick.

## Manual CLI

The Gradle task runs the same API without the report plugin:

```powershell
.\gradlew.bat flashbackExport `
  -PflashbackInput='F:\recordings\match.zip' `
  -PflashbackTick=10200 `
  -PflashbackReportId='report-123' `
  -PflashbackOutput='F:\exports\report-123.zip'
```

The main class is `com.miofeather.neoplay.util.flashback.FlashbackExportCliKt`; its four arguments are input ZIP, complaint tick, report ID, and output ZIP. A successful call prints `OK: FlashbackExportResult(...)`; invalid input prints `ERROR: ...` and exits nonzero.
