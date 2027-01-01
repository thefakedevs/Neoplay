package com.miofeather.neoplay.util.flashback

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.Paths

/** Enabled explicitly with NEOPLAY_TEST_REAL_RECORDING, NEOPLAY_TEST_MULTI_RECORDING and NEOPLAY_TEST_LONG_RECORDING. */
class FlashbackExporterRealRecordingTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun realArenaStartOfShortMatch() {
        val source = requiredPath("NEOPLAY_TEST_REAL_RECORDING")
        val sourceHash = FlashbackTestSupport.sha256(source)
        val output = this.tempDir.resolve("real-800.zip")
        val result = FlashbackExporter.export(source, 800, "real-800", output)

        assertEquals(0L, result.startTick)
        assertEquals(2000L, result.endTick)
        assertEquals(2000L, result.durationTicks)
        assertEquals(800L, result.markerTick)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(source))

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(3426, original.totalTicks)
        assertEquals(2000, exported.totalTicks)
        assertStateEquals(original, 0, exported, 0)
        assertStateEquals(original, 800, exported, 800)
        assertStateEquals(original, 1999, exported, 1999)
    }

    @Test
    fun realArenaTwentySecondsBeforeEnd() {
        val source = requiredPath("NEOPLAY_TEST_REAL_RECORDING")
        val sourceHash = FlashbackTestSupport.sha256(source)
        val output = this.tempDir.resolve("real-3026.zip")
        val result = FlashbackExporter.export(source, 3026, "real-3026", output)

        assertEquals(626L, result.startTick)
        assertEquals(3426L, result.endTick)
        assertEquals(2800L, result.durationTicks)
        assertEquals(2400L, result.markerTick)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(source))

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(2800, exported.totalTicks)
        assertStateEquals(original, 626, exported, 0)
        assertStateEquals(original, 3026, exported, 2400)
        assertStateEquals(original, 3425, exported, 2799)
        assertTrue(exported.chunks.single().timeline.none { it.localTick >= 2800 })
    }

    @Test
    fun realMultiChunkRecordingKeepsSeekSnapshots() {
        val source = requiredPath("NEOPLAY_TEST_MULTI_RECORDING")
        val sourceHash = FlashbackTestSupport.sha256(source)
        val output = this.tempDir.resolve("real-multi.zip")
        val result = FlashbackExporter.export(source, 100, "real-multi", output)

        assertEquals(0L, result.startTick)
        assertEquals(113L, result.endTick)
        assertEquals(113L, result.durationTicks)
        assertEquals(100L, result.markerTick)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(source))

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(listOf(44, 69), exported.chunks.map { it.duration })
        assertStateEquals(original, 0, exported, 0)
        assertStateEquals(original, 44, exported, 44)
        assertStateEquals(original, 100, exported, 100)
        assertStateEquals(original, 112, exported, 112)
        assertTrue(exported.chunks.all { chunk -> chunk.snapshot.any { it.id.endsWith("neoforge_registry_snapshot_v1_optional") } })
    }

    @Test
    fun realLongComplaintAtEightThirty() {
        val source = requiredPath("NEOPLAY_TEST_LONG_RECORDING")
        val sourceHash = FlashbackTestSupport.sha256(source)
        val output = this.tempDir.resolve("real-long-10200.zip")
        val result = FlashbackExporter.export(source, 10200, "real-long-10200", output)

        assertEquals(7800L, result.startTick)
        assertEquals(11400L, result.endTick)
        assertEquals(3600L, result.durationTicks)
        assertEquals(2400L, result.markerTick)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(source))

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(12052, original.totalTicks)
        assertEquals(3600, exported.totalTicks)
        assertStateEquals(original, 7800, exported, 0)
        assertStateEquals(original, 10200, exported, 2400)
        assertStateEquals(original, 11399, exported, 3599)
    }

    @Test
    fun realLongCrosses6000Boundary() {
        val source = requiredPath("NEOPLAY_TEST_LONG_RECORDING")
        val sourceHash = FlashbackTestSupport.sha256(source)
        val output = this.tempDir.resolve("real-long-6300.zip")
        val result = FlashbackExporter.export(source, 6300, "real-long-6300", output)

        assertEquals(3900L, result.startTick)
        assertEquals(7500L, result.endTick)
        assertEquals(3600L, result.durationTicks)
        assertEquals(2400L, result.markerTick)
        assertEquals(sourceHash, FlashbackTestSupport.sha256(source))

        val original = FlashbackTestSupport.readReplay(source)
        val exported = FlashbackTestSupport.readReplay(output)
        assertEquals(listOf(2100, 1500), exported.chunks.map { it.duration })
        assertStateEquals(original, 3900, exported, 0)
        assertStateEquals(original, 5999, exported, 2099)
        assertStateEquals(original, 6000, exported, 2100)
        assertStateEquals(original, 6300, exported, 2400)
        assertStateEquals(original, 7499, exported, 3599)
    }

    private fun requiredPath(variable: String): Path {
        val value = System.getenv(variable)
        assumeTrue(!value.isNullOrBlank(), "$variable is not set; real-recording test skipped")
        val path = Paths.get(value)
        assumeTrue(java.nio.file.Files.isRegularFile(path), "$variable does not point to a file: $path")
        return path
    }

    private fun assertStateEquals(original: TestReplay, originalTick: Int, exported: TestReplay, exportedTick: Int) {
        assertEquals(
            original.stateAt(originalTick),
            exported.stateAt(exportedTick),
            "Real state mismatch: original tick $originalTick vs export tick $exportedTick",
        )
    }
}
