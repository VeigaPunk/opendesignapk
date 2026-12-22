package com.opdapk.feature.library

import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.AssetOrigin
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus

/**
 * The synthetic filter, as the gateway's `?synthetic=` tri-state: no filter, only synthetic, only
 * not synthetic.
 */
internal enum class SyntheticFilter(val label: String) {
    ANY("Any"),
    ONLY_SYNTHETIC("Has AI content"),
    NOT_SYNTHETIC("No AI content"),
    ;

    val wire: Boolean?
        get() = when (this) {
            ANY -> null
            ONLY_SYNTHETIC -> true
            NOT_SYNTHETIC -> false
        }

    companion object {
        fun from(name: String?): SyntheticFilter = entries.firstOrNull { it.name == name } ?: ANY
    }
}

/**
 * Order of the loaded assets. [NEWEST] is the order the gateway pages in; every other order sorts
 * the assets that are loaded, which is why the UI says so while more pages exist.
 */
internal enum class AssetSort(val label: String) {
    NEWEST("Newest first"),
    OLDEST("Oldest first"),
    NAME("Name A–Z"),
    LARGEST("Largest first"),
    SMALLEST("Smallest first"),
    ;

    val isGatewayOrder: Boolean get() = this == NEWEST

    companion object {
        fun from(name: String?): AssetSort = entries.firstOrNull { it.name == name } ?: NEWEST
    }
}

/** Everything that narrows the asset list: three server-side filters plus local search and order. */
internal data class AssetQuery(
    val kind: AssetKind? = null,
    val origin: AssetOrigin? = null,
    val synthetic: SyntheticFilter = SyntheticFilter.ANY,
    val search: String = "",
    val sort: AssetSort = AssetSort.NEWEST,
) {
    /** How many of the three filters are on; the number the filter button shows. */
    val filterCount: Int
        get() = listOf(kind != null, origin != null, synthetic != SyntheticFilter.ANY).count { it }

    val serverFiltersActive: Boolean get() = filterCount > 0

    /** True when the query can hide assets. The order never does, so it does not count. */
    val isNarrowed: Boolean get() = serverFiltersActive || search.isNotBlank()

    val localFiltersActive: Boolean
        get() = search.isNotBlank() || !sort.isGatewayOrder

    val isDefault: Boolean get() = this == AssetQuery()
}

/**
 * The origins the filter offers: every one the gateway stores. [AssetOrigin.UNKNOWN] is this app's
 * word for one it does not know yet, which the gateway cannot filter on.
 */
internal val FILTER_ORIGINS: List<AssetOrigin> = AssetOrigin.entries - AssetOrigin.UNKNOWN

/**
 * An origin as a filter choice. It says where a file came from, which is not the same as holding AI
 * content (a render or a cover can), so the Studio origin is not called "AI generated" here.
 */
internal val AssetOrigin.filterLabel: String
    get() = if (this == AssetOrigin.AMR) "Generated in Studio" else label

/** The same three server-side filters, applied locally to cached and live rows. */
internal fun Asset.matchesServerFilters(query: AssetQuery): Boolean =
    (query.kind == null || kind == query.kind) &&
        (query.origin == null || origin == query.origin) &&
        when (query.synthetic) {
            SyntheticFilter.ANY -> true
            SyntheticFilter.ONLY_SYNTHETIC -> synthetic
            SyntheticFilter.NOT_SYNTHETIC -> !synthetic
        }

/** Name, type, id, kind or origin contains [text]; an empty search matches everything. */
internal fun Asset.matchesSearch(text: String): Boolean {
    val needle = text.trim().lowercase()
    if (needle.isEmpty()) return true
    return name.lowercase().contains(needle) ||
        mime.lowercase().contains(needle) ||
        id.lowercase().contains(needle) ||
        kind.name.lowercase().contains(needle) ||
        origin.label.lowercase().contains(needle)
}

/** Applies every part of [query] to a loaded list: the filters, the search and the order. */
internal fun List<Asset>.applyQuery(query: AssetQuery): List<Asset> =
    filter { it.matchesServerFilters(query) && it.matchesSearch(query.search) }
        .sortedWith(assetComparator(query.sort))

private fun assetComparator(sort: AssetSort): Comparator<Asset> {
    val newest: Comparator<Asset> = Comparator { a, b ->
        val byDate = b.createdAt.orEmpty().compareTo(a.createdAt.orEmpty())
        if (byDate != 0) byDate else b.id.compareTo(a.id)
    }
    return when (sort) {
        AssetSort.NEWEST -> newest
        AssetSort.OLDEST -> compareBy<Asset> { it.createdAt.orEmpty() }.thenBy { it.id }
        AssetSort.NAME -> Comparator<Asset> { a, b ->
            String.CASE_INSENSITIVE_ORDER.compare(a.name.ifBlank { a.id }, b.name.ifBlank { b.id })
        }.thenBy { it.id }
        AssetSort.LARGEST -> compareByDescending<Asset> { it.bytes }.thenBy { it.id }
        AssetSort.SMALLEST -> compareBy<Asset> { it.bytes }.thenBy { it.id }
    }
}

/** Job list filters; both are server-side (`GET /v1/jobs?kind=&status=`). */
internal data class JobQuery(
    val kind: String? = null,
    val status: JobStatus? = null,
) {
    val isDefault: Boolean get() = kind == null && status == null
}

/** The wire value of a status, or null for [JobStatus.UNKNOWN], which the gateway does not filter on. */
internal val JobStatus.wire: String?
    get() = when (this) {
        JobStatus.QUEUED -> "queued"
        JobStatus.RUNNING -> "running"
        JobStatus.SUCCEEDED -> "succeeded"
        JobStatus.FAILED -> "failed"
        JobStatus.CANCELED -> "canceled"
        JobStatus.UNKNOWN -> null
    }

internal fun Job.matchesFilters(query: JobQuery): Boolean =
    (query.kind == null || kind == query.kind) && (query.status == null || status == query.status)

internal fun List<Job>.newestFirst(): List<Job> =
    sortedWith(compareByDescending<Job> { it.createdAt.orEmpty() }.thenByDescending { it.id })

/** Every job kind the contract lists, for the kind filter. */
internal val KNOWN_JOB_KINDS: List<String> = listOf(
    JobKinds.AMR_IMAGE,
    JobKinds.AMR_VIDEO,
    JobKinds.AMR_AUDIO,
    JobKinds.COMPOSE_COVER,
    JobKinds.MEDIA_PROBE,
    JobKinds.MEDIA_PLAN,
    JobKinds.MEDIA_RENDER,
    JobKinds.MEDIA_VERIFY,
    JobKinds.MEDIA_LOUDNESS,
    JobKinds.MEDIA_METADATA,
    JobKinds.MEDIA_UPLOAD,
    JobKinds.OD_EXPORT,
    JobKinds.OD_PUSH,
    JobKinds.OD_MEDIA,
)
