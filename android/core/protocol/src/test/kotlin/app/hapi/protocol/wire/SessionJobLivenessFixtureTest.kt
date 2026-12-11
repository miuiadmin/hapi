package app.hapi.protocol.wire

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The liveness verdict, against the one file every implementation reads
 * (`shared/src/sessionJobs.fixtures.json`).
 *
 * The window, the `latestRunningHeartbeatAt ?? heartbeatAt` fallback and the
 * strict `>` at exactly fifteen minutes are written three times — TS
 * (`shared/src/sessionJobs.ts`), Swift (`HapiProtocol/Models/AttachedJob.swift`)
 * and this port. The file is what makes those three the same answer: change one
 * side and this goes red, which a comment claiming agreement never did
 * (2026-12-11 audit; TS `sessionJobs.fixtures.test.ts`, Swift
 * `SessionJobLivenessFixtureTests.swift`).
 *
 * It lives beside the owner of the predicate, half a directory up from the
 * `shared/fixtures` tree `hapi.fixtures.dir` points at — the file sits next to
 * the TS module that owns it, not in the generated fixtures tree.
 */
class SessionJobLivenessFixtureTest {
    private val fixture: JsonObject by lazy {
        val fixturesDir = System.getProperty("hapi.fixtures.dir")
            ?: error("hapi.fixtures.dir system property not set (see core/protocol/build.gradle.kts)")
        val file = File(File(fixturesDir).parentFile, "src/sessionJobs.fixtures.json")
        assertTrue(file.isFile, "liveness fixture is missing: $file")
        HapiJson.parseToJsonElement(file.readText()).jsonObject
    }

    @Test
    fun `the fixture is the version this port implements and names the window`() {
        assertEquals(1, fixture.getValue("fixtureVersion").jsonPrimitive.int)
        assertEquals(AttachedJob.STALE_AFTER_MS, fixture.getValue("staleAfterMs").jsonPrimitive.long)
    }

    @Test
    fun `every case runs, and the cases that pin the boundaries are still there`() {
        val names = fixture.getValue("cases").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(names.size, names.toSet().size, "case names must be unique: $names")
        for (required in REQUIRED_CASES) {
            assertTrue(required in names, "the fixture lost the case that pins this: $required (have $names)")
        }
    }

    @Test
    fun `the row verdict, the section verdict and the wire word agree on every case`() {
        val now = fixture.getValue("now").jsonPrimitive.long
        for (case in fixture.getValue("cases").jsonArray.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val expected = case.getValue("expected").jsonObject
            val job = case.getValue("job")
                .takeIf { it !is JsonNull }
                ?.let { HapiJson.decodeFromJsonElement<AttachedJob>(it) }

            assertEquals(
                expected.getValue("isLive").jsonPrimitive.boolean,
                job?.isLiveForSection(now) == true,
                "$name: isLiveForSection disagrees with the fixture",
            )
            assertEquals(
                expected.getValue("primaryState").jsonPrimitive.content,
                attachedJobPrimaryState(job, now),
                "$name: primaryState disagrees with the fixture",
            )

            val rowIsStale = expected.getValue("rowIsStale")
            if (job == null) {
                assertTrue(rowIsStale is JsonNull, "$name: no row, so no age of one")
            } else {
                assertEquals(
                    rowIsStale.jsonPrimitive.boolean,
                    job.isStale(now),
                    "$name: isStale (the row's own silence) disagrees with the fixture",
                )
            }
        }
    }

    @Test
    fun `a verdict is not a recomputation of the row's own heartbeat`() {
        val now = fixture.getValue("now").jsonPrimitive.long
        val freshSibling = fixture.getValue("cases").jsonArray
            .map { it.jsonObject }
            .first { it.getValue("name").jsonPrimitive.content == "fresh-sibling-behind-an-old-primary-row" }
        val job = assertNotNull(
            HapiJson.decodeFromJsonElement<AttachedJob>(freshSibling.getValue("job")),
        )
        // The projection says the section is busy while this row reads as silent: the two
        // questions stay separate, and the section one is the delete's.
        assertTrue(job.isStale(now), "the projection row's own heartbeat is old")
        assertTrue(job.isLiveForSection(now), "a sibling is still reporting, so the session is busy")
    }

    private companion object {
        /** The cases whose whole point is a boundary or a fallback — losing one must be loud. */
        val REQUIRED_CASES = listOf(
            "running-with-a-fresh-heartbeat",
            "exactly-fifteen-minutes-is-still-a-report",
            "one-millisecond-past-the-window",
            "fresh-sibling-behind-an-old-primary-row",
            "missing-latest-running-heartbeat-falls-back-to-the-row",
            "no-running-row-at-all",
        )
    }
}
