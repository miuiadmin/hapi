import { describe, expect, it, vi } from 'vitest'
import type { ChildProcess } from 'node:child_process'
import { EventEmitter } from 'node:events'
import { handLaunchPlanToWrapper, waitForLaunchHandovers } from './launchHandover'

type FakeStdin = EventEmitter & { writableFinished: boolean; end: (...args: unknown[]) => void }

/** A wrapper's pipe as a test holds it: the end callback is kept until the test lets the write finish (or never). */
function fakeChild(options: { finishes?: boolean } = {}): { child: { stdin: FakeStdin }; callbacks: Array<() => void>; warned: string[] } {
    const callbacks: Array<() => void> = []
    const stdin = new EventEmitter() as FakeStdin
    stdin.writableFinished = false
    stdin.end = (...args: unknown[]) => {
        const callback = args.find((arg): arg is () => void => typeof arg === 'function')
        if (!callback) return
        callbacks.push(() => {
            stdin.writableFinished = options.finishes !== false
            callback()
        })
    }
    const warned: string[] = []
    return { child: { stdin }, callbacks, warned }
}

const PLAN = { catalogRevision: 1, claude: { sourceId: 'src_aaaaaaaa', env: { ANTHROPIC_MODEL: 'made-up-model' } } }

describe('what the runner is still writing into a wrapper\'s pipe', () => {
    it('is waited for: a runner that exits before the write is flushed leaves the wrapper an empty or cut plan, so stopping waits until it is written', async () => {
        const { child, callbacks, warned } = fakeChild()
        handLaunchPlanToWrapper(child as unknown as ChildProcess, PLAN, { warn: (line: string) => { warned.push(line) } })
        expect(callbacks).toHaveLength(1)
        // Still being written: not flushed yet.
        let state: string | undefined
        void waitForLaunchHandovers().then((outcome) => { state = outcome })
        await new Promise((resolve) => setTimeout(resolve, 20))
        expect(state).toBeUndefined()
        // The write finishes (the wrapper read its pipe dry): flushed.
        callbacks[0]!()
        await vi.waitFor(() => { expect(state).toBe('flushed') })
        expect(warned).toEqual([])
        // Nothing left to wait for.
        expect(await waitForLaunchHandovers()).toBe('flushed')
    })

    it('is given up after the cap when the write never finishes (a wrapper that reads nothing): waiting does not hold the runner for good', async () => {
        const { child, callbacks } = fakeChild()
        handLaunchPlanToWrapper(child as unknown as ChildProcess, PLAN, { warn: () => undefined })
        const started = Date.now()
        expect(await waitForLaunchHandovers(50)).toBe('timed out')
        expect(Date.now() - started).toBeGreaterThanOrEqual(40)
        expect(Date.now() - started).toBeLessThan(2_000)
        callbacks[0]!()
        expect(await waitForLaunchHandovers(50)).toBe('flushed')
    })

    it('a write that broke is not waited for: it is said, and nothing is left pending', async () => {
        const { child, callbacks, warned } = fakeChild({ finishes: false })
        handLaunchPlanToWrapper(child as unknown as ChildProcess, PLAN, { warn: (line: string) => { warned.push(line) } })
        callbacks[0]!()
        expect(warned).toHaveLength(1)
        expect(warned[0]).toContain('could not be handed over')
        expect(await waitForLaunchHandovers(50)).toBe('flushed')
    })

    it('a pipe that errors (Node\'s way of saying its reader is gone) is said once and not waited for', async () => {
        const { child, warned } = fakeChild()
        handLaunchPlanToWrapper(child as unknown as ChildProcess, PLAN, { warn: (line: string) => { warned.push(line) } })
        child.stdin.emit('error', Object.assign(new Error('write EPIPE'), { code: 'EPIPE' }))
        child.stdin.emit('error', Object.assign(new Error('write EPIPE'), { code: 'EPIPE' }))
        expect(warned).toHaveLength(1)
        expect(warned[0]).toContain('EPIPE')
        expect(await waitForLaunchHandovers(50)).toBe('flushed')
    })
})
