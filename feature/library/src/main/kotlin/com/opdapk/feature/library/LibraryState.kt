package com.opdapk.feature.library

import com.opdapk.core.model.Asset
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus

/** The two things the Library shows: what the gateway holds, and the work it did to get it. */
internal enum class LibraryTab(val label: String) {
    ASSETS("Assets"),
    JOBS("Jobs"),
    ;

    companion object {
        fun from(name: String?): LibraryTab = entries.firstOrNull { it.name == name } ?: ASSETS
    }
}

/** How the asset list is drawn. The choice survives rotation and process death. */
internal enum class AssetLayout {
    GRID,
    LIST,
    ;

    companion object {
        fun from(name: String?): AssetLayout = entries.firstOrNull { it.name == name } ?: GRID
    }
}

/**
 * One file on its way to the gateway. [totalBytes] is -1 when the picked file's size is unknown,
 * and the UI then shows bytes sent without a bar.
 */
internal data class UploadItem(
    val id: Long,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val bytesSent: Long = 0,
    val status: UploadStatus = UploadStatus.QUEUED,
    val message: String? = null,
    val assetId: String? = null,
) {
    /** 0..1, or null when the total is unknown or nothing has started. */
    val fraction: Float?
        get() = when {
            totalBytes <= 0 -> null
            status == UploadStatus.DONE -> 1f
            else -> (bytesSent.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()
        }
}

internal enum class UploadStatus {
    QUEUED,
    RUNNING,
    DONE,
    FAILED,
    CANCELED,
    ;

    val isFinished: Boolean get() = this == DONE || this == FAILED || this == CANCELED
}

/** The asset opened for viewing, with what the detail screen learned while loading it. */
internal data class AssetDetailState(
    val asset: Asset? = null,
    val loading: Boolean = false,
    /** The gateway says this asset no longer exists. */
    val missing: Boolean = false,
    val error: String? = null,
    val deleting: Boolean = false,
    val downloading: Boolean = false,
    val downloadFraction: Float? = null,
    /** The file is being prepared for Android's share sheet. */
    val sharing: Boolean = false,
) {
    val available: Boolean get() = asset != null
}

/** The job opened for viewing. */
internal data class JobDetailState(
    val job: Job? = null,
    val loading: Boolean = false,
    val missing: Boolean = false,
    val error: String? = null,
    val acting: Boolean = false,
    /** Set after a cancel or a retry so the screen can say what happened. */
    val outcome: String? = null,
) {
    val available: Boolean get() = job != null
    val canCancel: Boolean get() = job?.status?.isActive == true && !acting
}

/** A Design project a push can go to. */
internal data class ProjectChoice(
    val id: String,
    val name: String,
)

/** A one-line result for a screen to show after an action. */
internal data class Notice(
    val id: Long,
    val text: String,
)

/** A failed job's `error.detail`, as rows the screen can read. */
internal data class ErrorDetailRow(
    val label: String,
    val value: String,
)

/** Human label for a job status; the chip colour is the screen's business. */
internal fun JobStatus.label(): String = when (this) {
    JobStatus.QUEUED -> "Queued"
    JobStatus.RUNNING -> "Running"
    JobStatus.SUCCEEDED -> "Succeeded"
    JobStatus.FAILED -> "Failed"
    JobStatus.CANCELED -> "Cancelled"
    JobStatus.UNKNOWN -> "Unknown"
}
