package com.miofeather.neoplay.util.flashback

import java.nio.file.Path
import java.util.UUID

/** An immutable zero-based Flashback position bound to one recorder instance. */
data class FlashbackReportCapture(
    val recordingId: UUID,
    val reportId: String,
    val tick: Long,
)

/** The result of confirming a previously captured report marker. */
enum class FlashbackMarkerResult {
    MARKED,
    ALREADY_MARKED,
    SOURCE_CLOSED,
}

/** Final outcomes for the Flashback output of one concrete recorder. */
enum class FlashbackOutputStatus {
    SAVED,
    NO_FLASHBACK,
    NOT_STARTED,
    CANCELLED,
    FAILED,
    MISSING,
    EMPTY,
}

/**
 * A final output outcome. [path] is present only for [FlashbackOutputStatus.SAVED].
 * Before close starts, the recorder's future is pending rather than reporting success.
 */
data class FlashbackOutputResult(
    val recordingId: UUID,
    val status: FlashbackOutputStatus,
    val path: Path? = null,
    val sizeBytes: Long = 0L,
    val message: String? = null,
) {
    fun isSaved(): Boolean = this.status == FlashbackOutputStatus.SAVED

    companion object {
        internal fun withoutFlashback(recordingId: UUID) = FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.NO_FLASHBACK,
            message = "This recorder has no Flashback writer",
        )

        internal fun notStarted(recordingId: UUID) = FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.NOT_STARTED,
            message = "The recorder has not been started",
        )
    }
}

internal fun validateFlashbackReportId(reportId: String) {
    require(reportId.isNotBlank() && reportId.length <= 256 && reportId.none { it.isISOControl() }) {
        "Report ID must be non-blank, at most 256 characters, and contain no control characters"
    }
}
