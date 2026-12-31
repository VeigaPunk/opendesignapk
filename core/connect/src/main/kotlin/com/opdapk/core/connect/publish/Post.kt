package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Media
import com.opdapk.core.connect.invalid
import kotlinx.serialization.Serializable

/** Who can see a post. Every platform offers some of these under names of its own. */
@Serializable
enum class Audience(val label: String) {
    PUBLIC("Everyone"),
    UNLISTED("Anyone with the link"),
    FOLLOWERS("Followers"),
    FRIENDS("Friends"),
    PRIVATE("Only me"),

    /** Lands in the platform's own app or studio, where the person finishes it. */
    DRAFT("Draft to finish there"),

    /** Whoever is in the chat or channel. */
    CHAT("Everyone in the chat"),
}

/** What the person wants posted. */
class Post(
    val media: Media,
    val title: String,
    val description: String,
    val tags: List<String>,
    val audience: Audience,
    /** Made or changed by a model in a way the platforms want to be told about. */
    val synthetic: Boolean,
    val madeForKids: Boolean = false,
) {
    /** Title and description as one text. */
    val text: String get() = if (description.isBlank()) title else "$title\n\n$description"
}

/** The platform has the post, or holds it as a draft for the person to finish. */
class Sent(val id: String, val link: String? = null, val draft: Boolean = false, val note: String? = null)

/** What a platform takes, for the form and for the check before anything is sent. */
class Limits(
    val audiences: List<Audience>,
    val title: Int = Int.MAX_VALUE,
    val description: Int = Int.MAX_VALUE,
    /** Title, blank line and description together, where the platform knows only one text. */
    val text: Int? = null,
    val bytes: Long = Long.MAX_VALUE,
    val seconds: ClosedFloatingPointRange<Double>? = null,
    val tags: Int? = null,
    /** The platform asks whether the video is made for children. */
    val asksKids: Boolean = false,
    /** The platform has a field for media made with AI; without one the text has to say it. */
    val labelsSynthetic: Boolean = false,
    val images: Boolean = false,
)

/** Counts [text] the way a platform does. */
internal typealias Measure = (String) -> Int

/** The first thing about [post] that this platform would refuse, or null. */
internal fun Limits.problemWith(post: Post, name: String, measure: Measure = { it.length }): String? {
    val media = post.media
    val video = media.mime.startsWith("video/")
    val length = media.seconds
    return when {
        !video && !(images && media.mime.startsWith("image/")) -> if (images) "$name takes videos and pictures only." else "$name takes videos only."
        media.size <= 0 -> "The file is empty."
        media.size > bytes -> "$name takes files up to ${com.opdapk.core.connect.sizeText(bytes)}."
        video && seconds != null && length != null && length < seconds.start -> "$name wants at least ${seconds.start.toInt()} seconds."
        video && seconds != null && length != null && length > seconds.endInclusive + 0.5 -> "$name takes at most ${minutes(seconds.endInclusive)}."
        post.audience !in audiences -> "$name does not offer “${post.audience.label}”."
        post.title.isBlank() -> "Enter a title."
        measure(post.title) > title -> "The title is longer than the $title characters $name allows."
        measure(post.description) > description -> "The description is longer than the $description characters $name allows."
        text != null && measure(post.text) > text -> "Title and description together are longer than the $text characters $name allows."
        tags != null && post.tags.joinToString(",").length > tags -> "The tags together are longer than the $tags characters $name allows."
        else -> null
    }
}

private fun minutes(seconds: Double): String = if (seconds < 120) "${seconds.toInt()} seconds" else "${(seconds / 60).toInt()} minutes"

internal fun Limits.check(post: Post, name: String, measure: Measure) {
    problemWith(post, name, measure)?.let { throw invalid(it) }
}
