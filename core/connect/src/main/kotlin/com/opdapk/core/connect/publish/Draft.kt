package com.opdapk.core.connect.publish

import com.opdapk.core.connect.Account
import com.opdapk.core.connect.Media
import com.opdapk.core.connect.Service
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient

/** What the person has typed and chosen for one file, before and while it is posted. */
@Serializable
data class Draft(
    val title: String = "",
    val description: String = "",
    val tags: String = "",
    val synthetic: Boolean = false,
    /** The person knows, and says so in the text themselves where a platform has no label. */
    val disclosed: Boolean = false,
    val madeForKids: Boolean = false,
    /** By the id of the service. */
    val chosen: Set<String> = emptySet(),
    val audiences: Map<String, Audience> = emptyMap(),
) {
    /** Who will see the post, or null while the person has to choose. TikTok forbids choosing for them. */
    fun audience(service: Service): Audience? = audiences[service.id] ?: Channel.limitsOf(service).audiences.first().takeIf { service != Service.TIKTOK }

    /** Commas separate tags that are several words; without any, spaces do. */
    val tagList: List<String>
        get() = (if (',' in tags) tags.split(',') else tags.split(Regex("\\s+"))).map { it.trim().trimStart('#').trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    fun post(service: Service, media: Media): Post =
        Post(media, title.trim(), description.trim(), tagList, audience(service) ?: Audience.DRAFT, synthetic, madeForKids)

    /** Why [service] would not take this, or null. The file itself need not be on the phone yet. */
    fun problem(service: Service, media: Media): String? {
        if (audience(service) == null) return "Choose who can see it."
        val channel = Channel.of(service, Desk(OkHttpClient(), Account()))
        return channel.limits.problemWith(post(service, media), service.label, channel::measure)
    }
}
