package com.miofeather.neoplay.writer.flashback

import com.miofeather.neoplay.recorder.ReplayRecorder
import com.miofeather.neoplay.util.flashback.FlashbackExportException
import com.miofeather.neoplay.util.flashback.FlashbackExporter
import com.miofeather.neoplay.util.flashback.FlashbackMeta
import com.miofeather.neoplay.util.flashback.FlashbackMarkerResult
import com.miofeather.neoplay.util.flashback.FlashbackOutputResult
import com.miofeather.neoplay.util.flashback.FlashbackOutputStatus
import com.miofeather.neoplay.util.flashback.FlashbackReportCapture
import com.miofeather.neoplay.util.flashback.FlashbackTestSupport
import com.miofeather.neoplay.util.flashback.TestReplay
import com.miofeather.neoplay.writer.CompositeReplayWriter
import com.miofeather.neoplay.writer.ReplayWriter
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.core.RegistryAccess
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.protocol.Packet
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.exists

class FlashbackReportIntegrationTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun realWriterKeepsCapturedTicksAcrossDelayPauseBoundaryAndExport() {
        val recordingId = UUID.randomUUID()
        val paused = AtomicBoolean(false)
        val recorder = recorder(recordingId, paused)
        val executor = Executors.newSingleThreadExecutor()
        val blockerStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        executor.execute {
            blockerStarted.countDown()
            release.await()
        }
        assertTrue(blockerStarted.await(10, TimeUnit.SECONDS))
        val path = this.tempDir.resolve("delayed-flashback")
        val writer = newWriter(path, recorder, recordingId, executor)

        try {
            val outputFuture = writer.getFlashbackOutput()
            val start = captureAndMark(writer, "start")
            assertEquals(0L, start.tick)

            writer.tick()
            val first = captureAndMark(writer, "first")
            assertEquals(1L, first.tick)

            writer.tick()
            val pausedCapture = captureAndMark(writer, "paused")
            assertEquals(2L, pausedCapture.tick)
            paused.set(true)
            repeat(3) { writer.tick() }
            val duringPause = writer.captureFlashbackReport("during-pause-not-accepted")
            assertEquals(2L, duringPause.tick)
            paused.set(false)

            repeat(5998) { writer.tick() }
            val boundary = captureAndMark(writer, "boundary-6000")
            assertEquals(6000L, boundary.tick)
            writer.tick()
            val last = captureAndMark(writer, "last-6001")
            assertEquals(6001L, last.tick)
            val late = writer.captureFlashbackReport("late-not-accepted")

            val saveFuture = writer.close(0L, true)
            assertEquals(FlashbackMarkerResult.SOURCE_CLOSED, writer.markFlashbackReport(late))
            assertFalse(saveFuture.isDone)
            assertFalse(outputFuture.isDone)
            assertFalse(writer.getOutputPath().exists())

            release.countDown()
            val savedSize = saveFuture.get(120, TimeUnit.SECONDS)
            val output = outputFuture.get(120, TimeUnit.SECONDS)
            assertEquals(FlashbackOutputStatus.SAVED, output.status)
            assertEquals(recordingId, output.recordingId)
            assertEquals(writer.getOutputPath(), output.path)
            assertTrue(output.sizeBytes > 0L)
            assertEquals(output.sizeBytes, savedSize)

            val source = checkNotNull(output.path)
            val sourceHash = FlashbackTestSupport.sha256(source)
            val original = FlashbackTestSupport.readReplay(source)
            assertEquals(6002, original.totalTicks)
            assertEquals(listOf(6000, 2), original.chunks.map { it.duration })
            assertEquals(6002, original.chunks.sumOf { chunk -> chunk.timeline.count { it.nextTick } })
            assertEquals(setOf("0", "1", "2", "6000", "6001"), original.metadata["markers"]!!.jsonObject.keys)
            val captures = listOf(start, first, pausedCapture, boundary, last)
            for (capture in captures) {
                assertEquals(capture.reportId, original.marker(capture.tick.toInt()))
                val fragmentPath = this.tempDir.resolve("export-${capture.reportId}.zip")
                val result = FlashbackExporter.export(
                    source,
                    capture.tick,
                    capture.reportId,
                    fragmentPath,
                )
                assertEquals(capture.tick - result.startTick, result.markerTick)
                val fragment = FlashbackTestSupport.readReplay(fragmentPath)
                assertEquals(capture.reportId, fragment.marker(result.markerTick.toInt()))
                assertEquals(
                    original.stateAt(capture.tick.toInt()),
                    fragment.stateAt(result.markerTick.toInt()),
                    "State differs at captured tick ${capture.tick}",
                )
            }
            assertEquals(sourceHash, FlashbackTestSupport.sha256(source))
            preserveCopy(source, "Neoplay-Stage4a-Long.zip")
            for (capture in captures) {
                preserveCopy(
                    this.tempDir.resolve("export-${capture.reportId}.zip"),
                    "long-${capture.tick}.zip",
                )
            }
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun sameTickRepeatRejectedAndNextRecordingAreIsolated() {
        val firstId = UUID.randomUUID()
        val firstRecorder = recorder(firstId, AtomicBoolean(false))
        val firstExecutor = Executors.newSingleThreadExecutor()
        val firstWriter = newWriter(this.tempDir.resolve("first"), firstRecorder, firstId, firstExecutor)
        try {
            val reportA = firstWriter.captureFlashbackReport("report-a")
            val reportB = firstWriter.captureFlashbackReport("report-b")
            assertEquals(reportA.tick, reportB.tick)
            assertEquals(FlashbackMarkerResult.MARKED, firstWriter.markFlashbackReport(reportA))
            assertEquals(FlashbackMarkerResult.MARKED, firstWriter.markFlashbackReport(reportB))
            firstWriter.tick()
            assertEquals(reportA, firstWriter.captureFlashbackReport("report-a"))
            assertEquals(FlashbackMarkerResult.ALREADY_MARKED, firstWriter.markFlashbackReport(reportA))
            firstWriter.captureFlashbackReport("rejected")

            firstWriter.close(0L, true).get(60, TimeUnit.SECONDS)
            val firstOutput = firstWriter.getFlashbackOutput().get(60, TimeUnit.SECONDS)
            val firstPath = checkNotNull(firstOutput.path)
            val firstHash = FlashbackTestSupport.sha256(firstPath)
            preserveCopy(firstPath, "same-tick-full.zip")
            val full = FlashbackTestSupport.readReplay(firstPath)
            assertEquals(setOf("0"), full.metadata["markers"]!!.jsonObject.keys)
            assertEquals("report-b", full.marker(0))

            for (capture in listOf(reportA, reportB)) {
                val fragmentPath = this.tempDir.resolve("fragment-${capture.reportId}.zip")
                FlashbackExporter.export(firstPath, capture.tick, capture.reportId, fragmentPath)
                assertEquals(capture.reportId, FlashbackTestSupport.readReplay(fragmentPath).marker(0))
                preserveCopy(fragmentPath, "same-tick-${capture.reportId}.zip")
            }
            val repeatPath = this.tempDir.resolve("fragment-report-a.zip")
            assertThrows(FlashbackExportException::class.java) {
                FlashbackExporter.export(firstPath, reportA.tick, reportA.reportId, repeatPath)
            }
            assertEquals(firstHash, FlashbackTestSupport.sha256(firstPath))

            val secondId = UUID.randomUUID()
            val secondRecorder = recorder(secondId, AtomicBoolean(false))
            val secondExecutor = Executors.newSingleThreadExecutor()
            val secondWriter = newWriter(this.tempDir.resolve("second"), secondRecorder, secondId, secondExecutor)
            try {
                assertThrows(IllegalArgumentException::class.java) { secondWriter.markFlashbackReport(reportA) }
                val next = captureAndMark(secondWriter, "next-match")
                assertNotEquals(firstId, next.recordingId)
                secondWriter.close(0L, true).get(60, TimeUnit.SECONDS)
                val secondOutput = secondWriter.getFlashbackOutput().get(60, TimeUnit.SECONDS)
                val secondPath = checkNotNull(secondOutput.path)
                assertNotEquals(firstPath, secondPath)
                val second = FlashbackTestSupport.readReplay(secondPath)
                assertEquals(setOf("0"), second.metadata["markers"]!!.jsonObject.keys)
                assertEquals("next-match", second.marker(0))
                preserveCopy(secondPath, "next-match.zip")
            } finally {
                secondExecutor.shutdownNow()
            }
        } finally {
            firstExecutor.shutdownNow()
        }
    }

    @Test
    fun cancelErrorMissingAndEmptyHaveDistinctFinalOutcomes() {
        val cancelledId = UUID.randomUUID()
        val cancelledExecutor = Executors.newSingleThreadExecutor()
        val cancelled = newWriter(
            this.tempDir.resolve("cancelled"),
            recorder(cancelledId, AtomicBoolean(false)),
            cancelledId,
            cancelledExecutor,
        )
        try {
            val pending = cancelled.getFlashbackOutput()
            assertFalse(pending.isDone)
            assertEquals(0L, cancelled.close(0L, false).get(60, TimeUnit.SECONDS))
            val result = pending.get(60, TimeUnit.SECONDS)
            assertEquals(FlashbackOutputStatus.CANCELLED, result.status)
            assertNull(result.path)
            assertFalse(cancelled.getOutputPath().exists())
        } finally {
            cancelledExecutor.shutdownNow()
        }

        val recordingId = UUID.randomUUID()
        val missing = inspectFlashbackOutput(recordingId, true, null, this.tempDir.resolve("missing.zip"))
        assertEquals(FlashbackOutputStatus.MISSING, missing.status)
        assertEquals(
            FlashbackOutputStatus.MISSING,
            inspectFlashbackOutput(
                recordingId,
                true,
                NoSuchFileException("missing.zip"),
                this.tempDir.resolve("missing.zip"),
                writeCompleted = true,
            ).status,
        )
        val emptyPath = Files.createFile(this.tempDir.resolve("empty.zip"))
        assertEquals(
            FlashbackOutputStatus.EMPTY,
            inspectFlashbackOutput(recordingId, true, null, emptyPath).status,
        )
        assertEquals(
            FlashbackOutputStatus.FAILED,
            inspectFlashbackOutput(recordingId, true, IOException("injected"), emptyPath).status,
        )

        val failedId = UUID.randomUUID()
        val failedExecutor = Executors.newSingleThreadExecutor()
        val chunkWriter = mock(FlashbackChunkedWriter::class.java)
        doThrow(IllegalStateException("injected write failure"))
            .`when`(chunkWriter)
            .endChunk(ArgumentMatchers.anyInt())
        val failed = newWriter(
            this.tempDir.resolve("failed"),
            recorder(failedId, AtomicBoolean(false)),
            failedId,
            failedExecutor,
            chunkWriter,
        )
        try {
            val outputFuture = failed.getFlashbackOutput()
            val saveFuture = failed.close(0L, true)
            assertThrows(ExecutionException::class.java) { saveFuture.get(60, TimeUnit.SECONDS) }
            val result = outputFuture.get(60, TimeUnit.SECONDS)
            assertEquals(FlashbackOutputStatus.FAILED, result.status)
            assertTrue(result.message!!.contains("injected write failure"))
            assertNull(result.path)
        } finally {
            failedExecutor.shutdownNow()
        }
    }

    @Test
    fun bothKeepsMcprPreferenceButExportsExactFlashbackAndReplayOnlyHasNoFlashback() {
        val bothId = UUID.randomUUID()
        val bothRecorder = recorder(bothId, AtomicBoolean(false))
        val flashbackExecutor = Executors.newSingleThreadExecutor()
        val flashbackPath = this.tempDir.resolve("both-flashback")
        val flashback = newWriter(flashbackPath, bothRecorder, bothId, flashbackExecutor)
        val mcprPath = this.tempDir.resolve("both-replay-mod.mcpr")
        val serverWriter = TestServerWriter(bothRecorder, mcprPath)
        val both = CompositeReplayWriter(bothRecorder, listOf(serverWriter, flashback))
        try {
            assertEquals(mcprPath, both.getOutputPath())
            val outputFuture = both.getFlashbackOutput()
            val capture = both.captureFlashbackReport("both-report")
            assertEquals(FlashbackMarkerResult.MARKED, both.markFlashbackReport(capture))
            val combined = both.close(0L, true)
            val output = outputFuture.get(60, TimeUnit.SECONDS)
            assertEquals(FlashbackOutputStatus.SAVED, output.status)
            assertEquals(flashback.getOutputPath(), output.path)
            assertEquals(mcprPath, both.getOutputPath())
            assertEquals(1L + output.sizeBytes, combined.get(60, TimeUnit.SECONDS))

            val fragmentPath = this.tempDir.resolve("both-fragment.zip")
            FlashbackExporter.export(checkNotNull(output.path), capture.tick, capture.reportId, fragmentPath)
            assertEquals("both-report", FlashbackTestSupport.readReplay(fragmentPath).marker(0))
            preserveCopy(checkNotNull(output.path), "both-full.zip")
            preserveCopy(fragmentPath, "both-fragment.zip")
        } finally {
            flashbackExecutor.shutdownNow()
        }

        val replayId = UUID.randomUUID()
        val replayRecorder = recorder(replayId, AtomicBoolean(false))
        val replayOnly = CompositeReplayWriter(
            replayRecorder,
            listOf(TestServerWriter(replayRecorder, this.tempDir.resolve("replay-only.mcpr"))),
        )
        val noFlashback = replayOnly.getFlashbackOutput().get(10, TimeUnit.SECONDS)
        assertEquals(FlashbackOutputStatus.NO_FLASHBACK, noFlashback.status)
        assertEquals(replayId, noFlashback.recordingId)
        assertNull(noFlashback.path)
        assertThrows(UnsupportedOperationException::class.java) { replayOnly.captureFlashbackReport("not-supported") }
    }

    private fun captureAndMark(writer: FlashbackWriter, reportId: String): FlashbackReportCapture {
        val capture = writer.captureFlashbackReport(reportId)
        assertEquals(FlashbackMarkerResult.MARKED, writer.markFlashbackReport(capture))
        return capture
    }

    private fun newWriter(
        path: Path,
        recorder: ReplayRecorder,
        recordingId: UUID,
        executor: ExecutorService,
        chunkWriter: FlashbackChunkedWriter = newChunkWriter(path),
    ): FlashbackWriter {
        @Suppress("UNCHECKED_CAST")
        val dimension = mock(ResourceKey::class.java) as ResourceKey<Level>
        return FlashbackWriter(
            recorder,
            path,
            recordingId,
            executor,
            chunkWriter,
            { true },
            { dimension },
        ) { _ -> }
    }

    private fun newChunkWriter(path: Path): FlashbackChunkedWriter {
        val meta = FlashbackMeta(
            uuid = UUID.randomUUID(),
            name = "Stage4a",
            version = "1.21.1",
            worldName = "Stage4a",
            dataVersion = 3955,
            protocolVersion = 767,
        )
        return FlashbackChunkedWriter(path, mock(RegistryAccess::class.java), meta)
    }

    private fun recorder(recordingId: UUID, paused: AtomicBoolean): ReplayRecorder {
        val recorder = mock(ReplayRecorder::class.java)
        `when`(recorder.recordingIdentity).thenReturn(recordingId)
        `when`(recorder.paused).thenAnswer { paused.get() }
        return recorder
    }

    private fun preserveCopy(source: Path, name: String) {
        val root = System.getenv("NEOPLAY_STAGE4A_ARTIFACTS") ?: return
        val directory = Paths.get(root)
        Files.createDirectories(directory)
        Files.copy(source, directory.resolve(name), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun TestReplay.marker(tick: Int): String? = this.metadata["markers"]
        ?.jsonObject
        ?.get(tick.toString())
        ?.jsonObject
        ?.get("description")
        ?.jsonPrimitive
        ?.content

    private class TestServerWriter(
        override val recorder: ReplayRecorder,
        override val path: Path,
    ) : ReplayWriter {
        override var closed: Boolean = false
            private set

        override val serverViewable: Boolean
            get() = true

        override fun writePacket(
            packet: Packet<*>,
            protocol: ProtocolInfo<*>,
            timestamp: Long,
            offThread: Boolean,
        ): CompletableFuture<Int?> = CompletableFuture.completedFuture(null)

        override fun getRawRecordingSize(): Long = 0L

        override fun getOutputPath(): Path = this.path

        override fun close(duration: Long, save: Boolean): CompletableFuture<Long> {
            this.closed = true
            return CompletableFuture.completedFuture(if (save) 1L else 0L)
        }
    }
}
