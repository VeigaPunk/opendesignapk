package com.opdapk.core.designsystem.schema

import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.obj
import com.opdapk.core.model.objects
import com.opdapk.core.model.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the pure schema layer against a trimmed copy of the 2026-12-11 AMR catalogue: the four
 * native audio entries plus four image/video entries, kept verbatim including nested `parameters`
 * objects, integer ranges, booleans with and without defaults, and the `output` pair object.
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

        val output = fields[3] as GroupField
        assertEquals("Output", output.title)
        assertEquals(listOf("aspect_ratio", "resolution"), output.fields.map { it.key })
        val aspectRatio = output.fields[0] as ChoiceField
        assertEquals(10, aspectRatio.options.size)
        assertFalse(aspectRatio.segmented)
        val resolution = output.fields[1] as ChoiceField
        assertEquals(listOf("1K", "2K", "4K"), resolution.options.map { it.label })
        assertTrue(resolution.segmented)

        val seed = fields[4] as NumberField
        assertTrue(seed.integer)
        assertFalse(seed.slider)
        assertEquals(NumberControl.Stepper, seed.control)
        assertEquals(-1.0, seed.minimum!!, 0.0)
        assertEquals(2147483647.0, seed.maximum!!, 0.0)

        val thinking = fields[5] as ChoiceField
        assertEquals(listOf("minimal", "high"), thinking.options.map { it.value.content })
        assertEquals(listOf("Minimal", "High"), thinking.options.map { it.label })
        assertTrue(thinking.segmented)
        assertEquals("minimal", thinking.default?.value?.content)

        val webSearch = fields[6] as SwitchField
        assertEquals(false, webSearch.default)
        assertEquals(BooleanControl.Switch, webSearch.control)

        val imageSearch = fields[7] as SwitchField
        assertEquals(false, imageSearch.default)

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
        assertEquals(5L, duration.default?.value?.longOrNull)

        val resolution = fields.first { it.key == "resolution" } as ChoiceField
        assertEquals(2, resolution.options.size)
        assertTrue(resolution.segmented)

        val magi = SchemaFields.extract(schema("magi-2"))
        assertFalse(magi.any { it.key == "images" })
        val generateAudio = magi.first { it.key == "generate_audio" } as SwitchField
        assertEquals(true, generateAudio.default)
        assertEquals(BooleanControl.Switch, generateAudio.control)
        assertEquals(true, generateAudio.lockedValue)
    }

    @Test
    fun outputGroupExposesPublishedPairEnums() {
        val expectedAspects = mapOf("gpt-image-2" to 9, "nano-banana-2" to 10)
        for ((model, aspectCount) in expectedAspects) {
            val output = SchemaFields.extract(schema(model)).first { it.key == "output" } as GroupField
            assertEquals("$model pair fields", listOf("aspect_ratio", "resolution"), output.fields.map { it.key })
            assertEquals("$model aspect count", aspectCount, (output.fields[0] as ChoiceField).options.size)
        }
    }

    @Test
    fun objectOneOfStillWritesTheWholeObject() {
        val schema = schemaOf(
            """
            {"type":"object","properties":{
              "output":{"type":"object","oneOf":[
                {"type":"object","properties":{
                  "aspect_ratio":{"const":"1:1"},
                  "resolution":{"const":"1K"}
                }},
                {"type":"object","properties":{
                  "aspect_ratio":{"const":"4:3"},
                  "resolution":{"const":"1K"}
                }}
              ]}
            },"required":[]}
            """,
        )
        val output = SchemaFields.extract(schema).single() as OneOfField
        assertEquals(2, output.options.size)
        assertEquals("1:1 · 1K", output.options.first().label)

        val updated = SchemaValues.set(JsonObject(emptyMap()), "output", output.options.first().values)
        assertEquals(output.options.first().values, updated["output"])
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
    fun constIsNeverRequiredValidated() {
        val errors = validate(schema("nano-banana-2"), JsonObject(emptyMap()))
        assertFalse("model is supplied by the app and must not be a user error", errors.containsKey("model"))
        assertTrue(errors.containsKey("prompt"))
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

    @Test
    fun rawNamesGetReadableLabelsAndRealTitlesAreKept() {
        assertEquals("Number of images", SchemaLabels.field("n", null))
        assertEquals("Number of images", SchemaLabels.field("n", "N"))
        assertEquals("Output format", SchemaLabels.field("output_format", "Output Format"))
        assertEquals("Picture count", SchemaLabels.field("n", "Picture count"))
        assertEquals("First frame", SchemaLabels.value(JsonPrimitive("first_frame")))
        for (kept in listOf("16:9", "1080p", "1K", "en-us", "zh_female_vv2", "pNInz6obpgDQGcFmaJgB")) {
            assertEquals(kept, SchemaLabels.value(JsonPrimitive(kept)))
        }
        assertEquals("44100", SchemaLabels.value(JsonPrimitive(44100)))
    }

    @Test
    fun theFirstPressStartsAtTheMinimumAndTheEndsStopTheButtons() {
        val schema = schemaOf("""{"type":"object","properties":{"n":{"type":"integer","minimum":1,"maximum":10}}}""")
        val count = SchemaFields.extract(schema).single() as NumberField

        assertEquals(1.0, SchemaSteps.next(count, null, up = true), 0.0)
        assertEquals(2.0, SchemaSteps.next(count, 1.0, up = true), 0.0)
        assertEquals(1.0, SchemaSteps.next(count, 2.0, up = false), 0.0)
        assertFalse(SchemaSteps.canMove(count, 1.0, up = false))
        assertFalse(SchemaSteps.canMove(count, 10.0, up = true))
        assertTrue(SchemaSteps.canMove(count, null, up = false))
        assertEquals("1 to 10", SchemaSteps.rangeHint(count))

        val seed = SchemaFields.extract(schema("nano-banana-2")).first { it.key == "seed" } as NumberField
        assertNull("a technical bound is not a hint", SchemaSteps.rangeHint(seed))
    }

    @Test
    fun unsupportedFieldsStayVisibleButAreNeverValidated() {
        val schema = schema("nano-banana-2")
        val reason = "The gateway cannot forward this field."
        val values = withSeed(2147483648L)

        assertTrue(validate(schema, values).containsKey("seed"))
        val errors = validate(schema, values, unsupported = mapOf("seed" to reason))
        assertFalse("the user cannot fix a field the gateway refuses", errors.containsKey("seed"))

        val rows = SchemaFormState.rows(SchemaFields.extract(schema), mapOf("seed" to reason))
        val row = rows.first { it.path == "seed" } as FormRow.Unsupported
        assertEquals(reason, row.reason)
        assertEquals("Seed", row.field.title)
    }

    @Test
    fun audioEntriesExposeNestedParametersGroups() {
        val music = SchemaFields.extract(schema("elevenlabs-music-v2"))
        assertEquals(listOf("model", "parameters"), music.map { it.key })
        val musicParameters = music[1] as GroupField
        assertTrue(musicParameters.required)
        assertEquals("Advanced parameters", musicParameters.title)
        assertEquals(
            listOf("prompt", "music_length_ms", "force_instrumental"),
            musicParameters.fields.map { it.key },
        )
        assertTrue((musicParameters.fields[0] as TextField).required)
        val length = musicParameters.fields[1] as NumberField
        assertTrue(length.integer)
        assertEquals(NumberControl.Stepper, length.control)
        val forceInstrumental = musicParameters.fields[2] as SwitchField
        assertEquals(BooleanControl.TriState, forceInstrumental.control)
        assertNull(forceInstrumental.default)

        val musicErrors = validate(
            schema("elevenlabs-music-v2"),
            JsonObject(
                mapOf(
                    "model" to JsonPrimitive("elevenlabs-music-v2"),
                    "parameters" to JsonObject(emptyMap()),
                ),
            ),
        )
        assertTrue(musicErrors.containsKey("parameters.prompt"))

        val speech = SchemaFields.extract(schema("byteplus-tts-2"))
        val voice = speech[1] as ChoiceField
        assertEquals(10, voice.options.size)
        assertFalse(voice.segmented)
        assertTrue(voice.required)
        val speechParameters = speech[2] as GroupField
        assertTrue(speechParameters.required)
        assertEquals(listOf("text", "audio_params"), speechParameters.fields.map { it.key })
        assertTrue((speechParameters.fields[0] as TextField).required)
        val audioParams = speechParameters.fields[1] as GroupField
        assertEquals("Audio settings", audioParams.title)
        val format = audioParams.fields.first { it.key == "format" } as ChoiceField
        assertEquals("mp3", format.default?.value?.content)
        assertEquals(listOf("MP3", "WAV", "PCM", "Ogg Opus"), format.options.map { it.label })
        val speechRate = audioParams.fields.first { it.key == "speech_rate" } as NumberField
        assertEquals(NumberControl.Stepper, speechRate.control)
        assertEquals(-50.0, speechRate.minimum!!, 0.0)
        assertEquals(100.0, speechRate.maximum!!, 0.0)

        val elevenParameters = (SchemaFields.extract(schema("elevenlabs-v3"))
            .first { it.key == "parameters" } as GroupField)
        assertTrue((elevenParameters.fields.first { it.key == "text" } as TextField).required)
        val voiceSettings = elevenParameters.fields.first { it.key == "voice_settings" } as GroupField
        val speed = voiceSettings.fields.first { it.key == "speed" } as NumberField
        assertTrue(speed.slider)
        val speakerBoost = voiceSettings.fields.first { it.key == "use_speaker_boost" } as SwitchField
        assertEquals(BooleanControl.TriState, speakerBoost.control)

        val soundParameters = SchemaFields.extract(schema("elevenlabs-sound-v3"))
            .first { it.key == "parameters" } as GroupField
        val soundText = soundParameters.fields.first { it.key == "text" } as TextField
        assertTrue(soundText.required)
        val loop = soundParameters.fields.first { it.key == "loop" } as SwitchField
        assertEquals(BooleanControl.TriState, loop.control)
        val durationSeconds = soundParameters.fields.first { it.key == "duration_seconds" } as NumberField
        assertFalse(durationSeconds.integer)
        assertEquals(NumberControl.Stepper, durationSeconds.control)
    }

    @Test
    fun booleansWithoutDefaultsStayTriState() {
        val loop = nestedField("elevenlabs-sound-v3", "parameters", "loop") as SwitchField
        assertEquals(BooleanControl.TriState, loop.control)
        assertNull(loop.default)

        val webSearch = SchemaFields.extract(schema("nano-banana-2"))
            .first { it.key == "web_search" } as SwitchField
        assertEquals(BooleanControl.Switch, webSearch.control)
        assertEquals(false, webSearch.default)
    }

    @Test
    fun boundedIntegersUseStepperWhileSmallFloatRangesUseSlider() {
        val schema = schemaOf(
            """
            {"type":"object","properties":{
              "n":{"type":"integer","minimum":1,"maximum":10},
              "temperature":{"type":"number","minimum":0,"maximum":1},
              "frame_duration_ms":{"type":"integer","minimum":20,"maximum":2000,"multipleOf":10}
            }}
            """,
        )
        val fields = SchemaFields.extract(schema)

        val n = fields[0] as NumberField
        assertEquals(NumberControl.Stepper, n.control)
        assertFalse(n.slider)
        assertEquals(1.0, n.step, 0.0)

        val temperature = fields[1] as NumberField
        assertEquals(NumberControl.Slider, temperature.control)
        assertTrue(temperature.slider)

        val frameDuration = fields[2] as NumberField
        assertEquals(NumberControl.Slider, frameDuration.control)
        assertEquals(10.0, frameDuration.step, 0.0)
        assertTrue(frameDuration.stepped)
    }

    @Test
    fun defaultsArePreselectedWithoutWritingUntouchedKeys() {
        val fields = SchemaFields.extract(schema("gpt-image-2"))
        val quality = fields.first { it.key == "quality" } as ChoiceField
        val outputFormat = fields.first { it.key == "output_format" } as ChoiceField
        val values = JsonObject(emptyMap())

        assertEquals("low", quality.default?.value?.content)
        assertEquals(listOf("Low", "Medium", "High"), quality.options.map { it.label })
        assertEquals(listOf("low", "medium", "high"), quality.options.map { it.value.content })
        assertEquals(JsonPrimitive("low"), SchemaFormState.effective(quality, values))
        assertEquals("png", SchemaFormState.effective(outputFormat, values)?.let { (it as JsonPrimitive).content })
        assertFalse(SchemaFormState.isSet(values, "quality"))
        assertFalse(SchemaFormState.isSet(values, "output_format"))
        assertTrue(values.isEmpty())

        val seed = SchemaFields.extract(schema("nano-banana-2"))
            .first { it.key == "seed" } as NumberField
        val callerDefaults = JsonObject(mapOf("seed" to JsonPrimitive(7)))
        assertEquals(JsonPrimitive(7), SchemaFormState.effective(seed, values, callerDefaults))
        assertFalse(values.containsKey("seed"))

        // A published schema default wins over a caller default.
        val qualityDefaults = JsonObject(mapOf("quality" to JsonPrimitive("high")))
        assertEquals(JsonPrimitive("low"), SchemaFormState.effective(quality, values, qualityDefaults))
    }

    private fun nestedField(model: String, group: String, key: String): SchemaField {
        val groupField = SchemaFields.extract(schema(model)).first { it.key == group } as GroupField
        return groupField.fields.first { it.key == key }
    }

    private fun withSeed(seed: Long): JsonObject = JsonObject(
        mapOf(
            "model" to JsonPrimitive("nano-banana-2"),
            "prompt" to JsonPrimitive("A quiet harbour at dawn"),
            "seed" to JsonPrimitive(seed),
        ),
    )

    private fun schema(model: String): JsonObject = schemas.getValue(model)

    private fun schemaOf(text: String): JsonObject =
        OpdJson.parseToJsonElement(text).jsonObject

    private companion object {
        val schemas: Map<String, JsonObject> by lazy {
            val resource = checkNotNull(SchemaFormLogicTest::class.java.getResource("/amr-schema-fixture.json")) {
                "amr-schema-fixture.json is missing"
            }
            val root = OpdJson.parseToJsonElement(resource.readText()).jsonArray
            root.mapNotNull { it as? JsonObject }.associate { entry ->
                val id = entry.string("id").orEmpty()
                val endpoint = entry.objects("endpoints").first {
                    it.obj("inputSchema")?.obj("properties") != null
                }
                id to endpoint.obj("inputSchema")!!
            }
        }
    }
}
