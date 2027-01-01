package com.miofeather.neoplay.util.flashback

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists

class FlashbackExporterTest {
    @TempDir
    lateinit var tempDir: Path

    private lateinit var longRecording: Path
    private lateinit var shortRecording: Path

    @BeforeEach
    fun createFixtures() {
        this.longRecording = this.tempDir.resolve("long-12000.zip")
        this.shortRecording = this.tempDir.resolve("short-300.zip")
        FlashbackTestSupport.createSynthetic(this.longRecording, 12000)
        FlashbackTestSupport.createSynthetic(this.shortRecording, 300)
    }

    @Test
    fun complaintAtEightThirtyHasExactBoundsAndState() {
        val sourceHash = FlashbackTestSupport.sha256(this.longRecording)
        val output = this.tempDir.resolve("report-8-30.zip")
        val result = FlashbackExporter.export(this.longRecording, 10200, "report-8:30", output)

        assertEquals(7800L, result.startTick)
        assertEquals(11400L, result.endTick)
        assertEquals(3600L, result.durationTicks)
        assertEquals(2400L, result.markerTick)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(this.longRecording))

        val original = FlashbackTestSupport.readReplay(this.longRecording)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(3600, exported.totalTicks)
        assertEquals(3600, exported.nextTickCount())
        assertEquals("report-8:30", exported.marker(2400))
        assertStateEquals(original, 7800, exported, 0)
        assertStateEquals(original, 10200, exported, 2400)
        assertStateEquals(original, 11399, exported, 3599)
        assertTrue(exported.chunks.single().snapshot.any {
            it.id.endsWith("/game_packet") && it.payload.toString(Charsets.UTF_8) == "trailing-6000"
        })
        assertTrue(exported.chunks.single().timeline.none { it.localTick >= 3600 })
    }

    @Test
    fun exportCrosses6000BoundaryWithoutStateJump() {
        val output = this.tempDir.resolve("boundary-6300.zip")
        val result = FlashbackExporter.export(this.longRecording, 6300, "boundary-report", output)

        assertEquals(3900L, result.startTick)
        assertEquals(7500L, result.endTick)
        assertEquals(3600L, result.durationTicks)
        assertEquals(2400L, result.markerTick)

        val original = FlashbackTestSupport.readReplay(this.longRecording)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(listOf(2100, 1500), exported.chunks.map { it.duration })
        assertEquals(3600, exported.nextTickCount())
        assertStateEquals(original, 3900, exported, 0)
        assertStateEquals(original, 5999, exported, 2099)
        assertStateEquals(original, 6000, exported, 2100)
        assertStateEquals(original, 6300, exported, 2400)
        assertStateEquals(original, 7499, exported, 3599)

        // The source trailing action belongs to the next tick and must survive only when
        // playback continues into the next output chunk.
        assertTrue(exported.chunks[0].timeline.any { it.localTick == 2100 && it.id.endsWith("/game_packet") })
        assertTrue(exported.chunks[1].timeline.none { it.localTick >= 1500 })
    }

    @Test
    fun startExactlyAtBoundaryKeepsPreviousTrailingInFirstTimeline() {
        val output = this.tempDir.resolve("boundary-start-6000.zip")
        val result = FlashbackExporter.export(this.longRecording, 8400, "boundary-start", output)
        assertEquals(6000L, result.startTick)
        assertEquals(9600L, result.endTick)
        assertEquals(2400L, result.markerTick)

        val original = FlashbackTestSupport.readReplay(this.longRecording)
        val exported = FlashbackTestSupport.readReplay(output)
        val chunk = exported.chunks.single()
        assertEquals(3600, chunk.duration)
        assertTrue(chunk.snapshot.none {
            it.id.endsWith("/game_packet") && it.payload.toString(Charsets.UTF_8) == "trailing-6000"
        })
        assertTrue(chunk.timeline.any {
            it.localTick == 0 && it.id.endsWith("/game_packet") && it.payload.toString(Charsets.UTF_8) == "trailing-6000"
        })
        assertStateEquals(original, 6000, exported, 0)
        assertStateEquals(original, 6001, exported, 1)
        assertStateEquals(original, 8400, exported, 2400)
    }

    @Test
    fun precedingTrailingRemapsDifferentActionOrdinals() {
        val source = this.tempDir.resolve("different-action-tables.zip")
        FlashbackTestSupport.createSynthetic(source, 12000, reverseFirstChunkActions = true)
        val output = this.tempDir.resolve("different-action-tables-output.zip")
        FlashbackExporter.export(source, 10200, "ordinal-remap", output)

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertStateEquals(original, 7800, exported, 0)
        assertStateEquals(original, 10200, exported, 2400)
        assertTrue(exported.chunks.single().snapshot.any {
            it.id.endsWith("/game_packet") && it.payload.toString(Charsets.UTF_8) == "trailing-6000"
        })
    }

    @Test
    fun complaintAtZeroAndLastTickHaveNoOffByOne() {
        val zeroOutput = this.tempDir.resolve("zero.zip")
        val zero = FlashbackExporter.export(this.longRecording, 0, "zero", zeroOutput)
        assertEquals(0L, zero.startTick)
        assertEquals(1200L, zero.endTick)
        assertEquals(0L, zero.markerTick)

        val lastOutput = this.tempDir.resolve("last.zip")
        val last = FlashbackExporter.export(this.longRecording, 11999, "last", lastOutput)
        assertEquals(9599L, last.startTick)
        assertEquals(12000L, last.endTick)
        assertEquals(2401L, last.durationTicks)
        assertEquals(2400L, last.markerTick)

        val original = FlashbackTestSupport.readReplay(this.longRecording)
        val exported = FlashbackTestSupport.readReplay(lastOutput)
        assertEquals(2401, exported.nextTickCount())
        assertStateEquals(original, 9599, exported, 0)
        assertStateEquals(original, 11999, exported, 2400)
        assertTrue(exported.chunks.single().timeline.none { it.localTick >= 2401 })
    }

    @Test
    fun veryShortRecordingIsClampedAndDropsTrailingActions() {
        val output = this.tempDir.resolve("very-short.zip")
        val result = FlashbackExporter.export(this.shortRecording, 100, "short-report", output)

        assertEquals(0L, result.startTick)
        assertEquals(300L, result.endTick)
        assertEquals(300L, result.durationTicks)
        assertEquals(100L, result.markerTick)

        val original = FlashbackTestSupport.readReplay(this.shortRecording)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(300, exported.nextTickCount())
        assertEquals("short-report", exported.marker(100))
        assertStateEquals(original, 0, exported, 0)
        assertStateEquals(original, 100, exported, 100)
        assertStateEquals(original, 299, exported, 299)
        assertTrue(exported.chunks.single().timeline.none { it.localTick >= 300 })
    }

    @Test
    fun twoReportsAreIndependentAndRepeatCannotOverwrite() {
        val sourceHash = FlashbackTestSupport.sha256(this.longRecording)
        val firstPath = this.tempDir.resolve("first-report.zip")
        val secondPath = this.tempDir.resolve("second-report.zip")
        FlashbackExporter.export(this.longRecording, 6300, "first-id", firstPath)
        FlashbackExporter.export(this.longRecording, 6400, "second-id", secondPath)

        val first = FlashbackTestSupport.readReplay(firstPath)
        val second = FlashbackTestSupport.readReplay(secondPath)
        assertEquals("first-id", first.marker(2400))
        assertEquals("second-id", second.marker(2400))
        assertNotEquals(first.metadata["uuid"], second.metadata["uuid"])
        assertNotEquals(FlashbackTestSupport.sha256(firstPath), FlashbackTestSupport.sha256(secondPath))
        assertEquals(sourceHash, FlashbackTestSupport.sha256(this.longRecording))

        val firstHash = FlashbackTestSupport.sha256(firstPath)
        assertThrows(FlashbackExportException::class.java) {
            FlashbackExporter.export(this.longRecording, 6300, "first-id", firstPath)
        }
        assertEquals(firstHash, FlashbackTestSupport.sha256(firstPath))
    }

    @Test
    fun markersAreRebasedAndReportWinsSameTickCollision() {
        val source = this.tempDir.resolve("markers.zip")
        FlashbackTestSupport.createSynthetic(
            source,
            12000,
            markers = mapOf(100 to "outside-before", 3900 to "at-start", 6300 to "old-complaint", 7500 to "outside-end"),
        )
        val output = this.tempDir.resolve("markers-output.zip")
        FlashbackExporter.export(source, 6300, "new-complaint", output)

        val exported = FlashbackTestSupport.readReplay(output)
        val markers = exported.metadata["markers"]!!.jsonObject
        assertEquals(setOf("0", "2400"), markers.keys)
        assertEquals("at-start", markers["0"]!!.jsonObject["description"]!!.jsonPrimitive.content)
        assertEquals("new-complaint", exported.marker(2400))
    }

    @Test
    fun invalidInputsAndCorruptedZipFailWithoutPartialOutput() {
        expectFailure(this.tempDir.resolve("negative.zip")) {
            FlashbackExporter.export(this.shortRecording, -1, "negative", this.tempDir.resolve("negative.zip"))
        }
        expectFailure(this.tempDir.resolve("at-end.zip")) {
            FlashbackExporter.export(this.shortRecording, 300, "at-end", this.tempDir.resolve("at-end.zip"))
        }
        expectFailure(this.tempDir.resolve("past-end.zip")) {
            FlashbackExporter.export(this.shortRecording, 301, "past-end", this.tempDir.resolve("past-end.zip"))
        }
        expectFailure(this.tempDir.resolve("blank-id.zip")) {
            FlashbackExporter.export(this.shortRecording, 100, " ", this.tempDir.resolve("blank-id.zip"))
        }

        val corrupted = this.tempDir.resolve("corrupted.zip")
        Files.writeString(corrupted, "this is not a ZIP archive")
        val corruptedHash = FlashbackTestSupport.sha256(corrupted)
        val corruptedOutput = this.tempDir.resolve("corrupted-output.zip")
        expectFailure(corruptedOutput) {
            FlashbackExporter.export(corrupted, 100, "corrupted", corruptedOutput)
        }
        assertEquals(corruptedHash, FlashbackTestSupport.sha256(corrupted))

        val existing = this.tempDir.resolve("existing.zip")
        Files.writeString(existing, "do not replace")
        assertThrows(FlashbackExportException::class.java) {
            FlashbackExporter.export(this.shortRecording, 100, "existing", existing)
        }
        assertEquals("do not replace", Files.readString(existing))
        assertThrows(FlashbackExportException::class.java) {
            FlashbackExporter.export(this.shortRecording, 100, "same", this.shortRecording)
        }
    }

    @Test
    fun missingActiveCacheFailsAndPreservesSource() {
        val broken = this.tempDir.resolve("missing-cache.zip")
        FlashbackTestSupport.rewriteWithoutEntry(this.longRecording, broken, "level_chunk_caches/0")
        val brokenHash = FlashbackTestSupport.sha256(broken)
        val output = this.tempDir.resolve("missing-cache-output.zip")

        val error = expectFailure(output) {
            FlashbackExporter.export(broken, 6300, "missing-cache", output)
        }
        assertTrue(error.message!!.contains("cache", ignoreCase = true))
        assertEquals(brokenHash, FlashbackTestSupport.sha256(broken))
        assertFalse(output.exists())
    }

    @Test
    fun truncatedActiveCacheFailsDuringWriteAndCleansTemporaryFiles() {
        val broken = this.tempDir.resolve("truncated-cache.zip")
        FlashbackTestSupport.rewriteWithTruncatedEntry(this.longRecording, broken, "level_chunk_caches/0")
        val brokenHash = FlashbackTestSupport.sha256(broken)
        val output = this.tempDir.resolve("truncated-cache-output.zip")

        expectFailure(output) {
            FlashbackExporter.export(broken, 6300, "truncated-cache", output)
        }
        assertEquals(brokenHash, FlashbackTestSupport.sha256(broken))
        assertTrue(Files.list(this.tempDir).use { paths -> paths.noneMatch { it.fileName.toString().startsWith(".neoplay-export-") } })
    }

    @Test
    fun cacheIsCompactedAndEveryReferenceIsRemapped() {
        val source = this.tempDir.resolve("cache-compaction.zip")
        FlashbackTestSupport.createCacheCompactionFixture(source)
        val sourceHash = FlashbackTestSupport.sha256(source)
        val output = this.tempDir.resolve("cache-compacted-output.zip")
        FlashbackExporter.export(source, 100, "compact", output)

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(setOf(0, 1), exported.cache.keys)
        assertEquals(original.cache[0]!!.toList(), exported.cache[0]!!.toList())
        assertEquals(original.cache[10001]!!.toList(), exported.cache[1]!!.toList())
        assertStateEquals(original, 0, exported, 0)
        assertStateEquals(original, 100, exported, 100)
        assertStateEquals(original, 299, exported, 299)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(source))
    }

    @Test
    fun concurrentExportsToSamePathHaveOneWinner() {
        val sourceHash = FlashbackTestSupport.sha256(this.shortRecording)
        val output = this.tempDir.resolve("concurrent.zip")
        val executor = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        try {
            val tasks = listOf("concurrent-a", "concurrent-b").map { reportId ->
                executor.submit<FlashbackExportResult> {
                    ready.countDown()
                    start.await()
                    FlashbackExporter.export(this.shortRecording, 100, reportId, output)
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val outcomes = tasks.map { runCatching { it.get(30, TimeUnit.SECONDS) } }
            assertEquals(1, outcomes.count { it.isSuccess })
            assertEquals(1, outcomes.count { it.isFailure })
            assertTrue(output.exists())
            val exported = FlashbackTestSupport.readReplay(output)
            assertTrue(exported.marker(100) in setOf("concurrent-a", "concurrent-b"))
            assertEquals(sourceHash, FlashbackTestSupport.sha256(this.shortRecording))
            assertTrue(Files.list(this.tempDir).use { paths -> paths.noneMatch { it.fileName.toString().startsWith(".neoplay-export-") } })
        } finally {
            executor.shutdownNow()
        }
    }

    private fun expectFailure(output: Path, block: () -> Unit): FlashbackExportException {
        val error = assertThrows(FlashbackExportException::class.java, block)
        assertFalse(output.exists(), "Partial output must not exist: $output")
        return error
    }

    private fun assertStateEquals(original: TestReplay, originalTick: Int, exported: TestReplay, exportedTick: Int) {
        val expected = original.stateAt(originalTick)
        val actual = exported.stateAt(exportedTick)
        assertEquals(expected, actual, "State mismatch: original tick $originalTick vs export tick $exportedTick")
    }

    private fun TestReplay.nextTickCount(): Int = this.chunks.sumOf { chunk -> chunk.timeline.count { it.nextTick } }

    private fun TestReplay.marker(tick: Int): String =
        this.metadata["markers"]!!.jsonObject[tick.toString()]!!.jsonObject["description"]!!.jsonPrimitive.content
}
