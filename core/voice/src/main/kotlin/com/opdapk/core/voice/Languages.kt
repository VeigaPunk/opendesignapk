package com.opdapk.core.voice

import java.util.Locale

/** One language a person can pick. [codes] are its ways of writing or dialects, the usual one first. */
data class Language(val base: String, val codes: List<String>, val pack: Pack) {
    val name: String = Locale.forLanguageTag(base).getDisplayLanguage(Locale.ENGLISH)

    /** Its name in itself, or null when that says nothing new. */
    val ownName: String? = Locale.forLanguageTag(base).let { locale -> locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) } }
        .takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) && it != base }
}

object Languages {
    val all: List<Language> = Packs.languages.flatMap { pack -> pack.codes.groupBy(::base).map { (base, codes) -> Language(base, codes, pack) } }

    fun of(code: String): Language? = base(code).let { base -> all.firstOrNull { it.base == base } }

    /** The languages of the phone first, then by name. */
    fun sorted(phone: List<Locale>): List<Language> {
        val own = phone.mapNotNull { locale -> of(locale.toLanguageTag()) }.distinct()
        return own + (all - own.toSet()).sortedBy { it.name }
    }

    /** "Uzbek (Cyrillic)", or just "English" where there is nothing to choose. */
    fun label(code: String): String {
        val language = of(code) ?: return code
        return if (language.codes.size > 1) "${language.name} (${variant(code)})" else language.name
    }

    fun variant(code: String): String = VARIANTS[code] ?: code.substringAfter('-', "Usual")

    /** "iw" and "in" are old names that Java still uses for Hebrew and Indonesian, and "nb" is what phones call Norwegian. */
    private fun base(code: String): String = when (val base = code.substringBefore('-').lowercase(Locale.ROOT)) {
        "iw" -> "he"
        "in" -> "id"
        "nb", "nn" -> "no"
        else -> base
    }

    private val VARIANTS = mapOf(
        "sr" to "Cyrillic", "sr-Latn" to "Latin", "zh-Hans" to "Simplified", "zh-Hant" to "Traditional",
        "hi" to "With English words", "hi-Deva" to "Devanagari only", "mr" to "With English words", "mr-Deva" to "Devanagari only",
        "ja" to "Standard", "ja-Hira" to "Hiragana", "ja-Kana" to "Katakana",
        "uz-Latn" to "Latin", "uz-Cyrl" to "Cyrillic", "uz-Latin-Russian" to "Latin, with Russian",
        "ar" to "Standard", "ar-EG" to "Egypt", "ar-IQ" to "Iraq", "ar-MA" to "Morocco", "ar-DZ" to "Algeria", "ar-TN" to "Tunisia",
        "ar-LY" to "Libya", "ar-SD" to "Sudan", "ar-YE" to "Yemen", "ar-MR" to "Mauritania",
    )
}
