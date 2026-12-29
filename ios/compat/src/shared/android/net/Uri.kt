package android.net

import java.net.unescape

class Uri private constructor(private val text: String) {
    private val parts = Regex("""(?:([^:/?#]+):)?(?://([^/?#]*))?([^?#]*)(?:\?([^#]*))?(?:#(.*))?""").matchEntire(text)!!.groups

    val scheme: String? get() = parts[1]?.value
    val encodedAuthority: String? get() = parts[2]?.value
    val userInfo: String? get() = authority?.takeIf { '@' in it }?.substringBeforeLast('@')
    val authority: String? get() = encodedAuthority?.let(::unescape)
    val host: String? get() = authority?.substringAfterLast('@')?.let { if (it.startsWith('[')) it.substringBefore(']') + "]" else it.substringBefore(':') }
    val port: Int get() = encodedAuthority?.substringAfterLast(':', "")?.toIntOrNull() ?: -1
    val encodedPath: String? get() = parts[3]?.value?.takeIf { scheme == null || encodedAuthority != null || it.startsWith('/') }
    val path: String? get() = encodedPath?.let(::unescape)
    val pathSegments: List<String> get() = encodedPath.orEmpty().split('/').filter { it.isNotEmpty() }.map(::unescape)
    val lastPathSegment: String? get() = pathSegments.lastOrNull()
    val encodedQuery: String? get() = parts[4]?.value
    val query: String? get() = encodedQuery?.let(::unescape)
    val fragment: String? get() = parts[5]?.value?.let(::unescape)

    fun getQueryParameter(name: String): String? = encodedQuery?.split('&')?.firstOrNull { unescape(it.substringBefore('=')) == name }
        ?.let { unescape(it.substringAfter('=', ""), plusIsSpace = true) }

    override fun toString() = text
    override fun equals(other: Any?) = other is Uri && other.text == text
    override fun hashCode() = text.hashCode()

    companion object {
        val EMPTY = Uri("")
        fun parse(text: String) = Uri(text)
        fun decode(text: String?) = text?.let(::unescape)
        fun encode(text: String?, allow: String? = null): String? = text?.encodeToByteArray()?.joinToString("") { byte ->
            val char = (byte.toInt() and 0xFF).toChar()
            if (char.code < 0x80 && (char.isLetterOrDigit() || char in "_-!.~'()*" || char in allow.orEmpty())) char.toString()
            else "%" + byte.toUByte().toString(16).uppercase().padStart(2, '0')
        }
    }
}
