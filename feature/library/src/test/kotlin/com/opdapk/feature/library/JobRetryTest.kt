package com.opdapk.feature.library

import com.opdapk.core.model.ClipRange
import com.opdapk.core.model.ErrorBody
import com.opdapk.core.model.JobKinds
import com.opdapk.core.model.JobStatus
import com.opdapk.core.model.MetadataRequest
import com.opdapk.core.model.OpdJson
import com.opdapk.core.model.PlanRequest
import com.opdapk.core.model.ProbeRequest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the job screen may offer a failed or cancelled job, and what it must never offer. */
class JobRetryTest {

    private fun failed(
        kind: String,
        input: JsonObject? = null,
        retryable: Boolean = true,
    ) = job(
        id = "job-1",
        kind = kind,
        status = JobStatus.FAILED,
        input = input,
        error = ErrorBody(code = "upstream_error", message = "The job failed.", retryable = retryable),
    )

    private fun available(plan: RetryPlan): RetryPlan.Available = when (plan) {
        is RetryPlan.Available -> plan
        is RetryPlan.Unavailable -> throw AssertionError("Expected an available retry, got: ${plan.reason}")
    }

    private fun reason(plan: RetryPlan): String = when (plan) {
        is RetryPlan.Unavailable -> plan.reason
        is RetryPlan.Available -> throw AssertionError("Expected the retry to be unavailable, got: ${plan.request}")
    }

    @Test
    fun paidGenerationKindsAreNeverOfferedAgain() {
        listOf(JobKinds.AMR_IMAGE, JobKinds.AMR_VIDEO, JobKinds.AMR_AUDIO).forEach { kind ->
            val text = reason(retryPlan(failed(kind, jsonObject("""{"prompt":"a quiet beach"}""")))).lowercase()

            assertTrue("the reason for $kind must mention the paid run: $text", text.contains("paid"))
            assertTrue("the reason for $kind must say it would start again: $text", text.contains("again"))
        }
    }

    @Test
    fun mediaUploadIsNeverOfferedAgainEvenWhenTheErrorSaysRetryable() {
        val plan = retryPlan(
            failed(
                JobKinds.MEDIA_UPLOAD,
                input = jsonObject("""{"assetId":"asset-1","platform":"youtube"}"""),
                retryable = true,
            ),
        )

        assertTrue("a retryable error must not make an upload retryable", plan is RetryPlan.Unavailable)
        val text = reason(plan).lowercase()
        assertTrue("the reason must be about publishing: $text", text.contains("publish"))
    }

    @Test
    fun succeededJobIsNotOfferedAgain() {
        val succeeded = job(
            id = "job-1",
            kind = JobKinds.MEDIA_PROBE,
            status = JobStatus.SUCCEEDED,
            input = jsonObject("""{"assetId":"asset-1"}"""),
        )

        val text = reason(retryPlan(succeeded)).lowercase()
        assertTrue("the reason must say the work is done: $text", text.contains("finished successfully"))
    }

    @Test
    fun unfinishedJobIsNotOfferedAgain() {
        listOf(JobStatus.QUEUED, JobStatus.RUNNING).forEach { status ->
            val running = job(
                id = "job-1",
                kind = JobKinds.MEDIA_RENDER,
                status = status,
                input = jsonObject("""{"assetId":"asset-1","platform":"youtube"}"""),
            )

            val text = reason(retryPlan(running)).lowercase()
            assertTrue("the reason for $status must say it has not finished: $text", text.contains("not finished"))
        }
    }

    @Test
    fun failedJobWhoseErrorIsNotRetryableIsNotOfferedAgain() {
        val plan = retryPlan(
            failed(
                JobKinds.MEDIA_PROBE,
                input = jsonObject("""{"assetId":"asset-1"}"""),
                retryable = false,
            ),
        )

        val text = reason(plan).lowercase()
        assertTrue("the reason must explain the failure would repeat: $text", text.contains("fail the same way again"))
    }

    @Test
    fun failedProbeIsRebuiltFromTheStoredAssetId() {
        val plan = retryPlan(failed(JobKinds.MEDIA_PROBE, jsonObject("""{"assetId":"asset-1"}""")))

        assertEquals(
            RetryPlan.Available(
                request = RetryRequest.Probe("asset-1"),
                createsAsset = false,
                writesToProject = false,
            ),
            plan,
        )
    }

    @Test
    fun failedProbeWithoutAnAssetIdIsUnavailable() {
        val plan = retryPlan(failed(JobKinds.MEDIA_PROBE, jsonObject("""{"assetId":null}""")))

        val text = reason(plan).lowercase()
        assertTrue("the reason must say the stored request is incomplete: $text", text.contains("incomplete"))
    }

    @Test
    fun failedRenderRebuildsThePlanBodyWithObjectsAndNumbers() {
        val plan = retryPlan(
            failed(
                JobKinds.MEDIA_RENDER,
                jsonObject(
                    """{"assetId":"asset-1","platform":"youtube","frame":"landscape","fit":"cover",""" +
                        """"clip":{"start":1.5,"duration":2.5},"posterAt":3.5}""",
                ),
            ),
        )

        val retry = available(plan)
        assertTrue("a render stores a new asset", retry.createsAsset)
        assertEquals(false, retry.writesToProject)
        val request = retry.request as? RetryRequest.Render
            ?: throw AssertionError("Expected a render request, got ${retry.request}")
        assertEquals(
            PlanRequest(
                assetId = "asset-1",
                platform = "youtube",
                frame = "landscape",
                fit = "cover",
                clip = ClipRange(start = 1.5, duration = 2.5),
                posterAt = 3.5,
            ),
            request.body,
        )

        val encoded = OpdJson.parseToJsonElement(
            OpdJson.encodeToString(PlanRequest.serializer(), request.body),
        ).jsonObject
        val clip = encoded["clip"] as? JsonObject
            ?: throw AssertionError("clip must be an object, was ${encoded["clip"]}")
        val start = clip["start"] as JsonPrimitive
        val duration = clip["duration"] as JsonPrimitive
        assertFalse("clip.start must be a number, not a string", start.isString)
        assertFalse("clip.duration must be a number, not a string", duration.isString)
        assertEquals(1.5, start.double, 0.0)
        assertEquals(2.5, duration.double, 0.0)
        val posterAt = encoded["posterAt"] as JsonPrimitive
        assertFalse("posterAt must be a number, not a string", posterAt.isString)
        assertEquals(3.5, posterAt.double, 0.0)
    }

    @Test
    fun failedMetadataRebuildsTheWholeRequest() {
        val chapters = jsonObject("""{"title":"Intro","at":0.0}""")
        val plan = retryPlan(
            failed(
                JobKinds.MEDIA_METADATA,
                jsonObject(
                    """{"assetId":"asset-1","platform":"youtube","title":"Launch",""" +
                        """"description":"The launch cut","tags":["one","two"],""" +
                        """"chapters":[{"title":"Intro","at":0.0}],"generatedAssetIds":["gen-1","gen-2"]}""",
                ),
            ),
        )

        val retry = available(plan)
        assertTrue(retry.createsAsset)
        val request = retry.request as? RetryRequest.Metadata
            ?: throw AssertionError("Expected a metadata request, got ${retry.request}")
        assertEquals(
            MetadataRequest(
                assetId = "asset-1",
                platform = "youtube",
                title = "Launch",
                description = "The launch cut",
                tags = listOf("one", "two"),
                chapters = listOf(chapters),
                generatedAssetIds = listOf("gen-1", "gen-2"),
            ),
            request.body,
        )
    }

    @Test
    fun failedMetadataWithoutATitleIsUnavailable() {
        val plan = retryPlan(
            failed(
                JobKinds.MEDIA_METADATA,
                jsonObject("""{"assetId":"asset-1","platform":"youtube","description":"No title"}"""),
            ),
        )

        val text = reason(plan).lowercase()
        assertTrue("the reason must say the stored request is incomplete: $text", text.contains("incomplete"))
    }

    @Test
    fun cancelledPushIsRebuiltForTheProject() {
        val plan = retryPlan(
            job(
                id = "job-1",
                kind = JobKinds.OD_PUSH,
                status = JobStatus.CANCELED,
                input = jsonObject("""{"projectId":"proj-1","assetId":"asset-1","name":"Hero image"}"""),
            ),
        )

        assertEquals(
            RetryPlan.Available(
                request = RetryRequest.DesignPush(projectId = "proj-1", assetId = "asset-1", name = "Hero image"),
                createsAsset = false,
                writesToProject = true,
            ),
            plan,
        )
    }

    @Test
    fun cancelledExportIsRebuiltWithItsFormat() {
        val plan = retryPlan(
            job(
                id = "job-1",
                kind = JobKinds.OD_EXPORT,
                status = JobStatus.CANCELED,
                input = jsonObject("""{"projectId":"proj-1","format":"mp4"}"""),
            ),
        )

        assertEquals(
            RetryPlan.Available(
                request = RetryRequest.DesignExport(projectId = "proj-1", format = "mp4"),
                createsAsset = true,
                writesToProject = false,
            ),
            plan,
        )
    }

    @Test
    fun unknownKindIsNotOfferedAgain() {
        val plan = retryPlan(
            failed("future.generation", jsonObject("""{"assetId":"asset-1"}""")),
        )

        val text = reason(plan).lowercase()
        assertTrue("the reason must say the app cannot tell what would repeat: $text", text.contains("not sent again"))
        assertTrue(text.contains("cannot tell"))
    }

    @Test
    fun cancelExplanationDoesNotClaimTheProviderWasCancelled() {
        val withProviderTask = job(
            id = "job-1",
            kind = JobKinds.MEDIA_RENDER,
            status = JobStatus.RUNNING,
            providerTaskId = "task-9",
        )
        val paidWithoutTask = job(
            id = "job-2",
            kind = JobKinds.AMR_VIDEO,
            status = JobStatus.RUNNING,
        )

        listOf(withProviderTask, paidWithoutTask).forEach { running ->
            val text = cancelExplanation(running)
            assertTrue("the explanation must say the provider task is not cancelled: $text", text.contains("not cancelled"))
            assertFalse("the explanation must not claim the provider was cancelled: $text", text.contains("provider task is cancelled"))
        }
    }

    @Test
    fun resultLinksUseNamesAndFallBackToTheirPosition() {
        assertEquals("sunset.png", resultAssetLabel("sunset.png", 0))
        assertEquals("Open asset 1", resultAssetLabel(null, 0))
        assertEquals("Open asset 2", resultAssetLabel("", 1))
        assertEquals("Open asset 3", resultAssetLabel("   ", 2))
    }
}
