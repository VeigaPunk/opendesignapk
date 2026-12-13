package com.opdapk.shell

import com.opdapk.core.model.Job
import com.opdapk.core.model.JobStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityRowsTest {
    private fun job(id: String, status: JobStatus, created: String?) =
        Job(id = id, kind = "media.probe", status = status, createdAt = created)

    @Test
    fun activeJobsComeBeforeFinishedOnes() {
        val running = job("run", JobStatus.RUNNING, "2026-12-13T03:00:00Z")
        val done = job("done", JobStatus.SUCCEEDED, "2026-12-13T04:00:00Z")
        assertEquals(listOf("run", "done"), activityRows(listOf(done, running)).map { it.id })
    }

    @Test
    fun newestFirstInsideAGroup() {
        val older = job("older", JobStatus.SUCCEEDED, "2026-12-13T01:00:00Z")
        val newer = job("newer", JobStatus.SUCCEEDED, "2026-12-13T02:00:00Z")
        assertEquals(listOf("newer", "older"), activityRows(listOf(older, newer)).map { it.id })
    }

    @Test
    fun insertingALiveJobOnlyAddsARowAtTheHead() {
        val completed = job("completed", JobStatus.SUCCEEDED, "2026-12-13T01:00:00Z")
        val running = job("running", JobStatus.RUNNING, "2026-12-13T02:00:00Z")
        val before = activityRows(listOf(completed, running))
        val inserted = job("inserted", JobStatus.RUNNING, "2026-12-13T03:00:00Z")
        val after = activityRows(before + inserted)
        assertEquals("inserted", after.first().id)
        assertEquals(before.map { it.id }, after.drop(1).map { it.id })
    }

    @Test
    fun theSheetStopsAtItsLimit() {
        val jobs = (1..30).map { index ->
            job("job-$index", JobStatus.SUCCEEDED, "2026-12-13T00:00:%02dZ".format(index))
        }
        assertEquals(ACTIVITY_LIMIT, activityRows(jobs).size)
        assertEquals("job-30", activityRows(jobs).first().id)
    }

    @Test
    fun aJobWithoutATimestampSortsAfterTheTimedOnes() {
        val timed = job("timed", JobStatus.SUCCEEDED, "2026-12-13T01:00:00Z")
        val anon = job("anon", JobStatus.SUCCEEDED, null)
        assertEquals(listOf("timed", "anon"), activityRows(listOf(anon, timed)).map { it.id })
    }
}
