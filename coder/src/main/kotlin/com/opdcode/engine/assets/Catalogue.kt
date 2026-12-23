package com.opdcode.engine.assets

import com.opdcode.engine.net.AppJson
import kotlinx.serialization.Serializable

@Serializable
data class DesignSystem(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val swatches: List<String>,
    val origin: String,
)

@Serializable
data class Template(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    /** A first request the person can send as it is. */
    val starter: String,
    val craft: List<String>,
    /** Extra files the instructions refer to, relative to the template's folder. */
    val files: List<String>,
    val origin: String,
)

@Serializable
data class CatalogueIndex(
    val source: String,
    val commit: String,
    val systems: List<DesignSystem>,
    val templates: List<Template>,
    val craft: List<String>,
)

/** The bundled Open Design content. [open] reads one bundled file by its path, or returns null. */
class Catalogue(private val open: (String) -> String?) {
    val index: CatalogueIndex by lazy { AppJson.decodeFromString(requireNotNull(open("catalogue.json"))) }

    fun system(id: String?): DesignSystem? = index.systems.firstOrNull { it.id == id }
    fun template(id: String?): Template? = index.templates.firstOrNull { it.id == id }

    fun designGuide(id: String): String = open("systems/$id/DESIGN.md").orEmpty()
    fun designTokens(id: String): String = open("systems/$id/tokens.css").orEmpty()
    fun templateFile(id: String, path: String): String? = open("templates/$id/$path")
    fun craftGuide(slug: String): String? = if (slug in index.craft) open("craft/$slug.md") else null

    /** The template's instructions without the metadata block Open Design's own tools read. */
    fun templateGuide(id: String): String {
        val text = templateFile(id, "SKILL.md").orEmpty()
        return if (text.startsWith("---")) text.substringAfter("\n---").substringAfter('\n').trim() else text
    }

    /**
     * Read-only files the model may open next to the project's own, such as `@template/assets/template.html`.
     * The `@` keeps them apart: no project file can be written under these names.
     */
    fun referenceFiles(systemId: String?, templateId: String?): Map<String, () -> String?> = buildMap {
        system(systemId)?.let {
            put("@design/DESIGN.md") { designGuide(it.id) }
            put("@design/tokens.css") { designTokens(it.id) }
        }
        template(templateId)?.let { template ->
            template.files.forEach { path -> put("@template/$path") { templateFile(template.id, path) } }
        }
        index.craft.forEach { slug -> put("@craft/$slug.md") { craftGuide(slug) } }
    }
}
