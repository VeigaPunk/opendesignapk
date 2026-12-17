package com.opdapk.feature.design

import com.opdapk.core.model.parseObject
import com.opdapk.core.network.GatewayException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Pure logic of the automations hub and design-system import dialog. */
class AutomationsTest {

    // --- Routine schedules ------------------------------------------------------------------------

    @Test
    fun scheduleTextNamesTheCadenceAndZone() {
        assertEquals("Hourly at :05", formatRoutineSchedule(RoutineSchedule.Hourly(5)))
        assertEquals("Hourly at :00", formatRoutineSchedule(RoutineSchedule.Hourly(0)))
        assertEquals(
            "Daily at 09:30 Europe/London",
            formatRoutineSchedule(RoutineSchedule.Daily("09:30", "Europe/London")),
        )
        assertEquals(
            "Weekdays at 08:00 UTC",
            formatRoutineSchedule(RoutineSchedule.Weekdays("08:00", "UTC")),
        )
        assertEquals(
            "Weekly Monday at 18:45 America/New_York",
            formatRoutineSchedule(RoutineSchedule.Weekly("18:45", "America/New_York", 1)),
        )
        assertEquals(
            "Weekly Sunday at 07:00 Asia/Tokyo",
            formatRoutineSchedule(RoutineSchedule.Weekly("07:00", "Asia/Tokyo", 0)),
        )
        assertEquals(
            "Weekly Saturday at 23:59 UTC",
            formatRoutineSchedule(RoutineSchedule.Weekly("23:59", "UTC", 6)),
        )
        assertEquals("Schedule unavailable", formatRoutineSchedule(RoutineSchedule.Unknown))
    }

    @Test
    fun weekdayNamesMatchTheZeroToSixContract() {
        assertEquals(
            listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"),
            (0..6).map(::weekdayName),
        )
        assertEquals("Day 7", weekdayName(7))
    }

    @Test
    fun routineParsingReadsNestedScheduleTargetAndLastRun() {
        val raw = parseObject(
            """
            {
              "id": "r1",
              "name": "Morning brief",
              "prompt": "Summarize the project",
              "schedule": {"kind": "weekly", "time": "08:15", "timezone": "Europe/Paris", "weekday": 3},
              "target": {"mode": "reuse", "projectId": "p1"},
              "enabled": false,
              "nextRunAt": 1700000000000,
              "lastRun": {
                "runId": "run1",
                "status": "failed",
                "trigger": "scheduled",
                "startedAt": 1699990000000,
                "error": "agent failed",
                "errorCode": "agent_error",
                "projectId": "p1",
                "agentRunId": "a1"
              },
              "createdAt": 1699000000000,
              "updatedAt": 1699100000000
            }
            """.trimIndent(),
        )
        val routine = parseRoutine(raw)
        assertEquals("r1", routine.id)
        assertEquals("Morning brief", routine.name)
        assertEquals("Summarize the project", routine.prompt)
        assertEquals(RoutineSchedule.Weekly("08:15", "Europe/Paris", 3), routine.schedule)
        assertEquals(RoutineTarget("reuse", "p1"), routine.target)
        assertFalse(routine.enabled)
        assertEquals(1700000000000L, routine.nextRunAt)
        val lastRun = routine.lastRun
        assertEquals("run1", lastRun?.id)
        assertEquals("failed", lastRun?.status)
        assertEquals("scheduled", lastRun?.trigger)
        assertEquals(1699990000000L, lastRun?.startedAt)
        assertEquals("agent failed", lastRun?.error)
        assertEquals("p1", lastRun?.projectId)
        assertEquals("a1", lastRun?.agentRunId)
        assertEquals(1699000000000L, routine.createdAt)
    }

    @Test
    fun routineListAndDetailParsingHandleTheEnvelopeAndMissingFields() {
        val list = parseRoutinesResponse(
            parseObject(
                """
                {"routines":[
                  {"id":"r1","name":"Daily","prompt":"p","schedule":{"kind":"daily","time":"09:00","timezone":"UTC"},"target":{"mode":"create_each_run"},"enabled":true,"nextRunAt":null,"lastRun":null},
                  {"id":"r2","name":"Hourly","prompt":"p","schedule":{"kind":"hourly","minute":7},"target":{"mode":"create_each_run"},"enabled":true}
                ]}
                """.trimIndent(),
            ),
        )
        assertEquals(listOf("r1", "r2"), list.map { it.id })
        assertEquals(RoutineSchedule.Daily("09:00", "UTC"), list[0].schedule)
        assertEquals(RoutineSchedule.Hourly(7), list[1].schedule)
        assertNull(list[0].lastRun)

        val detail = parseRoutineResponse(
            parseObject(
                """{"routine":{"id":"r1","name":"Daily","prompt":"p","schedule":{"kind":"hourly","minute":0},"target":{"mode":"create_each_run"},"enabled":true}}""",
            ),
        )
        assertEquals("r1", detail?.id)
        assertNull(parseRoutineResponse(parseObject("{}")))
        assertNull(parseRoutineResponse(JsonNull))
        assertTrue(parseRoutinesResponse(JsonNull).isEmpty())
        assertEquals(RoutineSchedule.Unknown, parseRoutine(parseObject("{}")).schedule)
    }

    @Test
    fun routineRunsParsingReadsEveryRunAndHandlesEmptyBodies() {
        val runs = parseRoutineRuns(
            parseObject(
                """
                {"runs":[
                  {"id":"run2","routineId":"r1","trigger":"manual","status":"succeeded","projectId":"p2","conversationId":"c2","agentRunId":"a2","startedAt":1700000000000,"completedAt":1700000005000,"summary":"All good","error":null,"errorCode":null},
                  {"id":"run1","routineId":"r1","trigger":"scheduled","status":"failed","projectId":"p1","conversationId":"c1","agentRunId":"a1","startedAt":1699000000000,"error":"boom","errorCode":"E1"}
                ]}
                """.trimIndent(),
            ),
        )
        assertEquals(2, runs.size)
        assertEquals("run2", runs[0].id)
        assertEquals("manual", runs[0].trigger)
        assertEquals("succeeded", runs[0].status)
        assertEquals("All good", runs[0].summary)
        assertEquals(1700000005000L, runs[0].completedAt)
        assertEquals("a2", runs[0].agentRunId)
        assertEquals("boom", runs[1].error)
        assertEquals("E1", runs[1].errorCode)
        assertNull(runs[1].completedAt)

        assertTrue(parseRoutineRuns(JsonNull).isEmpty())
        assertTrue(parseRoutineRuns(parseObject("""{"runs":[]}""")).isEmpty())
        assertTrue(parseRoutineRuns(null).isEmpty())
    }

    @Test
    fun targetLastRunAndNextRunFormattingIsReadable() {
        assertEquals("New project each run", formatRoutineTarget(RoutineTarget("create_each_run")))
        assertEquals("Reuse project p1", formatRoutineTarget(RoutineTarget("reuse", "p1")))
        assertEquals("Reuse a project", formatRoutineTarget(RoutineTarget("reuse", null)))
        assertEquals("Never run", formatRoutineLastRun(null))

        val run = RoutineRun(
            id = "run1",
            status = "failed",
            startedAt = 1234L,
            error = "No agent",
        )
        val time: (Long?) -> String? = { millis -> millis?.let { "T$it" } }
        assertEquals("failed · T1234 · No agent", formatRoutineLastRun(run, time))
        assertEquals(
            "failed · E_CODE",
            formatRoutineLastRun(run.copy(error = null, errorCode = "E_CODE"), { null }),
        )
        assertEquals("Not scheduled", formatRoutineNextRun(null, time))
        assertEquals("T99", formatRoutineNextRun(99L, time))
    }

    @Test
    fun routineFormValidationCoversEveryScheduleKind() {
        val base = RoutineForm(name = "Brief", prompt = "Do it", timezone = "UTC")
        assertNull(validateRoutineForm(base))
        assertNull(validateRoutineForm(base.copy(kind = RoutineScheduleKind.Hourly, minute = "59")))
        assertNull(validateRoutineForm(base.copy(kind = RoutineScheduleKind.Hourly, minute = "0")))
        assertNull(
            validateRoutineForm(
                base.copy(kind = RoutineScheduleKind.Weekly, time = "23:59", weekday = 6),
            ),
        )

        assertTrue(validateRoutineForm(base.copy(name = "  ")).orEmpty().contains("name"))
        assertTrue(validateRoutineForm(base.copy(prompt = " ")).orEmpty().contains("prompt"))
        assertTrue(
            validateRoutineForm(base.copy(kind = RoutineScheduleKind.Hourly, minute = "60"))
                .orEmpty().contains("minute"),
        )
        assertTrue(
            validateRoutineForm(base.copy(kind = RoutineScheduleKind.Hourly, minute = "-1"))
                .orEmpty().contains("minute"),
        )
        assertTrue(
            validateRoutineForm(base.copy(kind = RoutineScheduleKind.Hourly, minute = "abc"))
                .orEmpty().contains("minute"),
        )
        assertTrue(
            validateRoutineForm(base.copy(kind = RoutineScheduleKind.Weekly, weekday = 7))
                .orEmpty().contains("weekday"),
        )
        assertTrue(validateRoutineForm(base.copy(time = "25:00")).orEmpty().contains("time"))
        assertTrue(validateRoutineForm(base.copy(time = "9:00")).orEmpty().contains("time"))
        assertTrue(validateRoutineForm(base.copy(time = "09:60")).orEmpty().contains("time"))
        assertTrue(validateRoutineForm(base.copy(timezone = " ")).orEmpty().contains("time zone"))
        assertTrue(validateRoutineForm(base.copy(timezone = "Not/A_Zone")).orEmpty().contains("time zone"))
        assertNull(validateRoutineForm(base.copy(timezone = "America/New_York")))
    }

    @Test
    fun routineCreateBodyBuildsTheContractForEachScheduleKind() {
        val daily = buildRoutineCreateBody(
            RoutineForm(
                name = " Brief ",
                prompt = " Do it ",
                kind = RoutineScheduleKind.Daily,
                time = "09:00",
                timezone = "UTC",
            ),
        )
        assertEquals(
            parseObject(
                """
                {
                  "name":"Brief",
                  "prompt":"Do it",
                  "schedule":{"kind":"daily","time":"09:00","timezone":"UTC"},
                  "target":{"mode":"create_each_run"},
                  "enabled":true
                }
                """.trimIndent(),
            ),
            daily,
        )

        val hourly = buildRoutineCreateBody(
            RoutineForm(name = "Hourly", prompt = "P", kind = RoutineScheduleKind.Hourly, minute = "7"),
        )
        assertEquals(
            parseObject("""{"kind":"hourly","minute":7}"""),
            hourly["schedule"],
        )
        assertEquals(parseObject("""{"mode":"create_each_run"}"""), hourly["target"])
        assertEquals(JsonPrimitive(true), hourly["enabled"])

        val weekly = buildRoutineCreateBody(
            RoutineForm(
                name = "Weekly",
                prompt = "P",
                kind = RoutineScheduleKind.Weekly,
                time = "18:30",
                timezone = "Europe/London",
                weekday = 2,
            ),
        )
        assertEquals(
            parseObject(
                """{"kind":"weekly","time":"18:30","timezone":"Europe/London","weekday":2}""",
            ),
            weekly["schedule"],
        )

        val weekdays = buildRoutineCreateBody(
            RoutineForm(
                name = "Weekdays",
                prompt = "P",
                kind = RoutineScheduleKind.Weekdays,
                time = "08:00",
                timezone = "Asia/Tokyo",
            ),
        )
        assertEquals(
            parseObject("""{"kind":"weekdays","time":"08:00","timezone":"Asia/Tokyo"}"""),
            weekdays["schedule"],
        )
    }

    @Test
    fun routineEnabledPatchCarriesOnlyTheBooleanFlag() {
        assertEquals(parseObject("""{"enabled":false}"""), buildRoutineEnabledPatch(false))
        assertEquals(parseObject("""{"enabled":true}"""), buildRoutineEnabledPatch(true))
    }

    // --- Automation templates and proposals -------------------------------------------------------

    @Test
    fun automationTemplatesParsingAndFilteringReadEveryField() {
        val templates = parseAutomationTemplates(
            parseObject(
                """
                {"templates":[{
                  "id":"extract-design-system",
                  "title":"Extract design system",
                  "description":"Draft a DESIGN.md",
                  "purpose":"Evolve the design system",
                  "triggerKinds":["manual","connector"],
                  "sourceKinds":["url","repo"],
                  "stages":[
                    {"id":"ingest","kind":"ingest","title":"Capture","description":"Read the source"},
                    {"id":"propose","kind":"propose","title":"Propose"}
                  ],
                  "outputSinks":["design-system"],
                  "reviewPolicy":"always",
                  "tokenCompression":"balanced",
                  "tags":["memory"]
                }]}
                """.trimIndent(),
            ),
        )
        assertEquals(1, templates.size)
        val template = templates[0]
        assertEquals("extract-design-system", template.id)
        assertEquals("Extract design system", template.title)
        assertEquals("Evolve the design system", template.purpose)
        assertEquals(listOf("manual", "connector"), template.triggerKinds)
        assertEquals(listOf("url", "repo"), template.sourceKinds)
        assertEquals(2, template.stages.size)
        assertEquals("Read the source", template.stages[0].description)
        assertNull(template.stages[1].description)
        assertEquals("always", template.reviewPolicy)
        assertEquals("balanced", template.tokenCompression)
        assertEquals(listOf("memory"), template.tags)
        assertEquals(listOf(template), filterAutomationTemplates(templates, "design-system"))
        assertEquals(listOf(template), filterAutomationTemplates(templates, "CONNECTOR"))
        assertTrue(filterAutomationTemplates(templates, "nothing").isEmpty())
        assertTrue(parseAutomationTemplates(JsonNull).isEmpty())
        assertTrue(parseAutomationTemplates(parseObject("""{"templates":[]}""")).isEmpty())
    }

    @Test
    fun automationTemplateDetailParsesTheEnvelopeAndDirectObject() {
        val detail = parseAutomationTemplateResponse(
            parseObject(
                """
                {"template":{
                  "id":"extract-design-system",
                  "title":"Extract design system",
                  "description":"Draft a DESIGN.md",
                  "purpose":"Evolve the design system",
                  "triggerKinds":["manual"],
                  "sourceKinds":["url"],
                  "stages":[{"id":"ingest","kind":"ingest","title":"Capture source"}],
                  "outputSinks":["design-system"],
                  "reviewPolicy":"always",
                  "tokenCompression":"balanced",
                  "tags":["memory"]
                }}
                """.trimIndent(),
            ),
        )
        assertNotNull(detail)
        assertEquals("extract-design-system", detail!!.id)
        assertEquals("Evolve the design system", detail.purpose)
        assertEquals("Capture source", detail.stages.single().title)
        assertEquals(listOf("design-system"), detail.outputSinks)
        assertEquals(listOf("memory"), detail.tags)

        val direct = parseAutomationTemplateResponse(
            parseObject("""{"id":"t2","title":"Direct"}"""),
        )
        assertEquals("t2", direct?.id)
        assertNull(parseAutomationTemplateResponse(parseObject("{}")))
        assertNull(parseAutomationTemplateResponse(parseObject("""{"template":{"title":"No id"}}""")))
        assertNull(parseAutomationTemplateResponse(JsonNull))
    }

    @Test
    fun proposalsParsingReadsPatchStatusAndIsoTimestamps() {
        val proposals = parseAutomationProposals(
            parseObject(
                """
                {"proposals":[{
                  "id":"proposal-1",
                  "title":"Update tokens",
                  "summary":"Adds spacing tokens",
                  "targetKind":"design-system",
                  "action":"update",
                  "status":"pending-review",
                  "reviewPolicy":"always",
                  "createdAt":"2026-12-15T08:00:00.000Z",
                  "updatedAt":"2026-12-16T10:00:00.000Z",
                  "sourcePacketIds":["packet-1"],
                  "targetRef":"design-systems/agentic/DESIGN.md",
                  "patch":{
                    "format":"markdown",
                    "before":"# Old",
                    "after":"# New",
                    "diffSummary":"+1 token"
                  },
                  "confidence":0.8
                }]}
                """.trimIndent(),
            ),
        )
        assertEquals(1, proposals.size)
        val proposal = proposals[0]
        assertEquals("proposal-1", proposal.id)
        assertEquals("Update tokens", proposal.title)
        assertEquals("Adds spacing tokens", proposal.summary)
        assertEquals("design-system", proposal.targetKind)
        assertEquals("update", proposal.action)
        assertEquals("pending-review", proposal.status)
        assertTrue(proposal.isPending)
        assertEquals("always", proposal.reviewPolicy)
        assertEquals(Instant.parse("2026-12-15T08:00:00.000Z").toEpochMilli(), proposal.createdAt)
        assertEquals(Instant.parse("2026-12-16T10:00:00.000Z").toEpochMilli(), proposal.updatedAt)
        assertEquals("2026-12-16T10:00:00.000Z", proposal.updatedAtRaw)
        assertEquals(listOf("packet-1"), proposal.sourcePacketIds)
        assertEquals("design-systems/agentic/DESIGN.md", proposal.targetRef)
        assertEquals("markdown", proposal.patch.format)
        assertEquals("# Old", proposal.patch.before)
        assertEquals("# New", proposal.patch.after)
        assertEquals("+1 token", proposal.patch.diffSummary)
        assertEquals(0.8, proposal.confidence!!, 0.0001)

        assertEquals(
            "16 Dec",
            formatProposalTimestamp(
                Instant.parse("2026-12-16T10:00:00.000Z").toEpochMilli(),
                proposal.updatedAtRaw,
            ) { "16 Dec" },
        )
        assertEquals(
            "2026-12-16T10:00:00.000Z",
            formatProposalTimestamp(null, "2026-12-16T10:00:00.000Z") { null },
        )
        assertNull(formatProposalTimestamp(null, null) { null })
    }

    @Test
    fun proposalDetailAndActionBodiesMatchTheContract() {
        val detail = parseProposalResponse(
            parseObject(
                """{"proposal":{"id":"p1","title":"T","summary":"S","targetKind":"skill","action":"create","status":"draft","patch":{"format":"markdown","after":"# Skill"}}}""",
            ),
        )
        assertEquals("p1", detail?.id)
        assertEquals("# Skill", detail?.patch?.after)
        assertTrue(detail?.isPending == true)
        assertFalse(parseProposal(parseObject("""{"status":"applied"}""")).isPending)
        assertNull(parseProposalResponse(parseObject("{}")))

        assertEquals(parseObject("{}"), buildProposalApplyBody())
        assertEquals(parseObject("{}"), buildProposalRejectBody("   "))
        assertEquals(parseObject("""{"reason":"not useful"}"""), buildProposalRejectBody(" not useful "))
    }

    // --- Design-system import ---------------------------------------------------------------------

    @Test
    fun designSystemImportFormValidatesEachSource() {
        assertNull(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = "https://github.com/owner/repo",
                ),
            ),
        )
        assertNull(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = " https://github.com/owner/repo.git/ ",
                ),
            ),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(source = DesignSystemImportSource.GitHub, url = ""),
            ).orEmpty().contains("GitHub"),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = "https://gitlab.com/owner/repo",
                ),
            ).orEmpty().contains("GitHub"),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = "https://github.com/owner",
                ),
            ).orEmpty().contains("GitHub"),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = "http://github.com/owner/repo",
                ),
            ).orEmpty().contains("GitHub"),
        )

        assertNull(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.Shadcn,
                    reference = "owner/repo/item",
                ),
            ),
        )
        assertNull(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.Shadcn,
                    reference = "https://ui.shadcn.com/r/styles/default/button.json",
                ),
            ),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(source = DesignSystemImportSource.Shadcn, reference = ""),
            ).orEmpty().contains("shadcn"),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.Shadcn,
                    reference = "owner/repo",
                ),
            ).orEmpty().contains("shadcn"),
        )

        assertNull(
            validateDesignSystemImportForm(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.Local,
                    baseDir = "/srv/design-system",
                ),
            ),
        )
        assertTrue(
            validateDesignSystemImportForm(
                DesignSystemImportForm(source = DesignSystemImportSource.Local, baseDir = ""),
            ).orEmpty().contains("absolute"),
        )
        listOf("relative/dir", "//server/share", "/srv\\dir", "C:\\designs").forEach { path ->
            val error = validateDesignSystemImportForm(
                DesignSystemImportForm(source = DesignSystemImportSource.Local, baseDir = path),
            )
            assertTrue("$path should be refused", error.orEmpty().contains("absolute"))
        }
    }

    @Test
    fun designSystemImportBodyCarriesOnlyTheFieldsForTheChosenSource() {
        assertEquals(
            parseObject("""{"source":"github","url":"https://github.com/owner/repo","branch":"main","name":"Repo"}"""),
            buildDesignSystemImportBody(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = " https://github.com/owner/repo ",
                    branch = " main ",
                    name = " Repo ",
                ),
            ),
        )
        assertEquals(
            parseObject("""{"source":"github","url":"https://github.com/owner/repo"}"""),
            buildDesignSystemImportBody(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.GitHub,
                    url = "https://github.com/owner/repo",
                    branch = "  ",
                    name = " ",
                    reference = "ignored",
                    baseDir = "/ignored",
                ),
            ),
        )
        assertEquals(
            parseObject("""{"source":"shadcn","reference":"owner/repo/item","name":"Item"}"""),
            buildDesignSystemImportBody(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.Shadcn,
                    reference = "owner/repo/item",
                    name = "Item",
                    url = "ignored",
                    baseDir = "/ignored",
                ),
            ),
        )
        assertEquals(
            parseObject("""{"source":"local","baseDir":"/srv/design-system"}"""),
            buildDesignSystemImportBody(
                DesignSystemImportForm(
                    source = DesignSystemImportSource.Local,
                    baseDir = " /srv/design-system ",
                    url = "ignored",
                    reference = "ignored",
                ),
            ),
        )
    }

    @Test
    fun designSystemImportErrorsBecomeActionableSentences() {
        assertEquals(
            "That folder was not found on the computer running the design service. Check the path and try again.",
            designSystemImportError(
                GatewayException(
                    code = "upstream_error",
                    message = "local project path was not found",
                    httpStatus = 400,
                ),
            ),
        )
        assertEquals(
            "That path is not absolute. Start it at the computer's disk root, for example /srv/system.",
            designSystemImportError(
                GatewayException(
                    code = "invalid_request",
                    message = "local project path must be absolute",
                    httpStatus = 400,
                ),
            ),
        )
        assertEquals(
            "That path is not a folder. Choose a folder on the computer running the design service.",
            designSystemImportError(
                GatewayException(
                    code = "upstream_error",
                    message = "local project path must be a directory",
                    httpStatus = 400,
                ),
            ),
        )
        assertEquals(
            "That folder is Open Design's own data folder. Choose a different folder.",
            designSystemImportError(
                GatewayException(
                    code = "upstream_error",
                    message = "cannot import OpenDesign runtime data",
                    httpStatus = 400,
                ),
            ),
        )
        assertEquals(
            "Enter a shadcn registry URL or owner/repo/item.",
            designSystemImportError(
                GatewayException(
                    code = "invalid_request",
                    message = "a shadcn registry reference is required",
                    httpStatus = 400,
                ),
            ),
        )
        assertEquals(
            "Enter a GitHub URL in the form https://github.com/owner/repo.",
            designSystemImportError(
                GatewayException(
                    code = "invalid_request",
                    message = "githubUrl must be a GitHub repository URL",
                    httpStatus = 400,
                ),
            ),
        )
        assertEquals(
            "The daemon refused the import.",
            designSystemImportError(
                GatewayException(
                    code = "upstream_error",
                    message = "The daemon refused the import.",
                    httpStatus = 502,
                ),
            ),
        )
        assertEquals("boom", designSystemImportError(IllegalStateException("boom")))
    }
}
