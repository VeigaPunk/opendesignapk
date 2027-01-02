package com.opdcode.data

import com.opdcode.engine.skills.Skill
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkillStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val folder by lazy { File(temp.root, "skills") }
    private val store by lazy { SkillStore(folder) }
    private val skill = Skill("review", "Use to look for bugs", "Look", mapOf("a.md" to "A"), "a/b")

    @Test fun `skills are kept, changed, renamed and deleted`() {
        assertNull(store.save(skill))
        assertNull(store.save(skill.copy(name = "audit", instructions = "Look twice"), "review"))
        assertEquals(listOf(skill.copy(name = "audit", instructions = "Look twice")), SkillStore(folder).load())
        store.delete("audit")
        assertEquals(emptyList<Skill>(), store.skills.value)
        assertEquals(emptyList<Skill>(), SkillStore(folder).load())
    }

    @Test fun `a name is used once`() {
        store.save(skill)
        assertNotNull(store.save(skill.copy(instructions = "Other")))
        store.save(skill.copy(name = "b"))
        assertNotNull(store.save(skill, "b"))
        assertEquals("Look", SkillStore(folder).load().last().instructions)
        assertNotNull(store.save(skill.copy(name = "../x")))
    }

    @Test fun `a damaged file does not take the others with it`() {
        store.save(skill)
        File(folder, "bad.json").writeText("{")
        assertEquals(listOf("review"), SkillStore(folder).load().map { it.name })
    }
}
