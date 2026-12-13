package com.opdapk.feature.pipeline

import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.OpdJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipelineResultsTest {

    @Test
    fun `probe reports video and audio streams`() {
        val job = succeeded(
            "media.probe",
            """
            {
              "streams": [
                {
                  "index": 0,
                  "codec_name": "h264",
                  "codec_type": "video",
                  "profile": "High",
                  "width": 854,
                  "height": 480,
                  "pix_fmt": "yuv420p",
                  "sample_aspect_ratio": "1:1",
                  "r_frame_rate": "24/1",
                  "avg_frame_rate": "24/1",
                  "duration": 4.041667,
                  "bit_rate": 6656303,
                  "rotation": 90
                },
                {
                  "index": 1,
                  "codec_name": "aac",
                  "codec_type": "audio",
                  "sample_rate": 48000,
                  "channels": 2,
                  "channel_layout": "stereo",
                  "duration": 4.041667,
                  "bit_rate": 128000
                }
              ],
              "format": {
                "format_name": "mov,mp4,m4a,3gp,3g2,mj2",
                "duration": 4.041667,
                "size": 3386360,
                "bit_rate": 6702897,
                "container": "mp4"
              }
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.probe(job)

        assertFalse(outcome.failed)
        assertEquals("2 streams probed · mp4 · 0:04 · 4.0 s", outcome.headline)
        assertEquals("0:04 · 4.0 s", outcome.group("Format").row("Duration").value)
        assertEquals("3.4 MB", outcome.group("Format").row("Size").value)
        assertEquals("6703 kbit/s", outcome.group("Format").row("Bit rate").value)
        assertEquals("854 × 480 → 480 × 854 displayed", outcome.group("Video stream").row("Dimensions").value)
        assertEquals("h264 (High)", outcome.group("Video stream").row("Codec").value)
        assertEquals("24 fps", outcome.group("Video stream").row("Frame rate").value)
        assertEquals("48 kHz", outcome.group("Audio stream").row("Sample rate").value)
        assertEquals("2 channels", outcome.group("Audio stream").row("Channels").value)
        assertTrue(outcome.notes.isEmpty())
    }

    @Test
    fun `probe with an empty result says nothing was found`() {
        val outcome = PipelineResults.probe(succeeded("media.probe", "{}"))

        assertEquals("Nothing was found to probe", outcome.headline)
        assertFalse(outcome.failed)
        assertTrue(outcome.groups.isEmpty())
        assertTrue(outcome.notes.isEmpty())
    }

    @Test
    fun `failed render surfaces error checks`() {
        val job = failed(
            "media.render",
            """
            {
              "code": "invalid_request",
              "message": "the rendered output did not pass platform verification",
              "retryable": false,
              "detail": {
                "checks": [
                  { "name": "duration", "ok": false, "detail": "3.4s differs from planned 3s" },
                  { "name": "dimensions", "ok": true, "detail": "1920x1080 == planned 1920x1080" }
                ]
              }
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.render(job)

        assertTrue(outcome.failed)
        assertEquals(1, outcome.failedChecks.size)
        assertEquals("duration", outcome.failedChecks.single().name)
        assertEquals("3.4s differs from planned 3s", outcome.failedChecks.single().detail)
        assertTrue(outcome.headline.contains("Render did not finish"))
        assertTrue(outcome.headline.contains("the rendered output did not pass platform verification"))
    }

    @Test
    fun `failed verify keeps its error checks`() {
        val job = failed(
            "media.verify",
            """
            {
              "code": "verification_failed",
              "message": "Checks that failed: 2",
              "detail": {
                "checks": [
                  { "name": "max_duration", "ok": false, "detail": "601.0s <= 600s" },
                  { "name": "video_codec", "ok": true, "detail": "h264" }
                ]
              }
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.verify(job)

        assertTrue(outcome.failed)
        assertEquals("Verify did not finish: Checks that failed: 2", outcome.headline)
        assertEquals(1, outcome.failedChecks.size)
        assertEquals("max_duration", outcome.failedChecks.single().name)
        assertEquals("601.0s <= 600s", outcome.failedChecks.single().detail)
        assertFalse(outcome.failedChecks.single().ok)
    }

    @Test
    fun `verify with a false verdict is not a failed job`() {
        val job = succeeded(
            "media.verify",
            """
            {
              "ok": false,
              "checks": [
                { "name": "container", "ok": false, "detail": "webm not accepted by youtube" },
                { "name": "video_codec", "ok": true, "detail": "h264 accepted" }
              ]
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.verify(job)

        assertFalse(outcome.failed)
        assertEquals("1 of 2 checks failed", outcome.headline)
        assertTrue(outcome.failedChecks.isNotEmpty())
        assertEquals("container", outcome.failedChecks.single().name)
        assertTrue(outcome.group("Checks").row("Container").warning)
        assertFalse(outcome.group("Checks").row("Video codec").warning)
    }

    @Test
    fun `verify with a skipped check says it was not checked`() {
        val job = succeeded(
            "media.verify",
            """
            {
              "ok": true,
              "checks": [
                { "name": "pix_fmt", "ok": true, "detail": "yuv420p accepted", "skipped": true },
                { "name": "container", "ok": true, "detail": "mp4 accepted" }
              ]
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.verify(job)

        assertTrue(outcome.headline.contains("not checked"))
        val skipped = outcome.group("Checks").row("Pix fmt")
        assertTrue(skipped.value.endsWith("(not checked)"))
        assertFalse(skipped.warning)
        assertTrue(outcome.failedChecks.isEmpty())
    }

    @Test
    fun `dry run upload says nothing was sent and no token is configured`() {
        val job = succeeded(
            "media.upload",
            """
            {
              "success": true,
              "code": "dry_run",
              "platform": "vimeo",
              "file": { "name": "youtube-landscape.mp4", "bytes": 1620369 },
              "token_env": "VIMEO_ACCESS_TOKEN",
              "token_env_present": false
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.upload(job)

        assertTrue(outcome.headline.contains("nothing was sent"))
        assertTrue(outcome.headline.contains("no token"))
        assertEquals(
            "Dry run: nothing was sent · no token is configured for VIMEO_ACCESS_TOKEN",
            outcome.headline,
        )
        assertEquals("youtube-landscape.mp4", outcome.group("What was sent").row("File").value)
        assertEquals("1.6 MB", outcome.group("What was sent").row("Size").value)
    }

    @Test
    fun `attached upload never claims publication`() {
        val job = succeeded(
            "media.upload",
            """
            {
              "success": true,
              "code": "attached",
              "platform": "youtube",
              "session": "opdgw",
              "entry_url": "https://studio.youtube.com/",
              "selector": "input[type=file]",
              "file": { "name": "youtube-landscape.mp4", "bytes": 1620369 },
              "handoff_required": "operator reviews the attached file in the platform UI",
              "publication": "not_asserted",
              "requests": [
                {
                  "method": "POST",
                  "url": "https://example.test/upload",
                  "purpose": "attach file",
                  "headers": {
                    "Authorization": "Bearer secret-token-value",
                    "X-Trace": "trace-secret-value"
                  }
                }
              ],
              "synthetic_media": {
                "declared": true,
                "acknowledged": true,
                "field": "status.containsSyntheticMedia",
                "surface": "api",
                "operator_step": "set AI use to Yes in the platform UI",
                "evidence": "operator_required",
                "planned_api_payload": { "status": { "containsSyntheticMedia": true } }
              }
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.upload(job)

        assertTrue(outcome.headline.contains("platform owns the upload"))
        val texts = outcome.groups.flatMap { it.rows }.map { it.value } +
            outcome.notes.flatMap { it.lines }
        assertFalse(texts.any { it.contains("published", ignoreCase = true) })

        val requestLine = outcome.note("Requests").lines.single()
        assertTrue(requestLine.startsWith("POST https://example.test/upload"))
        assertTrue(requestLine.contains("Authorization: <redacted>"))
        assertFalse(requestLine.contains("secret-token-value"))
        assertFalse(requestLine.contains("trace-secret-value"))

        val payload = outcome.group("Planned API payload")
        assertEquals("status.containsSyntheticMedia", payload.rows.single().label)
        assertEquals("status.containsSyntheticMedia = true", payload.rows.single().value)
    }

    @Test
    fun `metadata reports trimmed fields`() {
        val job = succeeded(
            "media.metadata",
            """
            {
              "asset": { "name": "youtube-metadata.json" },
              "metadata": {
                "platform": "youtube",
                "title": "A short title",
                "description": "first line\nsecond line",
                "tags": ["a", "b"],
                "chapters": [
                  { "time": "00:00", "seconds": 0, "title": "Intro" },
                  { "time": "00:05", "seconds": 5, "title": "Next" }
                ],
                "input": { "duration": 3.0 },
                "limits": { "title_max_chars": 100, "description_max_chars": 5000, "tags_max_chars": null },
                "tags_length_rule": "comma-joined character count",
                "synthetic_media": {
                  "declared": true,
                  "field": "status.containsSyntheticMedia",
                  "value": true,
                  "surface": "api",
                  "assets": [{ "role": "clip", "model": "doubao", "sha256": "abc" }],
                  "operator_required": null
                },
                "checks": [
                  { "name": "title", "ok": true, "detail": "16 <= 100 chars" }
                ]
              },
              "trimmed": [
                { "field": "title", "limit": 100, "originalChars": 130 }
              ]
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.metadata(job)

        assertEquals(
            "Metadata written · youtube-metadata.json · 1 field trimmed to the platform limit",
            outcome.headline,
        )
        assertEquals(listOf("Title trimmed to 100 characters (was 130)"), outcome.note("Trimmed").lines)
        assertEquals("first line · second line", outcome.group("Document").row("Description").value)
        assertEquals("00:00 Intro · 00:05 Next", outcome.group("Document").row("Chapters").value)
        assertEquals("100 characters", outcome.group("Limits").row("Title").value)
        assertEquals("not enforced", outcome.group("Limits").row("Tags").value)
        assertEquals("Yes", outcome.group("Synthetic media").row("Declared").value)
        assertEquals("None — the upload sets the field", outcome.group("Synthetic media").row("Operator step").value)
        assertEquals("1 asset", outcome.group("Synthetic media").row("Assets").value)
        assertTrue(outcome.failedChecks.isEmpty())
    }

    @Test
    fun `loudness with a null integrated value shows a dash`() {
        val job = succeeded(
            "media.loudness",
            """
            {
              "integrated_lufs": null,
              "integrated_threshold_lufs": -16.0,
              "loudness_range_lu": 7.1,
              "lra_threshold_lufs": 7.0,
              "lra_low_lufs": -20.0,
              "lra_high_lufs": -12.0,
              "true_peak_dbfs": -1.0,
              "note": "two-pass measurement"
            }
            """.trimIndent(),
        )

        val outcome = PipelineResults.loudness(job)

        assertEquals("Measured loudness", outcome.headline)
        assertEquals("—", outcome.group("Loudness").row("Integrated").value)
        assertEquals("−1.0 dBFS", outcome.group("Loudness").row("True peak").value)
        assertEquals("7.1 LU", outcome.group("Loudness").row("Loudness range").value)
        assertEquals("two-pass measurement", outcome.note("Note").lines.single())
    }

    @Test
    fun `gateway names become sentence case words`() {
        assertEquals("Title max chars", PipelineResults.nameInWords("title_max_chars"))
        assertEquals("Video codec", PipelineResults.nameInWords("video_codec"))
        assertEquals("Planned video codec", PipelineResults.nameInWords("planned-video.codec"))
        assertEquals("", PipelineResults.nameInWords(""))
    }

    private fun succeeded(kind: String, resultJson: String): Job = Job(
        id = "job-succeeded",
        kind = kind,
        status = JobStatus.SUCCEEDED,
        result = OpdJson.parseToJsonElement(resultJson) as JsonObject,
    )

    private fun failed(kind: String, errorJson: String): Job = Job(
        id = "job-failed",
        kind = kind,
        status = JobStatus.FAILED,
        error = OpdJson.decodeFromJsonElement(ErrorBody.serializer(), OpdJson.parseToJsonElement(errorJson)),
    )

    private fun StepOutcome.group(title: String): ResultGroup =
        groups.firstOrNull { it.title == title }
            ?: throw AssertionError("No group \"$title\"; groups: ${groups.map { it.title }}")

    private fun ResultGroup.row(label: String): ResultRow =
        rows.firstOrNull { it.label == label }
            ?: throw AssertionError("No row \"$label\"; rows: ${rows.map { it.label }}")

    private fun StepOutcome.note(title: String): ResultLines =
        notes.firstOrNull { it.title == title }
            ?: throw AssertionError("No note \"$title\"; notes: ${notes.map { it.title }}")
}
