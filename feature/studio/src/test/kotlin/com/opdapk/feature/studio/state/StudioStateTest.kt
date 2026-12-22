package com.opdapk.feature.studio.state

import com.opdapk.core.model.AmrModel
import com.opdapk.core.model.AmrNative
import com.opdapk.core.model.Asset
import com.opdapk.core.model.AssetKind
import com.opdapk.core.model.CostEstimate
import com.opdapk.core.model.Platform
import com.opdapk.core.network.GatewayException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules a submit depends on: what a model may be asked, what the gateway will forward, and
 * what a person is told when a limit is broken. Every fixture is a slice of the live catalogue.
 */
class StudioStateTest {

    private fun jsonStrings(vararg values: String): JsonArray = JsonArray(values.map(::JsonPrimitive))


    // --- fixtures ------------------------------------------------------------------------------

    private fun imageModel(
        id: String = "seedream-5.0-flash",
        pairs: List<Pair<String, String>> = listOf("1:1" to "1K", "16:9" to "1K"),
        seed: Boolean = true,
        enabled: Boolean = true,
        maxInputImages: Int? = 10,
        edits: Boolean? = true,
    ): AmrModel {
        val branches = pairs.map { (ratio, resolution) ->
            buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("aspect_ratio", buildJsonObject { put("const", ratio) })
                        put("resolution", buildJsonObject { put("const", resolution) })
                    },
                )
            }
        }
        val properties = buildJsonObject {
            put("model", buildJsonObject { put("type", "string"); put("const", id) })
            put("prompt", buildJsonObject { put("type", "string"); put("minLength", 1) })
            put("size", buildJsonObject { put("type", "string"); put("enum", jsonStrings("1K", "2K")) })
            put("output", buildJsonObject { put("type", "object"); put("oneOf", JsonArray(branches)) })
            put("quality", buildJsonObject { put("type", "string"); put("enum", jsonStrings("high", "low")) })
            if (seed) {
                put(
                    "seed",
                    buildJsonObject {
                        put("type", "integer"); put("minimum", -1); put("maximum", 2147483647)
                    },
                )
            }
        }
        val capabilities = buildJsonObject {
            if (edits != null) put("edits", edits)
            if (maxInputImages != null) put("max_input_images", maxInputImages)
            put(
                "profiles",
                buildJsonObject {
                    put(
                        "generations",
                        buildJsonObject {
                            put(
                                "profiles",
                                kotlinx.serialization.json.buildJsonArray {
                                    pairs.forEach { (ratio, resolution) ->
                                        add(
                                            buildJsonObject {
                                                put("aspect_ratio", ratio)
                                                put("resolution", resolution)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                    put(
                        "edits",
                        buildJsonObject {
                            put(
                                "profiles",
                                kotlinx.serialization.json.buildJsonArray {
                                    pairs.take(1).forEach { (ratio, resolution) ->
                                        add(
                                            buildJsonObject {
                                                put("aspect_ratio", ratio)
                                                put("resolution", resolution)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                },
            )
        }
        return AmrModel(
            id = id,
            kind = "image",
            enabled = enabled,
            roles = listOf("cover", "budget_generation"),
            estimate = CostEstimate(kind = "fixed", min = 0.018, max = 0.018, unit = "image"),
            native = AmrNative(inputSchema = buildJsonObject { put("type", "object"); put("properties", properties) }, capabilities = capabilities),
        )
    }

    private fun videoModel(durations: List<Int> = listOf(4, 5)): AmrModel = AmrModel(
        id = "magi-2",
        kind = "video",
        roles = listOf("clip"),
        native = AmrNative(
            inputSchema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("model", buildJsonObject { put("const", "magi-2") })
                        put("prompt", buildJsonObject { put("type", "string"); put("minLength", 1) })
                        put(
                            "duration",
                            buildJsonObject {
                                put("type", "integer")
                                put("enum", JsonArray(durations.map { JsonPrimitive(it) }))
                            },
                        )
                        put("ratio", buildJsonObject { put("type", "string"); put("enum", jsonStrings("16:9", "9:16")) })
                        put(
                            "generate_audio",
                            buildJsonObject { put("type", "boolean"); put("enum", JsonArray(listOf(JsonPrimitive(true)))) },
                        )
                        put("images", buildJsonObject { put("type", "array"); put("maxItems", 5) })
                    },
                )
                put("required", jsonStrings("model", "prompt"))
            },
            capabilities = buildJsonObject {
                put(
                    "durations",
                    buildJsonObject {
                        put("values", JsonArray(durations.map { JsonPrimitive(it) }))
                        put("default", durations.first())
                    },
                )
                put("max_input_images", 5)
            },
        ),
    )

    private fun speechModel(): AmrModel = AmrModel(
        id = "byteplus-tts-2",
        kind = "audio",
        native = AmrNative(
            inputSchema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("model", buildJsonObject { put("const", "byteplus-tts-2") })
                        put(
                            "voice",
                            buildJsonObject {
                                put("type", "string")
                                put("enum", jsonStrings("zh_female_vv_uranus_bigtts", "en_male_tim_uranus_bigtts"))
                            },
                        )
                        put(
                            "parameters",
                            buildJsonObject {
                                put("type", "object")
                                put("required", jsonStrings("text"))
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("text", buildJsonObject { put("type", "string"); put("minLength", 1) })
                                        put(
                                            "audio_params",
                                            buildJsonObject {
                                                put("type", "object")
                                                put(
                                                    "properties",
                                                    buildJsonObject {
                                                        put(
                                                            "format",
                                                            buildJsonObject {
                                                                put("enum", jsonStrings("mp3", "wav"))
                                                                put("type", "string")
                                                            },
                                                        )
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            },
            limits = buildJsonObject { put("max_prompt_length", 1024) },
        ),
    )

    private fun musicModel(): AmrModel = AmrModel(
        id = "elevenlabs-music-v2",
        kind = "audio",
        native = AmrNative(
            inputSchema = buildJsonObject {
                put("type", "object")
                put(
                    "properties",
                    buildJsonObject {
                        put("model", buildJsonObject { put("const", "elevenlabs-music-v2") })
                        put(
                            "parameters",
                            buildJsonObject {
                                put("type", "object")
                                put("required", jsonStrings("prompt"))
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("prompt", buildJsonObject { put("type", "string"); put("minLength", 1) })
                                        put(
                                            "music_length_ms",
                                            buildJsonObject {
                                                put("type", "integer"); put("minimum", 10000); put("maximum", 300000)
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    },
                )
            },
            limits = buildJsonObject { put("max_prompt_length", 2000) },
        ),
    )

    private fun platform(
        id: String = "youtube",
        cover: Pair<Int, Int>? = 3840 to 2160,
        clipMaxSeconds: Int? = 43200,
        clipAspect: String? = "16:9",
        titleMax: Int? = 100,
    ): Platform = Platform(
        id = id,
        name = id.replaceFirstChar { it.uppercase() },
        profile = buildJsonObject {
            put(
                "generation",
                buildJsonObject {
                    put(
                        "targets",
                        buildJsonObject {
                            if (cover != null) {
                                put(
                                    "cover",
                                    buildJsonObject {
                                        put("width", cover.first)
                                        put("height", cover.second)
                                        put("formats", jsonStrings("jpg", "png"))
                                    },
                                )
                            }
                            put(
                                "clip",
                                buildJsonObject {
                                    put("width", 1920)
                                    put("height", 1080)
                                    if (clipAspect != null) put("aspect", clipAspect)
                                    if (clipMaxSeconds != null) put("max_seconds", clipMaxSeconds)
                                },
                            )
                        },
                    )
                },
            )
            put(
                "metadata",
                buildJsonObject { if (titleMax != null) put("title_max_chars", titleMax) },
            )
        },
    )

    private fun asset(kind: AssetKind = AssetKind.IMAGE, id: String = "as_1") = Asset(
        id = id,
        kind = kind,
        name = "cover.png",
        origin = com.opdapk.core.model.AssetOrigin.AMR,
        synthetic = true,
    )

    // --- model availability ---------------------------------------------------------------------

    @Test
    fun `text models are never offered for generation`() {
        val text = AmrModel(id = "deepseek-v4.1-flash", kind = "text", native = null)
        assertNotNull(StudioModels.unavailableReason(text))
        assertFalse(StudioModels.options(listOf(text), GenerationKind.IMAGE).any { it.available })
    }

    @Test
    fun `a disabled model stays visible with the reason`() {
        val options = StudioModels.options(listOf(imageModel(enabled = false)), GenerationKind.IMAGE)
        assertEquals(1, options.size)
        assertFalse(options.single().available)
        assertTrue(options.single().reason!!.contains("switched off"))
    }

    @Test
    fun `a model without a published schema cannot be used`() {
        val native = imageModel().native!!.copy(inputSchema = null)
        val model = imageModel().copy(native = native)
        assertTrue(StudioModels.unavailableReason(model)!!.contains("no request schema"))
    }

    @Test
    fun `available models come before unavailable ones`() {
        val options = StudioModels.options(
            listOf(imageModel(id = "z-disabled", enabled = false), imageModel(id = "a-ready")),
            GenerationKind.IMAGE,
        )
        assertEquals("a-ready", options.first().model.id)
    }

    // --- schema-derived controls ---------------------------------------------------------------

    @Test
    fun `durations never offer the provider's automatic sentinel`() {
        val model = videoModel(durations = listOf(5, -1, 4))
        assertEquals(listOf(5, 4), StudioModels.durations(model))
    }

    @Test
    fun `a platform clip limit removes longer durations`() {
        val model = videoModel(durations = listOf(2, 5, 10, 30))
        val supported = StudioModels.supportedDurations(model, platform(clipMaxSeconds = 10))
        assertEquals(listOf(2, 5, 10), supported)
    }

    @Test
    fun `without a platform every published duration stays`() {
        val model = videoModel(durations = listOf(2, 5, 30))
        assertEquals(listOf(2, 5, 30), StudioModels.supportedDurations(model, null))
    }

    @Test
    fun `output pairs follow the published branches`() {
        val model = imageModel()
        assertEquals(
            listOf(OutputPair("1:1", "1K"), OutputPair("16:9", "1K")),
            StudioModels.outputPairs(model, withReferences = false),
        )
    }

    @Test
    fun `with references only pairs the model can edit are offered`() {
        val model = imageModel(pairs = listOf("1:1" to "1K", "16:9" to "1K", "9:16" to "2K"))
        val withRefs = StudioModels.outputPairs(model, withReferences = true)
        assertEquals(listOf(OutputPair("1:1", "1K")), withRefs)
    }

    @Test
    fun `video has no seed and image publishes one`() {
        assertFalse(StudioModels.supportsSeed(videoModel()))
        assertTrue(StudioModels.supportsSeed(imageModel(seed = true)))
        assertFalse(StudioModels.supportsSeed(imageModel(seed = false)))
    }

    @Test
    fun `speech needs a voice and music does not`() {
        assertEquals(AudioKind.SPEECH, StudioModels.audioKind(speechModel()))
        assertEquals(AudioKind.MUSIC, StudioModels.audioKind(musicModel()))
        assertEquals(2, StudioModels.voices(speechModel()).size)
        assertTrue(StudioModels.voices(musicModel()).isEmpty())
    }

    @Test
    fun `a model that refuses references says so`() {
        assertFalse(StudioModels.acceptsReferences(imageModel(edits = false)))
        assertFalse(StudioModels.acceptsReferences(imageModel(maxInputImages = 0)))
        assertTrue(StudioModels.acceptsReferences(imageModel()))
    }

    @Test
    fun `the prompt limit falls back to the gateway cap`() {
        assertEquals(StudioLimits.GATEWAY_PROMPT_CHARS, StudioModels.promptLimit(imageModel()))
        assertEquals(1024, StudioModels.promptLimit(speechModel()))
    }

    // --- validation ----------------------------------------------------------------------------

    @Test
    fun `an empty prompt blocks the submit`() {
        val model = imageModel()
        val issues = issuesOf(GenerateForm(modelId = model.id), model, null)
        assertNotNull(issues.prompt)
        assertFalse(issues.isClean)
    }

    @Test
    fun `a prompt over the model limit is refused with the exact excess`() {
        val model = speechModel()
        val form = GenerateForm(kind = GenerationKind.AUDIO, modelId = model.id, prompt = "a".repeat(1025))
        val issue = issuesOf(form, model, null).prompt
        assertNotNull(issue)
        assertTrue(issue!!.contains("1025"))
        assertTrue(issue.contains("1024"))
        assertTrue(issue.contains("1"))
    }

    @Test
    fun `a gateway-reported limit outranks the catalogue`() {
        val model = imageModel()
        val form = GenerateForm(modelId = model.id, prompt = "a".repeat(50), promptLimitOverride = 10)
        assertNotNull(issuesOf(form, model, null).prompt)
    }

    @Test
    fun `speech without a voice is refused before anything is sent`() {
        val model = speechModel()
        val form = GenerateForm(kind = GenerationKind.AUDIO, modelId = model.id, prompt = "Hello")
        assertNotNull(issuesOf(form, model, null).voice)
        assertNull(issuesOf(form.copy(voice = "zh_female_vv_uranus_bigtts"), model, null).voice)
    }

    @Test
    fun `a voice the model does not publish is refused`() {
        val model = speechModel()
        val form = GenerateForm(
            kind = GenerationKind.AUDIO,
            modelId = model.id,
            prompt = "Hello",
            voice = "not-a-voice",
        )
        assertNotNull(issuesOf(form, model, null).voice)
    }

    @Test
    fun `music needs no voice`() {
        val model = musicModel()
        val form = GenerateForm(kind = GenerationKind.AUDIO, modelId = model.id, prompt = "calm piano")
        assertNull(issuesOf(form, model, null).voice)
        assertTrue(issuesOf(form, model, null).isClean)
    }

    @Test
    fun `a video duration outside the published set is refused`() {
        val model = videoModel(durations = listOf(4, 5))
        val form = GenerateForm(kind = GenerationKind.VIDEO, modelId = model.id, prompt = "x", durationSec = 7)
        assertNotNull(issuesOf(form, model, null).duration)
    }

    @Test
    fun `a video duration over the platform clip limit is refused`() {
        val model = videoModel(durations = listOf(4, 5, 30))
        val form = GenerateForm(kind = GenerationKind.VIDEO, modelId = model.id, prompt = "x", durationSec = 30)
        val issues = issuesOf(form, model, platform(clipMaxSeconds = 10))
        assertNotNull(issues.duration)
        assertTrue(issues.duration!!.contains("10"))
    }

    @Test
    fun `video refuses a seed outright`() {
        val model = videoModel()
        val form = GenerateForm(kind = GenerationKind.VIDEO, modelId = model.id, prompt = "x", durationSec = 4, seedText = "7")
        assertNotNull(issuesOf(form, model, null).seed)
    }

    @Test
    fun `a seed the model does not publish is refused`() {
        val model = imageModel(seed = false)
        val form = GenerateForm(modelId = model.id, prompt = "x", seedText = "7")
        assertNotNull(issuesOf(form, model, null).seed)
    }

    @Test
    fun `a seed outside the published range is refused`() {
        val model = imageModel()
        val form = GenerateForm(modelId = model.id, prompt = "x", seedText = "99999999999")
        assertNotNull(issuesOf(form, model, null).seed)
    }

    @Test
    fun `too many references are refused with the published maximum`() {
        val model = imageModel(maxInputImages = 2)
        val form = GenerateForm(modelId = model.id, prompt = "x", referenceIds = listOf("a", "b", "c"))
        val issue = issuesOf(form, model, null).references
        assertNotNull(issue)
        assertTrue(issue!!.contains("2"))
    }

    @Test
    fun `a platform without an image target blocks an image submit`() {
        val model = imageModel()
        val form = GenerateForm(modelId = model.id, prompt = "x", platformId = "pornhub")
        val issues = issuesOf(form, model, platform(id = "pornhub", cover = null))
        assertNotNull(issues.platform)
    }

    @Test
    fun `the first problem reads in form order`() {
        val model = imageModel()
        val issues = issuesOf(GenerateForm(modelId = model.id), model, null)
        assertEquals(issues.prompt, issues.first)
    }

    // --- submission ----------------------------------------------------------------------------

    @Test
    fun `the submission drops keys the gateway refuses to forward`() {
        val model = imageModel()
        val form = GenerateForm(
            modelId = model.id,
            prompt = " a cat ",
            params = JsonObject(
                mapOf(
                    "quality" to JsonPrimitive("high"),
                    "prompt" to JsonPrimitive("ignored"),
                    "images" to JsonPrimitive("ignored"),
                    "seed" to JsonPrimitive(4),
                ),
            ),
        )
        val submission = buildSubmission(form, model)
        assertEquals(listOf("quality"), submission.params.keys.toList())
        assertEquals("a cat", submission.prompt)
    }

    @Test
    fun `a platform removes output and size from params`() {
        val model = imageModel()
        val form = GenerateForm(
            modelId = model.id,
            prompt = "x",
            platformId = "youtube",
            params = JsonObject(
                mapOf(
                    "output" to JsonObject(mapOf("aspect_ratio" to JsonPrimitive("1:1"), "resolution" to JsonPrimitive("1K"))),
                    "size" to JsonPrimitive("2K"),
                    "quality" to JsonPrimitive("low"),
                ),
            ),
        )
        val submission = buildSubmission(form, model)
        assertFalse(submission.params.containsKey("output"))
        assertFalse(submission.params.containsKey("size"))
        assertTrue(submission.params.containsKey("quality"))
    }

    @Test
    fun `an image seed goes through the route field, not params`() {
        val model = imageModel()
        val form = GenerateForm(modelId = model.id, prompt = "x", seedText = "42")
        val submission = buildSubmission(form, model)
        assertEquals(42L, submission.seed)
        assertFalse(submission.params.containsKey("seed"))
    }

    @Test
    fun `video never carries a seed and keeps its duration`() {
        val model = videoModel()
        val form = GenerateForm(kind = GenerationKind.VIDEO, modelId = model.id, prompt = "x", durationSec = 5, seedText = "42")
        val submission = buildSubmission(form, model)
        assertNull(submission.seed)
        assertEquals(5, submission.durationSec)
    }

    @Test
    fun `speech puts the text into the published parameter field`() {
        val model = speechModel()
        val form = GenerateForm(
            kind = GenerationKind.AUDIO,
            modelId = model.id,
            prompt = "Hello there",
            voice = "zh_female_vv_uranus_bigtts",
        )
        val submission = buildSubmission(form, model)
        assertNull(submission.prompt)
        assertEquals("Hello there", submission.params["text"]?.let { (it as JsonPrimitive).content })
        assertEquals("zh_female_vv_uranus_bigtts", submission.voice)
    }

    @Test
    fun `music puts the prompt into the published parameter field`() {
        val model = musicModel()
        val form = GenerateForm(kind = GenerationKind.AUDIO, modelId = model.id, prompt = "calm piano")
        val submission = buildSubmission(form, model)
        assertNull(submission.prompt)
        assertEquals("calm piano", submission.params["prompt"]?.let { (it as JsonPrimitive).content })
        assertNull(submission.voice)
    }

    @Test
    fun `audio params outside the published parameter object are dropped`() {
        val model = speechModel()
        val form = GenerateForm(
            kind = GenerationKind.AUDIO,
            modelId = model.id,
            prompt = "Hello",
            voice = "zh_female_vv_uranus_bigtts",
            params = JsonObject(mapOf("quality" to JsonPrimitive("high"))),
        )
        val submission = buildSubmission(form, model)
        assertFalse(submission.params.containsKey("quality"))
    }

    @Test
    fun `a first-frame reference disables the ratio field with the reason`() {
        val model = videoModel().let { base ->
            val schema = base.native!!.inputSchema!!
            val withRule = JsonObject(
                schema + (
                    "allOf" to kotlinx.serialization.json.buildJsonArray {
                        add(
                            buildJsonObject {
                                put(
                                    "then",
                                    buildJsonObject {
                                        put(
                                            "properties",
                                            buildJsonObject {
                                                put("ratio", buildJsonObject { put("const", "adaptive") })
                                            },
                                        )
                                    },
                                )
                            },
                        )
                    }
                    ),
            )
            val native = base.native!!
            base.copy(native = native.copy(inputSchema = withRule))
        }
        val disabled = StudioModels.schemaDisabled(model, hasReferences = true)
        assertTrue(disabled.containsKey("ratio"))
        assertTrue(StudioModels.schemaDisabled(model, hasReferences = false).isEmpty())
    }

    @Test
    fun `an untouched form shows no problem but still cannot be sent`() {
        val model = speechModel()
        val form = GenerateForm(kind = GenerationKind.AUDIO, modelId = model.id)
        val issues = issuesOf(form, model, null)
        assertFalse(issues.isClean)
        assertTrue(issues.withoutMissing(form).isClean)
    }

    @Test
    fun `a wrong value shows before any attempt to send`() {
        val model = imageModel()
        val form = GenerateForm(modelId = model.id, prompt = "x", seedText = "abc")
        assertNotNull(issuesOf(form, model, null).withoutMissing(form).seed)
    }

    // --- cover ---------------------------------------------------------------------------------

    @Test
    fun `an untouched cover shows no problem and a missing background file does`() {
        val empty = CoverForm()
        assertTrue(coverIssues(empty, listOf("title-band"), null, null).withoutMissing(empty).isClean)
        val gone = CoverForm(backgroundAssetId = "as_gone")
        assertNotNull(coverIssues(gone, emptyList(), null, null).withoutMissing(gone).background)
    }

    @Test
    fun `a cover needs a platform, a background and a title`() {
        val issues = coverIssues(CoverForm(), listOf("title-band"), null, null)
        assertNotNull(issues.platform)
        assertNotNull(issues.background)
        assertNotNull(issues.title)
    }

    @Test
    fun `the platform title limit caps the cover title`() {
        val form = CoverForm(platformId = "youtube", backgroundAssetId = "as_1", title = "a".repeat(101))
        val issues = coverIssues(form, listOf("title-band"), platform(), asset())
        assertNotNull(issues.title)
        assertTrue(issues.title!!.contains("100"))
    }

    @Test
    fun `without a platform limit the gateway cap applies`() {
        assertEquals(StudioLimits.GATEWAY_COVER_TITLE_CHARS, coverTitleLimit(platform(titleMax = null)))
        val form = CoverForm(platformId = "x", backgroundAssetId = "as_1", title = "a".repeat(4001))
        assertNotNull(coverIssues(form, emptyList(), platform(id = "x", titleMax = null), asset()).title)
    }

    @Test
    fun `a non-image background is refused`() {
        val form = CoverForm(platformId = "youtube", backgroundAssetId = "as_1", title = "Title")
        assertNotNull(coverIssues(form, emptyList(), platform(), asset(kind = AssetKind.VIDEO)).background)
    }

    @Test
    fun `a synthetic background is disclosed in the notes`() {
        val form = CoverForm(platformId = "youtube", backgroundAssetId = "as_1", title = "Title")
        val issues = coverIssues(form, emptyList(), platform(), asset())
        assertTrue(issues.isClean)
        assertTrue(issues.notes.any { it.contains("AI-generated") })
    }

    @Test
    fun `a template the gateway does not have is refused`() {
        val form = CoverForm(templateId = "missing", platformId = "youtube", backgroundAssetId = "as_1", title = "Title")
        assertNotNull(coverIssues(form, listOf("title-band"), platform(), asset()).template)
    }

    @Test
    fun `the cover submission trims and drops an empty subtitle`() {
        val submission = buildCoverSubmission(
            CoverForm(templateId = "title-band", platformId = "youtube", backgroundAssetId = "as_1", title = "  Title  ", subtitle = "   "),
        )
        assertEquals("Title", submission.title)
        assertNull(submission.subtitle)
        assertEquals("as_1", submission.backgroundAssetId)
    }

    // --- provenance ----------------------------------------------------------------------------

    @Test
    fun `provenance reads the manifest rows`() {
        val asset = asset().copy(
            provenance = buildJsonObject {
                put("model", "gpt-image-2.6-flare")
                put("provider", "amr")
                put("provider_task_id", "mit_123")
                put("finished_at", "2026-12-11T23:48:07Z")
                put(
                    "output",
                    buildJsonObject {
                        put("sha256", "abc123")
                        put("width", 1024)
                        put("height", 1024)
                    },
                )
                put("request", buildJsonObject { put("prompt", "a cat") })
            },
        )
        val summary = provenanceOf(asset)!!
        assertEquals("gpt-image-2.6-flare", summary.model)
        assertEquals("mit_123", summary.providerTaskId)
        assertEquals("1024×1024", summary.dimensions)
        assertEquals("abc123", summary.sha256)
        assertEquals("a cat", summary.prompt)
        assertTrue(summary.synthetic)
    }

    @Test
    fun `a cover manifest names its background`() {
        val asset = asset().copy(
            provenance = buildJsonObject {
                put("provider", "local-compose")
                put(
                    "request",
                    buildJsonObject {
                        put(
                            "references",
                            kotlinx.serialization.json.buildJsonArray {
                                add(buildJsonObject { put("role", "background"); put("name", "cover.png") })
                            },
                        )
                    },
                )
            },
        )
        assertEquals("cover.png", provenanceOf(asset)!!.backgroundName)
    }

    @Test
    fun `an asset without provenance yields nothing`() {
        assertNull(provenanceOf(asset()))
    }

    @Test
    fun `a job's input summary reads model and prompt`() {
        val input = buildJsonObject {
            put("model", "seedream-5.0-flash")
            put("prompt", "a cat")
            put("platform", "youtube")
        }
        val summary = jobInputOf(input)
        assertEquals("seedream-5.0-flash", summary.model)
        assertEquals("a cat", summary.prompt)
        assertEquals("youtube", summary.platform)
        assertFalse(jobInputOf(null).hasAnything)
    }

    // --- errors --------------------------------------------------------------------------------

    @Test
    fun `an unsupported params field names the field`() {
        val error = com.opdapk.core.network.GatewayException(
            code = "invalid_request",
            message = "params contain fields that cannot be forwarded",
            httpStatus = 400,
            detail = buildJsonObject { put("unsupported", jsonStrings("n")) },
        )
        val message = StudioErrors.from(error, GenerationKind.IMAGE)
        assertEquals(listOf("n"), message.unsupported)
        assertTrue(message.body.contains("n"))
        assertFalse(message.body.contains("0.00"))
    }

    @Test
    fun `a video tier refusal says what happened and that nothing was charged`() {
        val error = com.opdapk.core.network.GatewayException(
            code = "quota_exceeded",
            message = "video submit failed (HTTP 429)",
            httpStatus = 402,
        )
        val message = StudioErrors.from(error, GenerationKind.VIDEO)
        assertTrue(message.title.contains("video"))
        assertTrue(message.body.contains("tier limit"))
        assertTrue(message.body.contains("nothing was charged", ignoreCase = true))
    }

    @Test
    fun `a daily budget refusal says the allowance is used up`() {
        val error = com.opdapk.core.network.GatewayException(
            code = "budget_exceeded",
            message = "daily paid generation budget is exhausted",
            httpStatus = 429,
        )
        val message = StudioErrors.from(error)
        assertTrue(message.title.contains("budget", ignoreCase = true))
        assertTrue(message.body.contains("nothing was charged", ignoreCase = true))
    }

    @Test
    fun `a speech submit without a voice is explained`() {
        val error = com.opdapk.core.network.GatewayException(
            code = "invalid_request",
            message = "voice is required for speech generation",
            httpStatus = 400,
            detail = buildJsonObject { put("field", "voice") },
        )
        assertTrue(StudioErrors.from(error, GenerationKind.AUDIO).body.contains("voice"))
    }

    @Test
    fun `an offline gateway is reported as out of reach`() {
        val error = com.opdapk.core.network.GatewayException.transport(
            com.opdapk.core.network.GatewayException.UNREACHABLE,
            "failed to connect",
        )
        val message = StudioErrors.from(error)
        assertTrue(message.title.contains("out of reach"))
        assertTrue(message.retryable)
    }

    @Test
    fun `a refused certificate is explained in the client's words, pinned or not`() {
        // An unpinned gateway has no saved certificate, so it must not be told one "changed".
        val untrusted = "The gateway's certificate is not trusted by this phone."
        val error = com.opdapk.core.network.GatewayException.transport(
            com.opdapk.core.network.GatewayException.TLS_REJECTED,
            untrusted,
        )
        val message = StudioErrors.from(error)
        assertEquals(untrusted, message.body)
        assertFalse(message.title.contains("changed"))
    }

    @Test
    fun `a clip over the platform limit is explained with the maximum`() {
        val error = com.opdapk.core.network.GatewayException(
            code = "invalid_request",
            message = "durationSec exceeds the platform clip limit",
            httpStatus = 400,
            detail = buildJsonObject { put("maxSeconds", 600) },
        )
        assertTrue(StudioErrors.from(error, GenerationKind.VIDEO).body.contains("600"))
    }

    // --- jobs ----------------------------------------------------------------------------------

    @Test
    fun `only this module's jobs are studio jobs`() {
        assertTrue(StudioJobs.isStudio("amr.image"))
        assertTrue(StudioJobs.isStudio("amr.audio"))
        assertTrue(StudioJobs.isStudio("compose.cover"))
        assertFalse(StudioJobs.isStudio("media.render"))
        assertFalse(StudioJobs.isStudio("od.export"))
    }

    @Test
    fun `a schema-disabled field is never sent`() {
        val model = imageModel()
        val form = GenerateForm(
            modelId = model.id,
            prompt = "x",
            params = JsonObject(mapOf("quality" to JsonPrimitive("high"))),
            gatewayUnsupported = mapOf("quality" to "The gateway has no request path for this field."),
        )
        assertFalse(buildSubmission(form, model).params.containsKey("quality"))
    }

    @Test
    fun `a gateway-refused field stays disabled for the next attempt`() {
        val model = imageModel()
        val form = GenerateForm(modelId = model.id, prompt = "x", gatewayUnsupported = mapOf("n" to "No path."))
        assertTrue(unsupportedFieldsOf(form, model).containsKey("n"))
    }

    @Test
    fun `a cover manifest names its template too`() {
        val asset = asset().copy(
            provenance = buildJsonObject {
                put(
                    "request",
                    buildJsonObject {
                        put(
                            "references",
                            kotlinx.serialization.json.buildJsonArray {
                                add(buildJsonObject { put("role", "background"); put("name", "cover.png") })
                                add(buildJsonObject { put("role", "template"); put("name", "title-band.html") })
                            },
                        )
                    },
                )
            },
        )
        val summary = provenanceOf(asset)!!
        assertEquals("cover.png", summary.backgroundName)
        assertEquals("title-band.html", summary.template)
    }

    @Test
    fun `model card tags name only the produced media output`() {
        val image = imageModel().copy(outputModalities = listOf("image"))
        assertEquals(listOf("Image"), StudioModels.outputTags(image))
        assertEquals(listOf("Video"), StudioModels.outputTags(videoModel()))
        val music = AmrModel(
            id = "elevenlabs-music-v2",
            kind = "audio",
            outputModalities = listOf("audio"),
            native = AmrNative(
                inputSchema = buildJsonObject {
                    put(
                        "properties",
                        buildJsonObject {
                            put(
                                "parameters",
                                buildJsonObject {
                                    put("required", jsonStrings("prompt"))
                                    put("properties", buildJsonObject { put("prompt", buildJsonObject { put("type", "string") }) })
                                },
                            )
                        },
                    )
                },
            ),
        )
        assertEquals(listOf("Music"), StudioModels.outputTags(music))
    }

    @Test
    fun `a tag that repeats the chosen kind is left out`() {
        assertEquals(emptyList<String>(), StudioModels.distinctTags(imageModel(), GenerationKind.IMAGE))
        assertEquals(listOf("Speech"), StudioModels.distinctTags(speechModel(), GenerationKind.AUDIO))
    }

    @Test
    fun `an unconfigured host names the one thing to set`() {
        fun body(message: String) = StudioErrors.from(
            GatewayException(code = "not_configured", message = message, httpStatus = 503),
        ).body
        assertTrue(body("AMR is not configured").contains("AMR_API_KEY"))
        assertTrue(body("AMR base URL is invalid").contains("AMR_BASE_URL"))
        assertFalse(body("ffmpeg is not available").contains("AMR"))
    }

    @Test
    fun `model card descriptions carry one or two curated use cases`() {
        val known = StudioModels.useCases(imageModel(id = "gpt-image-2.6-flare"))
        assertTrue(known.isNotEmpty())
        assertTrue(known.size <= 2)
        val unknown = StudioModels.useCases(imageModel(id = "future-model"))
        assertTrue(unknown.single().contains("Image"))
        assertTrue(StudioModels.useCases(videoModel()).size <= 2)
    }

    @Test
    fun `the first asset of a job resolves from the cache`() {
        val assets = listOf(asset(id = "a"), asset(id = "b"))
        assertEquals("a", firstAssetOf(listOf("a", "b"), assets)?.id)
        assertNull(firstAssetOf(listOf("missing"), assets))
        assertNull(firstAssetOf(emptyList(), assets))
    }
}
