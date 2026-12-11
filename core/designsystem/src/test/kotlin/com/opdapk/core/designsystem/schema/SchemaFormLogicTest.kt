package com.opdapk.core.designsystem.schema

import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the pure schema layer against a trimmed copy of the real AMR catalogue: four models,
 * one generation endpoint each. The fixture keeps the catalogue's shapes, including the `output`
 * object with `oneOf`, the integer ranges and the video `images` array of objects.
 */
class SchemaFormLogicTest {

    @Test
    fun imageSchemaExtractsExpectedKeysAndTypes() {
        val fields = SchemaFields.extract(schema("nano-banana-2"))

        assertEquals(
            listOf(
                "model",
                "prompt",
                "size",
                "output",
                "seed",
                "thinking_level",
                "web_search",
                "image_search",
                "temperature",
                "top_p",
            ),
            fields.map { it.key },
        )

        val model = fields[0] as ReadOnlyField
        assertEquals("nano-banana-2", model.value)
        assertTrue(model.required)

        val prompt = fields[1] as TextField
        assertTrue(prompt.required)
        assertEquals(1, prompt.minLength)

        val size = fields[2] as ChoiceField
        assertEquals(listOf("1K", "2K", "4K"), size.options.map { it.label })
        assertTrue(size.segmented)

        val output = fields[3] as OneOfField
        assertEquals(4, output.options.size)
        assertEquals("1:1 · 1K", output.options.first().label)
        assertEquals(JsonPrimitive("1:1"), output.options.first().values["aspect_ratio"])

        val seed = fields[4] as NumberField
        assertTrue(seed.integer)
        assertFalse(seed.slider)
        assertEquals(-1.0, seed.minimum!!, 0.0)
        assertEquals(2147483647.0, seed.maximum!!, 0.0)

        val thinking = fields[5] as ChoiceField
        assertEquals(listOf("minimal", "high"), thinking.options.map { it.label })
        assertTrue(thinking.segmented)

        val webSearch = fields[6] as SwitchField
        assertFalse(webSearch.default)

        val imageSearch = fields[7] as SwitchField
        assertFalse(imageSearch.default)

        val temperature = fields[8] as NumberField
        assertFalse(temperature.integer)
        assertTrue(temperature.slider)
        assertEquals(0.0, temperature.minimum!!, 0.0)
        assertEquals(1.0, temperature.maximum!!, 0.0)
    }

    @Test
    fun videoSchemaSkipsFreeFormArraysAndKeepsNumericEnums() {
        val fields = SchemaFields.extract(schema("wan-2.7"))

        // `images` is an array of objects, owned by the reference picker rather than this form.
        assertEquals(listOf("model", "prompt", "ratio", "duration", "resolution"), fields.map { it.key })

        val ratio = fields.first { it.key == "ratio" } as ChoiceField
        assertEquals(6, ratio.options.size)
        assertFalse(ratio.segmented)

        val duration = fields.first { it.key == "duration" } as ChoiceField
        assertEquals(14, duration.options.size)
        assertFalse(duration.segmented)
        val fiveSeconds = duration.options.first()
        assertEquals("5", fiveSeconds.label)
        assertFalse(fiveSeconds.value.isString)
        assertEquals(5L, fiveSeconds.value.longOrNull!!)

        val resolution = fields.first { it.key == "resolution" } as ChoiceField
        assertEquals(2, resolution.options.size)
        assertTrue(resolution.segmented)
    }

    @Test
    fun outputOneOfBecomesOneDropdownAndWritesTheWholeObject() {
        val expectedOptions = mapOf(
            "nano-banana-2" to 4,
            "gpt-image-2" to 3,
            "seedream-5.0" to 3,
        )
        for ((model, count) in expectedOptions) {
            val fields = SchemaFields.extract(schema(model))
            val dropdowns = fields.filterIsInstance<OneOfField>()
            assertEquals("$model should have exactly one oneOf field", 1, dropdowns.size)
            assertEquals("$model option count", count, dropdowns.single().options.size)

            val choice = dropdowns.single().options.first()
            val updated = SchemaValues.set(JsonObject(emptyMap()), "output", choice.values)
            assertEquals(choice.values, updated["output"])
        }

        val gptFields = SchemaFields.extract(schema("gpt-image-2"))
        assertEquals(3, (gptFields.first { it.key == "quality" } as ChoiceField).options.size)
        assertEquals(2, (gptFields.first { it.key == "output_format" } as ChoiceField).options.size)

        val seedreamFields = SchemaFields.extract(schema("seedream-5.0"))
        assertEquals(2, (seedreamFields.first { it.key == "size" } as ChoiceField).options.size)
    }

    @Test
    fun requiredPromptIsReportedWhenMissingOrBlank() {
        val schema = schema("nano-banana-2")

        assertTrue(validate(schema, JsonObject(emptyMap())).containsKey("prompt"))
        assertTrue(
            validate(
                schema,
                JsonObject(mapOf("prompt" to JsonPrimitive(""))),
            ).containsKey("prompt"),
        )
        assertFalse(
            validate(
                schema,
                JsonObject(
                    mapOf(
                        "model" to JsonPrimitive("nano-banana-2"),
                        "prompt" to JsonPrimitive("A quiet harbour at dawn, low tide"),
                    ),
                ),
            ).containsKey("prompt"),
        )
    }

    @Test
    fun integerRoundTripKeepsIntegerKind() {
        val values = SchemaValues.setInteger(JsonObject(emptyMap()), "seed", 42L)
        val seed = values["seed"] as JsonPrimitive
        assertFalse(seed.isString)
        assertEquals(42L, seed.longOrNull!!)
        assertEquals("42", seed.toString())

        val duration = (SchemaFields.extract(schema("wan-2.7"))
            .first { it.key == "duration" } as ChoiceField)
            .options.first()
        val selected = SchemaValues.set(JsonObject(emptyMap()), "duration", duration.value)
        val stored = selected["duration"] as JsonPrimitive
        assertFalse(stored.isString)
        assertEquals(5L, stored.longOrNull!!)

        val temperature = SchemaValues.setNumber(JsonObject(emptyMap()), "temperature", 0.5)
        val storedTemperature = temperature["temperature"] as JsonPrimitive
        assertFalse(storedTemperature.isString)
        assertEquals(0.5, storedTemperature.doubleOrNull!!, 0.0)
    }

    @Test
    fun outOfRangeIntegerIsFlagged() {
        val schema = schema("nano-banana-2")
        assertTrue(validate(schema, withSeed(2147483648L)).containsKey("seed"))
        assertTrue(validate(schema, withSeed(-2L)).containsKey("seed"))
        assertFalse(validate(schema, withSeed(7L)).containsKey("seed"))
    }

    @Test
    fun excludedKeysAreNeitherRenderedNorValidated() {
        val schema = schema("nano-banana-2")
        val fields = SchemaFields.extract(schema, excludedKeys = setOf("model"))
        assertFalse(fields.any { it.key == "model" })

        val errors = validate(schema, JsonObject(emptyMap()), excludedKeys = setOf("model"))
        assertFalse(errors.containsKey("model"))
        assertTrue(errors.containsKey("prompt"))
    }

    private fun withSeed(seed: Long): JsonObject = JsonObject(
        mapOf(
            "model" to JsonPrimitive("nano-banana-2"),
            "prompt" to JsonPrimitive("A quiet harbour at dawn"),
            "seed" to JsonPrimitive(seed),
        ),
    )

    private fun schema(model: String): JsonObject = schemas.getValue(model)

    private companion object {
        val schemas: Map<String, JsonObject> by lazy {
            val resource = checkNotNull(SchemaFormLogicTest::class.java.getResource("/amr-schema-fixture.json")) {
                "amr-schema-fixture.json is missing"
            }
            val root = OpdJson.parseToJsonElement(resource.readText()).jsonArray
            root.mapNotNull { it as? JsonObject }.associate { entry ->
                val id = entry.string("model").orEmpty()
                val endpoint = entry.objects("endpoints").first {
                    it.obj("input_schema")?.obj("properties") != null
                }
                id to endpoint.obj("input_schema")!!
            }
        }
    }
}
