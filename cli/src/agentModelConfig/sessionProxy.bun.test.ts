import { describe, expect, it } from 'vitest'
import { spawn } from 'node:child_process'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const cliRoot = join(here, '..', '..')

/** The proxy started on Bun by `sessionProxyOnBun.fixture.ts`; what it reported. */
async function runOnBun(): Promise<Record<string, unknown>> {
    const child = spawn(process.env.BUN ?? 'bun', ['run', join(here, 'sessionProxyOnBun.fixture.ts')], { cwd: cliRoot, stdio: ['ignore', 'pipe', 'pipe'] })
    let stdout = ''
    let stderr = ''
    child.stdout.on('data', (chunk: Buffer) => { stdout += chunk.toString('utf8') })
    child.stderr.on('data', (chunk: Buffer) => { stderr += chunk.toString('utf8') })
    const code = await new Promise<number | null>((resolve, reject) => {
        child.on('exit', resolve)
        child.on('error', reject)
    })
    const line = stdout.split('\n').find((candidate) => candidate.startsWith('{'))
    if (code !== 0 || !line) throw new Error(`the proxy on Bun did not report (exit ${code}): ${stderr.slice(-400) || stdout.slice(-400)}`)
    return JSON.parse(line) as Record<string, unknown>
}

/**
 * The session proxy as it runs for real: on Bun. Its other tests run on Node,
 * where `node:http` tells a server that its client gave up, and so the
 * gateway request stops by itself; under Bun it does not once the request's
 * body has been read (measured 2026-12-05), and a cancelled turn would pull
 * the whole answer for nobody. Only a run on Bun can tell whether a cancel
 * still reaches the gateway.
 */
describe('the session proxy on Bun', () => {
    it('goes on asking the gateway after its client gave up, and stops once the wrapper says the turn is aborted — which is why the wrapper says so', async () => {
        const report = await runOnBun()
        // It really ran on Bun: on Node this would say nothing.
        expect(report.runtime).toMatch(/^Bun /)
        expect(report.firstPieceArrived).toBe(true)
        // The fact the wrapper's own abort rests on. (Should Bun start reporting the client, this turns red: the
        // wrapper's abort is still right, only this note is out of date.)
        expect(report.stoppedByItself).toBe(false)
        // What `turnAbort` does in the wrapper when the hub asks for the turn to be aborted.
        expect(report.stoppedByAbortInFlight).toBe(true)
    }, 60_000)
})
