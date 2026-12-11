import { describe, expect, it } from 'bun:test'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import {
    ATTACHED_JOB_STALE_MS,
    attachedJobPrimaryState,
    isAttachedJobLive,
    isAttachedJobStale,
    type AttachedJobPrimaryState,
} from './sessionJobs'

/**
 * The liveness verdict has two hand-written implementations — this module and
 * Swift `AttachedJob.swift` (iOS `HapiProtocol`) — and until now nothing
 * compared them. `shared/src/sessionJobs.fixtures.json` is the single file both
 * suites read, so a change to one side and not the other turns one of them red
 * instead of letting iOS and the web describe the same row two ways
 * (2026-12-11 audit, B).
 *
 * The Swift half is `ios/Packages/HapiKit/Tests/HapiProtocolTests/
 * SessionJobLivenessFixtureTests.swift`; the runnable-anywhere harness (the
 * repo's `swift test` cannot run — Command Line Tools ships no `Testing`
 * module) is `ios/scripts/session-jobs-fixture.sh`.
 */

type Status = string

interface FixtureJob {
    key: string
    label: string
    status: Status
    heartbeatAt: number
    latestRunningHeartbeatAt?: number
    startedAt: number
    updatedAt: number
}

interface FixtureCase {
    name: string
    description: string
    job: FixtureJob | null
    expected: {
        /** This row's own silence (`isAttachedJobStale`); `null` when there is no row. */
        rowIsStale: boolean | null
        /** The session-busy verdict (`isAttachedJobLive`). */
        isLive: boolean
        /** The word `GET /sessions/:id/jobs` sends (`attachedJobPrimaryState`). */
        primaryState: AttachedJobPrimaryState
    }
}

interface FixtureFile {
    fixtureVersion: number
    description: string
    now: number
    staleAfterMs: number
    cases: FixtureCase[]
}

function loadFixture(): FixtureFile {
    const path = fileURLToPath(new URL('./sessionJobs.fixtures.json', import.meta.url))
    return JSON.parse(readFileSync(path, 'utf8')) as FixtureFile
}

const fixture = loadFixture()

describe('session-job liveness fixture (shared/src/sessionJobs.fixtures.json)', () => {
    it('is the version and window both sides implement', () => {
        expect(fixture.fixtureVersion).toBe(1)
        // The constant is the window; a client that hardcodes its own copy is
        // the bug this file exists to catch.
        expect(fixture.staleAfterMs).toBe(ATTACHED_JOB_STALE_MS)
        expect(fixture.staleAfterMs).toBe(15 * 60 * 1000)
    })

    it('covers the cases that separate the two readings', () => {
        // Named so the file cannot silently lose the boundary cases that made
        // the two implementations disagree in the first place.
        const names = new Set(fixture.cases.map((c) => c.name))
        for (const required of [
            'exactly-fifteen-minutes-is-still-a-report',
            'one-millisecond-past-the-window',
            'fresh-sibling-behind-an-old-primary-row',
            'missing-latest-running-heartbeat-falls-back-to-the-row',
            'missing-latest-running-heartbeat-with-a-stopped-row',
            'completed-with-a-fresh-heartbeat',
            'no-running-row-at-all',
        ]) {
            expect(names.has(required)).toBe(true)
        }
        expect(new Set(fixture.cases.map((c) => c.name)).size).toBe(fixture.cases.length)
        // `null` (no row) is a case of its own: "no heartbeat to age" is not
        // "a heartbeat that is fresh".
        expect(fixture.cases.some((c) => c.job === null)).toBe(true)
    })

    it('agrees with the ported predicate on every case', () => {
        for (const testCase of fixture.cases) {
            const { job, expected, name } = testCase
            expect(isAttachedJobLive(job, fixture.now), `${name}: isAttachedJobLive`).toBe(expected.isLive)
            expect(attachedJobPrimaryState(job, fixture.now), `${name}: attachedJobPrimaryState`)
                .toBe(expected.primaryState)
            if (job === null) {
                expect(expected.rowIsStale, `${name}: no row means no row to age`).toBeNull()
            } else {
                expect(isAttachedJobStale(job, fixture.now), `${name}: isAttachedJobStale`)
                    .toBe(expected.rowIsStale)
            }
        }
    })

    it('never lets the two answers drift apart', () => {
        // A `running` row inside the window is exactly the row the delete route
        // refuses on, so `primaryState === 'live'` and `isLive` must be the same
        // fact. Anything else is two answers to one question.
        for (const testCase of fixture.cases) {
            const state = attachedJobPrimaryState(testCase.job, fixture.now)
            expect(
                state === 'live' ? isAttachedJobLive(testCase.job, fixture.now) : true,
                `${testCase.name}: primaryState claims live but isAttachedJobLive says otherwise`
            ).toBe(true)
            if (testCase.job?.status !== 'running') {
                expect(state, `${testCase.name}: only a running row can be live|stale`).toBe('none')
            }
        }
    })
})
