package com.opdapk.core.designsystem

/** The numbers Android gives the packaged files; [opd.phone.fontNames] has the name behind each. */
@Suppress("ClassName")
object R {
    object font {
        val bricolage_grotesque = named("bricolage_grotesque")
        val instrument_sans = named("instrument_sans")
        val instrument_sans_italic = named("instrument_sans_italic")
        val jetbrains_mono_nl_regular = named("jetbrains_mono_nl_regular")
        val jetbrains_mono_nl_italic = named("jetbrains_mono_nl_italic")
        val jetbrains_mono_nl_medium = named("jetbrains_mono_nl_medium")
        val jetbrains_mono_nl_medium_italic = named("jetbrains_mono_nl_medium_italic")
        val jetbrains_mono_nl_semibold = named("jetbrains_mono_nl_semibold")
        val jetbrains_mono_nl_semibold_italic = named("jetbrains_mono_nl_semibold_italic")
        val jetbrains_mono_nl_bold = named("jetbrains_mono_nl_bold")
        val jetbrains_mono_nl_bold_italic = named("jetbrains_mono_nl_bold_italic")

        private fun named(name: String): Int {
            opd.phone.fontNames += name
            return opd.phone.fontNames.lastIndex
        }
    }
}
