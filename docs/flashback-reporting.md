# Flashback report capture and saved output

This API links a report ID to one concrete Neoplay recording and then exposes that recording's exact Flashback ZIP. It does not use HTTP, a report plugin, a persistent queue, S3, or a second job dispatcher.

## JVM API

The methods are public on `com.miofeather.neoplay.recorder.ReplayRecorder` and are therefore also available on `ChunkRecorder` and `PlayerRecorder` through reflection:

```java
public final FlashbackReportCapture captureFlashbackReport(String reportId);
public final FlashbackMarkerResult markFlashbackReport(FlashbackReportCapture capture);
public final CompletableFuture<FlashbackOutputResult> getFlashbackOutput();
```

Model packages are `com.miofeather.neoplay.util.flashback`:

```java
public final class FlashbackReportCapture {
    public final UUID getRecordingId();
    public final String getReportId();
    public final long getTick();
}

public final class FlashbackOutputResult {
    public final UUID getRecordingId();
    public final FlashbackOutputStatus getStatus();
    public final Path getPath();       // non-null only for SAVED
    public final long getSizeBytes();
    public final String getMessage();
    public final boolean isSaved();
}
```

`FlashbackMarkerResult` is `MARKED`, `ALREADY_MARKED`, or `SOURCE_CLOSED`. `FlashbackOutputStatus` is `SAVED`, `NO_FLASHBACK`, `NOT_STARTED`, `CANCELLED`, `FAILED`, `MISSING`, or `EMPTY`.

The existing exporter remains:

```java
public static FlashbackExportResult FlashbackExporter.export(
    Path input,
    long complaintTick,
    String reportId,
    Path output
) throws FlashbackExportException
```

## Tick contract

- Flashback time is zero-based integer ticks at 20 ticks per second. No wall-clock time, API response time, or `System.currentTimeMillis() / 50` is used.
- The writer's internal `ticks` counts `NextTick` actions, including the service initial `NextTick`. The current available frame is `ticks - 1`, not `ticks`.
- Capture starts at tick 0. A pause does not advance the tick. After close, the last valid capture is `total_ticks - 1`.
- Capture and mark must be called on the Minecraft server thread. They only capture immutable values and enqueue marker data; they do not wait for network or file I/O.
- `captureFlashbackReport` does not write a marker. Repeating the same report ID returns the original immutable capture, even if the recording advances.
- `markFlashbackReport` is called only after the report is accepted. A rejected report is simply never marked or exported.
- Report markers contain only the report ID as their description. They contain no reason, position, secrets, or player data.

`recordingId` is random per recorder. A capture from an earlier match is rejected by a later recorder and cannot mark or export the next match.

## Confirmation, closure, and collisions

- Repeating `markFlashbackReport` for an already confirmed ID returns `ALREADY_MARKED` and does not enqueue another marker.
- If the source starts closing between capture and confirmation, a new confirmation returns `SOURCE_CLOSED` and adds nothing to the full ZIP. The already captured tick may still be used for a separate fragment if that source later reaches `SAVED` and the tick is valid.
- Flashback stores one marker per tick. If different report IDs are confirmed at the same tick, the **last confirmed report wins in the full ZIP**. The single writer executor preserves confirmation order.
- Every accepted ID can still be exported to a distinct fragment with its own marker. In a fragment, `markerTick = complaintTick - startTick`; the new report marker wins a collision at that position.

## Saved Flashback output

`getFlashbackOutput()` does not stop the recorder and never blocks the caller. It may be called on any thread:

- While an active recording is open, its future is pending.
- After `stop(save)` starts, the same future completes only after the writer's save/close task finishes. Calling it before or after `stop` is safe; a second `stop` is neither needed nor permitted.
- `path` is exposed only for `SAVED`, after the complete ZIP exists and is non-empty. Do not pass a pending, cancelled, failed, missing, or empty output to the exporter.

| Status | Meaning |
|---|---|
| `SAVED` | Save and close completed; `path` is the exact Flashback ZIP and `sizeBytes > 0`. |
| `NO_FLASHBACK` | This recorder/writer has no Flashback output, including Replay Mod only. |
| `NOT_STARTED` | Output was requested before the recorder started. |
| `CANCELLED` | `stop(false)` completed without a save/close failure. |
| `FAILED` | Recording, ZIP writing, or closing failed. The original save future can also be exceptional. |
| `MISSING` | Writing completed but no regular output file exists at the final check. |
| `EMPTY` | The output exists but has zero bytes. |

For `CompositeReplayWriter`, `getOutputPath()` keeps its existing server-viewer preference and can still return MCPR in `both` mode. `getFlashbackOutput()` independently selects the concrete `FlashbackWriter`; it never searches a directory or changes an extension.

Capture/mark without Flashback throw `UnsupportedOperationException`. Invalid report IDs throw `IllegalArgumentException`; inactive recorders and wrong-thread capture/mark throw `IllegalStateException`. A capture with the wrong `recordingId` or altered capture values is rejected with `IllegalArgumentException`.

## Calling from `MatchReplayRecording.kt`

The existing integration loads Neoplay optionally with reflection. Add method handles beside its current `start`, `stop`, and `send` handles:

```kotlin
private val recorderClass = create.returnType
private val captureReport = recorderClass.getMethod(
    "captureFlashbackReport",
    String::class.java,
)
private val markReport = recorderClass.getMethod(
    "markFlashbackReport",
    Class.forName("com.miofeather.neoplay.util.flashback.FlashbackReportCapture"),
)
private val flashbackOutput = recorderClass.getMethod("getFlashbackOutput")

fun capture(recorder: Any, reportId: String): Any =
    captureReport.invoke(recorder, reportId)

fun mark(recorder: Any, capture: Any): Any =
    markReport.invoke(recorder, capture)

fun output(recorder: Any): CompletableFuture<*> =
    flashbackOutput.invoke(recorder) as CompletableFuture<*>
```

The match-scoped call sequence is:

```kotlin
// Server thread, before waiting for the report network request.
val capture = api.capture(recorder, reportId)

// Only after the report is accepted; still on the server thread.
val markerResult = api.mark(recorder, capture)

// May be obtained before stop; it is pending until save/close completes.
val output = api.output(recorder)
val save = api.save(recorder)

save.whenComplete { _, saveError ->
    output.whenComplete { result, outputError ->
        if (saveError == null && outputError == null) {
            // Read getStatus/getPath on result and getTick/getRecordingId on capture.
            // Verify that both recordingId values match and status is SAVED.
            // Hand Path + tick + reportId to the existing stage-4 export worker.
        }
    }
}
```

Keep `capture` in the same match/recording scope, not in a global slot used by the next game. Do not call `mark` for a rejected report. `SOURCE_CLOSED` means no full-ZIP marker was added; it does not justify moving the capture to another recorder.

## Export and repeated delivery

After `SAVED`, a worker outside both the Minecraft server thread and Neoplay writer executor calls:

```kotlin
val exported = FlashbackExporter.export(
    input = savedFlashbackPath,
    complaintTick = capture.tick,
    reportId = capture.reportId,
    output = newReportZip,
)
```

The export is blocking I/O. Neoplay deliberately does not run it on the game thread and does not create another dispatcher for it.

For stage 4, deduplicate delivery by `(recordingId, reportId)` before choosing an output path. Neoplay makes repeated capture/mark idempotent, but `FlashbackExporter.export` deliberately refuses to overwrite an existing output. A repeated delivery must reuse the previously completed result or fail explicitly; it must not overwrite the first ZIP or silently create a different report.
