import { describe, expect, it } from 'vitest'
import { spawn } from 'node:child_process'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const cliRoot = join(here, '..', '..')

/** The handover's runner side on Bun, as `launchHandover.bun.fixture.ts` reported it. */
async function runOnBun(): Promise<Record<string, any>> {
    const child = spawn(process.env.HAPI_BUN_EXEC ?? 'bun', ['run', join(here, 'launchHandover.bun.fixture.ts')], { cwd: cliRoot, stdio: ['ignore', 'pipe', 'pipe'] })
    let stdout = ''
    let stderr = ''
    child.stdout!.on('data', (chunk: Buffer) => { stdout += chunk.toString('utf8') })
    child.stderr!.on('data', (chunk: Buffer) => { stderr += chunk.toString('utf8') })
    const code = await new Promise<number | null>((resolve, reject) => {
        child.once('exit', resolve)
        child.once('error', reject)
    })
    const line = stdout.split('\n').find((candidate) => candidate.startsWith('{"runtime"'))
    if (code !== 0 || !line) throw new Error(`the handover on Bun did not report (exit ${code}): ${stderr.slice(-600) || stdout.slice(-600)}`)
    return JSON.parse(line)
}

describe('the runner\'s side of the handover, on Bun (where the runners run)', () => {
    it('a wrapper that is gone at once, a plan bigger than any pipe buffer, a slow-booting wrapper, a spawn that fails', async () => {
        const report = await runOnBun()
        // It really ran on Bun.
        expect(report.runtime).toMatch(/^Bun /)
        // Nothing took the runner down, in any of the cases.
        expect(report.uncaught).toEqual([])
        // A. The runner went on past a write that broke.
        expect(report.A.uncaught).toEqual([])
        // B. and D. The whole plan reached the wrapper, at once and after a slow boot.
        expect(report.B).toEqual({ hadMark: true, bytes: report.BExpected, parsed: true, tokenLength: 3_000_000 })
        expect(report.D).toEqual({ hadMark: true, bytes: report.DExpected, parsed: true, tokenLength: 1_500_000 })
        // C. A spawn that fails leaves nothing to answer for on the pipe.
        expect(report.C.pid).toBeNull()
        expect(report.C.spawnError).toBe('ENOENT')
        // B. and D. read the whole plan and said so: nothing is said when they go.
        expect(report.Bwarns).toEqual([])
        expect(report.Dwarns).toEqual([])
        // E. A runner that exits before the plan is flushed into a wrapper that reads later: the wrapper gets an empty or cut plan.
        expect(report.E.runnerExit).toBe(0)
        expect(report.E.wrapperGot).not.toBeNull()
        expect(report.E.wrapperGot).toBeLessThan(report.EExpected)
        // F. The same runner, waiting for the write to be flushed (capped): the wrapper gets the whole plan.
        expect(report.F.runnerExit).toBe(0)
        expect(report.F.wrapperGot).toBe(report.EExpected)
    }, 60_000)

    it('a write that breaks (3 MB into a pipe whose reader died a second ago) is said in one line that quotes no token', async () => {
        const report = await runOnBun()
        // Bun (1.3.14) neither throws nor emits `error` for a pipe whose reader is gone: the runner has to look at whether the write was finished.
        expect(report.A2.warns).toHaveLength(1)
        expect(report.A2.warns[0]).toContain('launch plan could not be handed over')
        expect(report.A2.warns[0]).not.toContain('xxx')
        expect(report.A2.uncaught).toEqual([])
    }, 60_000)

    it('a wrapper that went after reading part of the plan — started as the runner starts wrappers — is said in one line; the stream alone says nothing there', async () => {
        const report = await runOnBun()
        // It really went half-way: some of the plan, not all of it.
        expect(report.M.wrapperGot).toBeGreaterThanOrEqual(100_000)
        expect(report.M.wrapperGot).toBeLessThan(report.MExpected)
        // Bun (1.3.14, measured) reports that write as finished, with no error: the runner knows from the wrapper's own word, which never came.
        expect(report.M.warns).toHaveLength(1)
        expect(report.M.warns[0]).toContain('launch plan could not be handed over')
        expect(report.M.warns[0]).toContain('before it had read')
        expect(report.M.warns[0]).not.toContain('tttt')
        expect(report.uncaught).toEqual([])
    }, 60_000)
})
