package com.miofeather.neoplay.util.flashback

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipFile
import kotlin.concurrent.withLock
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile

/** The actual half-open tick range and marker position of a published fragment. */
data class FlashbackExportResult(
    val input: Path,
    val output: Path,
    val reportId: String,
    val sourceTotalTicks: Long,
    val startTick: Long,
    val endTick: Long,
    val markerTick: Long,
) {
    val durationTicks: Long
        get() = this.endTick - this.startTick

    override fun toString(): String =
        "FlashbackExportResult(output=$output, reportId='$reportId', sourceTotalTicks=$sourceTotalTicks, " +
            "startTick=$startTick, endTick=$endTick, durationTicks=$durationTicks, markerTick=$markerTick)"
}

/** A validated input/output error. No exception from this type leaves a published partial ZIP. */
class FlashbackExportException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Exports a self-contained Flashback ZIP fragment without involving the report plugin.
 *
 * All tick values are zero-based indices on the Flashback timeline. [complaintTick] must identify
 * an existing tick (`0 until sourceTotalTicks`). The returned range is half-open: `startTick`
 * inclusive and `endTick` exclusive. There is no seconds rounding; 20 ticks equal one second exactly.
 */
object FlashbackExporter {
    const val TICKS_PER_SECOND: Long = 20L
    const val BEFORE_COMPLAINT_TICKS: Long = 2L * 60L * TICKS_PER_SECOND
    const val AFTER_COMPLAINT_TICKS: Long = 60L * TICKS_PER_SECOND

    private val locks = Array(64) { ReentrantLock() }

    /**
     * Exports two minutes before and one minute after [complaintTick], clamped to the source.
     *
     * The source is opened read-only. [output] must not exist and must differ from [input].
     * A temporary ZIP is fully written and verified before it is published. Repeating a call
     * with the same output path fails instead of overwriting the first report; use a separate
     * output path for every report ID.
     */
    @JvmStatic
    @Throws(FlashbackExportException::class)
    fun export(input: Path, complaintTick: Long, reportId: String, output: Path): FlashbackExportResult {
        val source = input.toAbsolutePath().normalize()
        val target = output.toAbsolutePath().normalize()
        validateArguments(source, complaintTick, reportId, target)

        val lock = this.locks[(target.hashCode() and Int.MAX_VALUE) % this.locks.size]
        return lock.withLock {
            if (target.exists()) {
                throw FlashbackExportException("Output already exists; refusing to overwrite: $target")
            }
            val realSource = try {
                source.toRealPath()
            } catch (exception: IOException) {
                throw FlashbackExportException("Input ZIP is not readable: $source", exception)
            }
            if (realSource == target) {
                throw FlashbackExportException("Input and output must be different files")
            }

            val parent = target.parent
                ?: throw FlashbackExportException("Output path has no parent directory: $target")
            try {
                Files.createDirectories(parent)
            } catch (exception: IOException) {
                throw FlashbackExportException("Cannot create output directory: $parent", exception)
            }

            var temporaryDirectory: Path? = null
            try {
                ZipFile(realSource.toFile()).use { archive ->
                    val metadata = FlashbackFormat.readMetadata(archive)
                    val totalTicks = metadata.totalTicks.toLong()
                    if (complaintTick >= totalTicks) {
                        throw FlashbackExportException(
                            "Complaint tick $complaintTick is outside the recording; expected 0..${totalTicks - 1}",
                        )
                    }
                    val start = maxOf(0L, complaintTick - BEFORE_COMPLAINT_TICKS)
                    val end = minOf(totalTicks, complaintTick + AFTER_COMPLAINT_TICKS)
                    val markerTick = complaintTick - start
                    val plan = FlashbackFormat.plan(archive, metadata, start, end)

                    temporaryDirectory = Files.createTempDirectory(parent, ".neoplay-export-")
                    val temporaryZip = temporaryDirectory!!.resolve("fragment.zip")
                    FlashbackFormat.write(
                        archive,
                        metadata,
                        plan,
                        start,
                        end,
                        markerTick,
                        reportId,
                        temporaryDirectory!!,
                        temporaryZip,
                    )
                    FlashbackFormat.verify(temporaryZip, plan, start, end, markerTick, reportId)
                    val result = FlashbackExportResult(
                        input = realSource,
                        output = target,
                        reportId = reportId,
                        sourceTotalTicks = totalTicks,
                        startTick = start,
                        endTick = end,
                        markerTick = markerTick,
                    )
                    publish(temporaryZip, target)
                    result
                }
            } catch (exception: FlashbackExportException) {
                throw exception
            } catch (exception: Exception) {
                throw FlashbackExportException("Cannot export Flashback fragment to $target: ${exception.message}", exception)
            } finally {
                temporaryDirectory?.toFile()?.deleteRecursively()
            }
        }
    }

    private fun validateArguments(source: Path, complaintTick: Long, reportId: String, target: Path) {
        if (!source.isRegularFile()) {
            throw FlashbackExportException("Input is not a regular ZIP file: $source")
        }
        if (source == target) {
            throw FlashbackExportException("Input and output must be different files")
        }
        if (target.exists()) {
            throw FlashbackExportException("Output already exists; refusing to overwrite: $target")
        }
        if (complaintTick < 0L) {
            throw FlashbackExportException("Complaint tick must be non-negative: $complaintTick")
        }
        if (reportId.isBlank() || reportId.length > 256 || reportId.any { it.isISOControl() }) {
            throw FlashbackExportException("Report ID must be non-blank, at most 256 characters, and contain no control characters")
        }
    }

    private fun publish(temporaryZip: Path, target: Path) {
        try {
            // A hard link publishes the complete inode atomically and, unlike rename, never
            // replaces an existing target on both Windows and Unix file systems. Do not fall
            // back to a provider-dependent move: it could overwrite a target or expose a copy
            // in progress on an exotic filesystem.
            Files.createLink(target, temporaryZip)
        } catch (exception: FileAlreadyExistsException) {
            throw FlashbackExportException("Output already exists; refusing to overwrite: $target", exception)
        } catch (exception: Exception) {
            if (target.exists()) {
                throw FlashbackExportException("Output already exists; refusing to overwrite: $target", exception)
            }
            throw FlashbackExportException(
                "The output filesystem does not support atomic no-replace hard-link publication: $target",
                exception,
            )
        }
        try {
            Files.delete(temporaryZip)
        } catch (_: IOException) {
            // The target is already a complete published hard link. The surrounding finally
            // block makes another best-effort cleanup without misreporting a successful export.
        }
    }
}
