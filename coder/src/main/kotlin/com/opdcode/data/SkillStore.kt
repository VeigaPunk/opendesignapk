package com.opdcode.data

import com.opdcode.engine.skills.Skill
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.nullable

/** The person's skills, one file each in [folder]. */
class SkillStore(private val folder: File) {
    private val state = MutableStateFlow<List<Skill>>(emptyList())
    private var read = false

    /** By name. Empty until [load] has run once. */
    val skills: StateFlow<List<Skill>> = state.asStateFlow()

    /** Reads the files the first time. Skills can be long, so this is not for the main thread. */
    @Synchronized
    fun load(): List<Skill> {
        if (!read) {
            state.value = folder.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(ENDING) }
                .mapNotNull { JsonFile(it, Skill.serializer().nullable) { null }.read() }.sortedBy { it.name }
            read = true
        }
        return state.value
    }

    /** Keeps [skill], in the place of [old] when it is a new version of that one. Returns what is wrong with it, or null when it is saved. */
    @Synchronized
    fun save(skill: Skill, old: String? = null): String? {
        skill.problem()?.let { return it }
        val others = load().filter { it.name != old }
        if (others.any { it.name == skill.name }) return "You already have a skill called ${skill.name}."
        try {
            JsonFile(file(skill.name), Skill.serializer()) { skill }.write(skill)
            if (old != null && old != skill.name) file(old).delete()
        } catch (e: IOException) {
            return "The phone could not save this: ${e.message}"
        }
        state.value = (others + skill).sortedBy { it.name }
        return null
    }

    @Synchronized
    fun delete(name: String) {
        load()
        file(name).delete()
        state.value = state.value.filter { it.name != name }
    }

    // A skill's name has only letters, digits and hyphens, so it is a safe file name.
    private fun file(name: String) = File(folder, name + ENDING)

    private companion object {
        const val ENDING = ".json"
    }
}
