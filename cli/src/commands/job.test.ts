import { describe, expect, it, vi } from 'vitest'
import { formatCliJobLine, formatJobLine, jobCommand, jobListNowMs, parseJobArgs } from '@/commands/job'
import {
    SessionJobError,
    SESSION_JOB_GATE,
    exitCodeForSessionJobError,
    resolveSessionByPrefix,
    resolveSessionIdForJobCli
} from '@/modules/sessionJob/sessionJob'

describe('hapi job --help', () => {
    it('states when a job may be attached', async () => {
        const log = vi.spyOn(console, 'log').mockImplementation(() => {})
        try {
            await jobCommand.run({ args: ['job', '--help'], subcommand: 'job', commandArgs: ['--help'] })
            const help = log.mock.calls.flat().join(' ').replace(/\s+/g, ' ')
            expect(help).toContain(SESSION_JOB_GATE)
        } finally {
            log.mockRestore()
        }
    })

    it('documents the live-meter refusal, --force, and every exit code it can return', async () => {
        const log = vi.spyOn(console, 'log').mockImplementation(() => {})
        try {
            await jobCommand.run({ args: ['job', '--help'], subcommand: 'job', commandArgs: ['--help'] })
            const help = log.mock.calls.flat().join(' ').replace(/\s+/g, ' ')
            // Exit 7 is new: a live meter is a refusal, not a run mismatch — and the only way
            // past it is the explicit --force, which the usage line must show too.
            expect(help).toContain('attached_job_live')
            expect(help).toContain('job clear <session> <job-key> [--expected-run-id UUID] [--force]')
            // The guard is not only about erasing: a status write over a live meter is
            // refused too, and the help has to say so where an operator looks for --force.
            expect(help).toContain('hapi job update <session> <job-key>')
            expect(help).toContain('[--force]')
            expect(help).toContain('confirm=live')
            for (const code of ['2 bad arguments', '3 auth', '4 no such job', '5 ambiguous', '6 run_mismatch']) {
                expect(help).toContain(code)
            }
        } finally {
            log.mockRestore()
        }
    })
})

describe('parseJobArgs', () => {
    it('parses set with long flags', () => {
        const parsed = parseJobArgs([
            'set',
            'abcd1234',
            'beets',
            '--label',
            'beets import',
            '--progress=fraction',
            '--remaining',
            '12',
            '--total',
            '100',
            '--unit=tracks'
        ])
        expect(parsed.action).toBe('set')
        expect(parsed.sessionIdPrefix).toBe('abcd1234')
        expect(parsed.jobKey).toBe('beets')
        expect(parsed.label).toBe('beets import')
        expect(parsed.progress).toBe('fraction')
        expect(parsed.remaining).toBe(12)
        expect(parsed.total).toBe(100)
        expect(parsed.unit).toBe('tracks')
    })

    it('parses run with command after --', () => {
        const parsed = parseJobArgs([
            'run',
            'sid',
            'drain',
            '--label=rsync',
            '--progress=unknown',
            '--heartbeat-sec=60',
            '--',
            'bash',
            '-c',
            'echo hi'
        ])
        expect(parsed.action).toBe('run')
        expect(parsed.label).toBe('rsync')
        expect(parsed.progress).toBe('unknown')
        expect(parsed.heartbeatSec).toBe(60)
        expect(parsed.command).toEqual(['bash', '-c', 'echo hi'])
    })

    it('parses wake-on-terminal flags', () => {
        const parsed = parseJobArgs([
            'run',
            'sid',
            'drain',
            '--label=rsync',
            '--progress=unknown',
            '--wake-on-terminal',
            '--wake-prompt=Next chunk',
            '--',
            'true'
        ])
        expect(parsed.wakeOnTerminal).toBe(true)
        expect(parsed.wakePrompt).toBe('Next chunk')
        expect(parsed.command).toEqual(['true'])
    })

    it('requires --progress on run/set and stamps until mode', () => {
        expect(() => parseJobArgs([
            'run',
            'sid',
            'drain',
            '--label=rsync',
            '--',
            'true'
        ])).toThrow(/requires --progress/)

        const until = parseJobArgs([
            'run',
            'sid',
            'dogfood',
            '--label=countdown',
            '--progress=until',
            '--until=2099-01-01T00:00:00.000Z',
            '--',
            'sleep',
            '1'
        ])
        expect(until.progress).toBe('until')
        expect(until.untilMs).toBe(Date.parse('2099-01-01T00:00:00.000Z'))
        expect(until.remaining).toBeGreaterThan(0)
        expect(until.total).toBe(until.remaining)
        expect(until.unit).toBe('s')
    })

    it('parses --wake-on-terminal and --wake-prompt on update (dogfood arm-later)', () => {
        const parsed = parseJobArgs([
            'update',
            'sid',
            'oos-llm-from-studio',
            '--done',
            '1',
            '--total',
            '2',
            '--wake-on-terminal',
            '--wake-prompt',
            'delete studio dupes'
        ])
        expect(parsed.action).toBe('update')
        expect(parsed.wakeOnTerminal).toBe(true)
        expect(parsed.wakePrompt).toBe('delete studio dupes')
        expect(parsed.done).toBe(1)
        expect(parsed.total).toBe(2)
    })

    it('rejects --wake-prompt without a value', () => {
        expect(() => parseJobArgs([
            'update',
            'sid',
            'k',
            '--wake-on-terminal',
            '--wake-prompt'
        ])).toThrow(/--wake-prompt requires a value/)
    })

    it('rejects bad status', () => {
        expect(() => parseJobArgs(['update', 's', 'k', '--status', 'nope'])).toThrow(SessionJobError)
    })

    it('parses --started-at for set', () => {
        const parsed = parseJobArgs([
            'set',
            'sid',
            'beets',
            '--label=beets',
            '--progress=unknown',
            '--started-at=1785304595000'
        ])
        expect(parsed.startedAt).toBe(1_785_304_595_000)
    })

    it('allows --started-at on until run and stamps full-window total', () => {
        const until = Date.now() + 48 * 3600 * 1000
        const windowStart = until - 48 * 3600 * 1000
        const parsed = parseJobArgs([
            'run',
            'sid',
            'dogfood',
            '--label=countdown',
            '--progress=until',
            `--until=${until}`,
            `--started-at=${windowStart}`,
            '--',
            'sleep',
            '999999'
        ])
        expect(parsed.startedAt).toBe(windowStart)
        expect(parsed.total).toBe(48 * 3600)
        expect(parsed.remaining).toBeLessThanOrEqual(parsed.total!)
        expect(parsed.remaining).toBeGreaterThan(47 * 3600)
    })

    it('rejects numeric sleep under --progress unknown', () => {
        expect(() => parseJobArgs([
            'run',
            'sid',
            'dogfood',
            '--label=countdown',
            '--progress=unknown',
            '--',
            'sleep',
            '150747'
        ])).toThrow(/--progress until/)
    })

    it('accepts relative deadlines and preserves explicit countdowns', () => {
        const before = Date.now()
        const parsed = parseJobArgs(['run', 'sid', 'wait', '--progress=until', '--until=+5m', '--', 'sleep', '60'])
        expect(parsed.untilMs).toBeGreaterThanOrEqual(before + 300_000)
        expect(parsed.untilMs).toBeLessThanOrEqual(Date.now() + 300_000)
        expect(parsed.total).toBe(300)
        expect(parsed.durationMs).toBeUndefined()
    })

    it.each([
        ['bash', '-c', 'sleep 60'],
        ['sleep', 'infinity'],
        ['sleep', '60', '--help'],
        ['sleep', '9007199254740992'],
    ])('requires an explicit mode for unsupported command %j', (...command) => {
        expect(() => parseJobArgs(['run', 'sid', 'wait', '--', ...command])).toThrow(/requires --progress/)
    })

    it('rejects unrepresentable inferred deadlines', () => {
        expect(() => parseJobArgs(['run', 'sid', 'wait', '--', 'sleep', '8640000000000']))
            .toThrow(/supported timestamp range/)
    })

    it('does not infer over explicit progress or count fields', () => {
        expect(() => parseJobArgs(['run', 'sid', 'wait', '--progress=until', '--', 'sleep', '60']))
            .toThrow(/requires --until/)
        expect(() => parseJobArgs(['run', 'sid', 'wait', '--done=1', '--total=2', '--', 'sleep', '60']))
            .toThrow(/derives remaining/)
        expect(() => parseJobArgs(['set', 'sid', 'wait'])).toThrow(/requires --progress/)
    })

    it('auto-infers until progress mode when running numeric sleep without explicit progress', () => {
        const parsed = parseJobArgs([
            'run',
            'sid',
            'wait',
            '--label=wait',
            '--',
            'sleep',
            '60'
        ])
        expect(parsed.progress).toBe('until')
        expect(parsed.remaining).toBe(60)
        expect(parsed.total).toBe(60)
        expect(parsed.unit).toBe('s')
        expect(parsed.durationMs).toBe(60_000)
        expect(parsed.untilMs).toBeUndefined()

        // Multi-argument sleep: sleep 5 60 -> 65s
        const multiParsed = parseJobArgs([
            'run',
            'sid',
            'wait',
            '--label=wait',
            '--',
            'sleep',
            '5',
            '60'
        ])
        expect(multiParsed.progress).toBe('until')
        expect(multiParsed.remaining).toBe(65)
        expect(multiParsed.total).toBe(65)
    })

    it('rejects --started-at on update', () => {
        expect(() => parseJobArgs([
            'update',
            'sid',
            'beets',
            '--started-at=1785304595000'
        ])).toThrow(/--started-at is only valid with job set/)
    })

    it('rejects --started-at on unknown run', () => {
        expect(() => parseJobArgs([
            'run',
            'sid',
            'k',
            '--label=x',
            '--progress=unknown',
            '--started-at=1785304595000',
            '--',
            'true'
        ])).toThrow(/only valid with --progress until/)
    })

    it('rejects --heartbeat-sec on non-run actions', () => {
        expect(() => parseJobArgs([
            'set',
            'sid',
            'beets',
            '--label=beets',
            '--progress=unknown',
            '--heartbeat-sec=300'
        ])).toThrow(/--heartbeat-sec is only valid with job run/)
        expect(() => parseJobArgs([
            'update',
            'sid',
            'beets',
            '--heartbeat-sec=60'
        ])).toThrow(/--heartbeat-sec is only valid with job run/)
    })

    it.each([
        ['list', ['list', 'sid', '--label=x'], /job list does not accept mutation flags/],
        ['clear+status', ['clear', 'sid', 'beets', '--status', 'completed'], /job clear only accepts --expected-run-id/],
        ['run+status', ['run', 'sid', 'beets', '--label=x', '--progress=unknown', '--status', 'completed', '--', 'true'], /--status is not valid with job run/],
        ['clear+cmd', ['clear', 'sid', 'beets', '--', 'rm', '-rf', '/'], /-- <cmd> is only valid with job run/]
    ] as const)('rejects unsupported flags for %s', (_name, argv, pattern) => {
        expect(() => parseJobArgs([...argv])).toThrow(pattern)
    })

    it('parses --clear-remaining as null for update patches', () => {
        const parsed = parseJobArgs([
            'update',
            'sid',
            'beets',
            '--clear-remaining',
            '--done',
            '3',
            '--total',
            '10'
        ])
        expect(parsed.remaining).toBeNull()
        expect(parsed.done).toBe(3)
        expect(parsed.total).toBe(10)
    })

    it('parses --force on the three commands that can touch a live meter, and no others', () => {
        // The live guard lifts only when the operator says so: `--force` is the CLI's word
        // for the hub's `confirm=live`, and it belongs to the commands the guard answers —
        // clear (erase the record) and update/set (end it or write over it).
        expect(parseJobArgs(['clear', 'sid', 'beets', '--force']).force).toBe(true)
        expect(parseJobArgs(['clear', 'sid', 'beets']).force).toBeUndefined()
        expect(() => parseJobArgs(['clear', 'sid', 'beets', '--force', '--force'])).not.toThrow()
        expect(parseJobArgs(['update', 'sid', 'beets', '--status', 'failed', '--force']).force).toBe(true)
        expect(parseJobArgs([
            'set', 'sid', 'beets', '--label', 'x', '--progress', 'unknown', '--force'
        ]).force).toBe(true)
        for (const args of [
            ['list', 'sid', '--force'],
            ['run', 'sid', 'beets', '--label', 'x', '--progress', 'unknown', '--force', '--', 'sleep', '5']
        ]) {
            expect(() => parseJobArgs(args)).toThrow(/--force is only valid with job clear, update or set/)
        }
    })

    it('parses --run-id on set and --expected-run-id on update/clear', () => {
        const setParsed = parseJobArgs([
            'set',
            'sid',
            'beets',
            '--label=beets',
            '--progress=unknown',
            '--run-id=11111111-1111-1111-1111-111111111111'
        ])
        expect(setParsed.runId).toBe('11111111-1111-1111-1111-111111111111')

        const updateParsed = parseJobArgs([
            'update',
            'sid',
            'beets',
            '--remaining=9',
            '--expected-run-id=11111111-1111-1111-1111-111111111111'
        ])
        expect(updateParsed.expectedRunId).toBe('11111111-1111-1111-1111-111111111111')

        const clearParsed = parseJobArgs([
            'clear',
            'sid',
            'beets',
            '--expected-run-id=11111111-1111-1111-1111-111111111111'
        ])
        expect(clearParsed.expectedRunId).toBe('11111111-1111-1111-1111-111111111111')
    })

    it('rejects --run-id on update and --expected-run-id on set', () => {
        expect(() => parseJobArgs([
            'update',
            'sid',
            'beets',
            '--run-id=11111111-1111-1111-1111-111111111111'
        ])).toThrow(/--run-id is only valid with job set/)
        expect(() => parseJobArgs([
            'set',
            'sid',
            'beets',
            '--label=beets',
            '--progress=unknown',
            '--expected-run-id=11111111-1111-1111-1111-111111111111'
        ])).toThrow(/--expected-run-id is only valid with job update or clear/)
    })
})

describe('resolveSessionByPrefix', () => {
    const sessions = [
        { id: 'aaaaaaaa-1111-1111-1111-111111111111' },
        { id: 'bbbbbbbb-2222-2222-2222-222222222222' },
        { id: 'bbbbcccc-3333-3333-3333-333333333333' }
    ]

    it('matches exact id', () => {
        expect(resolveSessionByPrefix(sessions, sessions[0]!.id).id).toBe(sessions[0]!.id)
    })

    it('matches unique prefix', () => {
        expect(resolveSessionByPrefix(sessions, 'aaaa').id).toBe(sessions[0]!.id)
    })

    it('errors on ambiguous prefix', () => {
        expect(() => resolveSessionByPrefix(sessions, 'bbbb')).toThrow(/matches 2 sessions/)
    })

    it('errors on no match', () => {
        expect(() => resolveSessionByPrefix(sessions, 'zzzz')).toThrow(/no session matching/)
    })
})

describe('resolveSessionIdForJobCli', () => {
    it('passes a full UUID through when missing from the session list', () => {
        const deleted = 'cccccccc-4444-4444-4444-444444444444'
        expect(resolveSessionIdForJobCli([], deleted)).toBe(deleted)
    })

    it('still errors for a non-uuid prefix with no list match', () => {
        expect(() => resolveSessionIdForJobCli([], 'deadbeef')).toThrow(/no session matching/)
    })
})

describe('exitCodeForSessionJobError', () => {
    it('maps codes', () => {
        expect(exitCodeForSessionJobError(new SessionJobError('bad_args', 'x'))).toBe(2)
        expect(exitCodeForSessionJobError(new SessionJobError('auth_failed', 'x'))).toBe(3)
        expect(exitCodeForSessionJobError(new SessionJobError('not_found', 'x'))).toBe(4)
        expect(exitCodeForSessionJobError(new SessionJobError('ambiguous', 'x'))).toBe(5)
        expect(exitCodeForSessionJobError(new SessionJobError('run_mismatch', 'x'))).toBe(6)
        // A live meter: distinct from run_mismatch so a script can tell "stop the job" from
        // "another generation owns this key".
        expect(exitCodeForSessionJobError(new SessionJobError('attached_job_live', 'x'))).toBe(7)
        expect(exitCodeForSessionJobError(new SessionJobError('request_failed', 'x'))).toBe(1)
    })
})

describe('formatJobLine terminal sanitization', () => {
    it('strips ANSI/OSC and C0 controls from job text fields', () => {
        const line = formatJobLine({
            key: 'beets\u0007',
            label: '\u001b[31mimport\u001b[0m',
            status: 'running',
            unit: 'tracks\u001b]8;;http://evil\u0007',
            detail: 'phase\u001b]52;c;QUFB\u0007done\u009devil\u009c',
            runId: 'run-\u001b[1mid\u001b[0m',
            remaining: 3,
            heartbeatAt: Date.now() - 5_000,
            startedAt: Date.now() - 60_000
        }, { includeTiming: true })
        expect(line).not.toMatch(/\u001b/)
        expect(line).not.toMatch(/[\u0000-\u001f\u007f-\u009f]/)
        expect(line).toContain('beets')
        expect(line).toContain('import')
        expect(line).toContain('3 tracks left')
        expect(line).toContain('phase')
        expect(line).toContain('done')
        expect(line).toContain('runId run-id')
        expect(line).not.toMatch(/http:\/\/evil/)
        expect(line).not.toMatch(/QUFB/)
    })
})

describe('hapi job list clock (2026-12-11 audit, C)', () => {
    const hubNow = 1_700_000_000_000
    /** A row whose last heartbeat was [agoMs] before the hub's answer. */
    const job = (agoMs: number) => ({
        key: 'beets',
        label: 'beets import',
        status: 'running',
        heartbeatAt: hubNow - agoMs,
        startedAt: hubNow - agoMs - 60_000
    })

    it('ages a heartbeat on the hub clock, not on a laptop that runs fast', () => {
        // The laptop is 5 minutes ahead of the hub: measured against its own clock, a row that
        // died 20 minutes ago would print "heartbeat 0s ago" (clamped out of the future).
        const clock = vi.spyOn(Date, 'now').mockReturnValue(hubNow + 5 * 60_000)
        try {
            const line = formatCliJobLine(job(20 * 60_000), jobListNowMs(hubNow))
            expect(line).toContain('heartbeat 1200s ago')
            expect(line).not.toContain('heartbeat 0s ago')
        } finally {
            clock.mockRestore()
        }
    })

    it('does the same for a laptop that runs slow: a dead row never reads as fresh', () => {
        // 20 minutes behind: measured against its own clock a heartbeat 16 minutes old (outside
        // the window) sits in the future and prints "0s ago" — the row looks alive forever.
        const clock = vi.spyOn(Date, 'now').mockReturnValue(hubNow - 20 * 60_000)
        try {
            const line = formatCliJobLine(job(16 * 60_000), jobListNowMs(hubNow))
            expect(line).toContain('heartbeat 960s ago')
            expect(line).not.toContain('heartbeat 0s ago')
        } finally {
            clock.mockRestore()
        }
    })

    it('falls back to this machine when the hub named no clock', () => {
        const deviceNow = hubNow
        const clock = vi.spyOn(Date, 'now').mockReturnValue(deviceNow)
        try {
            // A hub of an earlier build sends no `serverTime`: there is nothing to prefer.
            expect(jobListNowMs(null)).toBe(deviceNow)
            expect(jobListNowMs(undefined)).toBe(deviceNow)
            expect(formatCliJobLine(job(60_000), jobListNowMs(null))).toContain('heartbeat 60s ago')
        } finally {
            clock.mockRestore()
        }
    })

    it('refuses a `serverTime` that is not an instant', () => {
        const clock = vi.spyOn(Date, 'now').mockReturnValue(hubNow)
        try {
            expect(jobListNowMs(0)).toBe(hubNow)
            expect(jobListNowMs(Number.NaN)).toBe(hubNow)
            expect(jobListNowMs(Number.POSITIVE_INFINITY)).toBe(hubNow)
        } finally {
            clock.mockRestore()
        }
    })

    it('keeps a heartbeat in the future at 0s rather than printing a negative age', () => {
        expect(formatCliJobLine(job(-30_000), hubNow)).toContain('heartbeat 0s ago')
    })
})
