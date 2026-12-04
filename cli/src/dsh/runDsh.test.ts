import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { existsSync, readFileSync, rmSync, statSync } from 'node:fs'
import { RPC_METHODS } from '@hapi/protocol'
import { MessageQueue2 } from '@/utils/MessageQueue2'
import { HAPI_MODEL_LAUNCH_ENV } from '@/agentModelConfig/sessionLaunch'

const harness = vi.hoisted(() => {
    const session = {
        rpcHandlerManager: { registerHandler: vi.fn() },
        keepAlive: vi.fn(),
        emitMessagesConsumed: vi.fn(),
        updateMetadata: vi.fn(),
        onUserMessage: vi.fn(),
        onCancelQueuedMessage: vi.fn()
    }
    const lifecycleOptions: { stopKeepAlive?: () => void; onBeforeClose?: () => void | Promise<void> } = {}
    const lifecycle = {
        registerProcessHandlers: vi.fn(),
        cleanupAndExit: vi.fn(async () => {
            lifecycleOptions.stopKeepAlive?.()
        }),
        markCrash: vi.fn(),
        setSessionEndReason: vi.fn(),
        setArchiveReason: vi.fn()
    }

    return {
        session,
        lifecycle,
        lifecycleOptions,
        bootstrapExistingSession: vi.fn(),
        bootstrapSession: vi.fn(),
        setControlledByUser: vi.fn(),
        createRunnerLifecycle: vi.fn((options: typeof lifecycleOptions) => {
            lifecycleOptions.stopKeepAlive = options.stopKeepAlive
            lifecycleOptions.onBeforeClose = options.onBeforeClose
            return lifecycle
        }),
        registerKillSessionHandler: vi.fn(),
        registerSessionConfigRpc: vi.fn(),
        launcherLaunch: vi.fn(async () => {}),
        launcherConstructor: vi.fn(),
        launcherUpdateCatalogLaunch: vi.fn()
    }
})

vi.mock('@/agent/sessionFactory', () => ({
    bootstrapExistingSession: harness.bootstrapExistingSession,
    bootstrapSession: harness.bootstrapSession
}))
vi.mock('@/agent/runnerLifecycle', () => ({
    createRunnerLifecycle: harness.createRunnerLifecycle,
    setControlledByUser: harness.setControlledByUser
}))
vi.mock('@/claude/registerKillSessionHandler', () => ({
    registerKillSessionHandler: harness.registerKillSessionHandler
}))
vi.mock('@/agent/sessionConfigRpc', () => ({
    registerSessionConfigRpc: harness.registerSessionConfigRpc
}))
vi.mock('@/ui/logger', () => ({
    logger: {
        getLogPath: vi.fn(() => '/tmp/dsh-test/hapi.log'),
        debug: vi.fn()
    }
}))
vi.mock('./dshRemoteLauncher', () => ({
    DshRemoteLauncher: class {
        constructor(...args: unknown[]) {
            harness.launcherConstructor(...args)
        }

        async launch(): Promise<void> {
            await harness.launcherLaunch()
        }

        async kill(): Promise<void> {}

        updateCatalogLaunch(update: { overlayPath: string; revision: number }): void {
            harness.launcherUpdateCatalogLaunch(update)
        }
    }
}))

import { runDsh } from './runDsh'

describe('runDsh', () => {
    beforeEach(() => {
        harness.session.rpcHandlerManager.registerHandler.mockClear()
        harness.lifecycleOptions.stopKeepAlive = undefined
        harness.lifecycleOptions.onBeforeClose = undefined
        harness.bootstrapExistingSession.mockReset()
        harness.bootstrapSession.mockReset()
        harness.setControlledByUser.mockClear()
        harness.createRunnerLifecycle.mockClear()
        harness.registerKillSessionHandler.mockClear()
        harness.registerSessionConfigRpc.mockClear()
        harness.launcherLaunch.mockClear()
        harness.launcherConstructor.mockClear()
        harness.launcherUpdateCatalogLaunch.mockClear()
        delete process.env[HAPI_MODEL_LAUNCH_ENV]
        delete process.env.HAPI_DSH_KEY_bbbbbbbb
        delete process.env.HAPI_DSH_KEY_cccccccc
        harness.bootstrapExistingSession.mockResolvedValue({
            api: {},
            session: harness.session,
            sessionInfo: {
                id: 'hapi-session-dsh',
                metadata: { dshSessionId: 'dsh-session-1' }
            }
        })
    })

    type LauncherOpts = {
        onEffortRollback?: (effort: string | null | undefined) => void
        onEffortDiscovered?: (effort: string) => void
        onConfigDiscovered?: (model: string | null) => void
    }

    /** A fresh (not resumed) DSH session; returns what the launcher was built with. */
    async function launchFresh(opts: { modelReasoningEffort?: string } = {}): Promise<LauncherOpts> {
        harness.bootstrapSession.mockResolvedValue({
            api: {},
            session: harness.session,
            sessionInfo: { id: 'hapi-session-dsh', metadata: {} },
            metadata: {}
        })
        await runDsh({ startedBy: 'runner', workingDirectory: '/tmp/project', ...opts })
        return harness.launcherConstructor.mock.calls.at(-1)![1] as LauncherOpts
    }

    function lastKeepAliveRuntime(): Record<string, unknown> {
        return harness.session.keepAlive.mock.calls.at(-1)![2] as Record<string, unknown>
    }

    /** Drive one user turn through the registered callback and return the queued mode. */
    function queuedMode(): Record<string, unknown> {
        const push = vi.spyOn(MessageQueue2.prototype, 'push')
        try {
            // The session mock is shared across tests: the LAST registration is this run's.
            const onUserMessage = harness.session.onUserMessage.mock.calls.at(-1)![0] as (message: unknown, localId: string) => void
            onUserMessage({ content: { text: 'hello', attachments: [] } }, 'local-1')
            return push.mock.calls[0]![1] as Record<string, unknown>
        } finally {
            push.mockRestore()
        }
    }

    it('seeds a spawn-time reasoning effort into the hub row and every queued turn', async () => {
        const launcherOpts = await launchFresh({ modelReasoningEffort: 'max' })

        expect(harness.bootstrapSession).toHaveBeenCalledWith(expect.objectContaining({ flavor: 'dsh', modelReasoningEffort: 'max' }))
        launcherOpts.onConfigDiscovered?.('["deepseek-official","glm-5.4"]')
        expect(lastKeepAliveRuntime().modelReasoningEffort).toBe('max')
        expect(queuedMode().modelReasoningEffort).toBe('max')
    })

    it('shows the level the agent really runs with when nothing was requested', async () => {
        const launcherOpts = await launchFresh()

        launcherOpts.onEffortDiscovered?.('high')
        expect(lastKeepAliveRuntime().modelReasoningEffort).toBe('high')
        expect(queuedMode().modelReasoningEffort).toBe('high')
    })

    it('clears a dropped effort once, then carries no effort opinion on later turns', async () => {
        const launcherOpts = await launchFresh()

        launcherOpts.onEffortRollback?.('max')
        launcherOpts.onEffortRollback?.(undefined)
        // This one keepalive overwrites the hub value (null), so the picker
        // drops the failed pick…
        expect(lastKeepAliveRuntime().modelReasoningEffort).toBeNull()
        // …and later turns carry NO effort field: normalizing the dropped
        // preference to null would re-request "Default" (which dsh rejects)
        // and fail on every single turn.
        expect(queuedMode()).not.toHaveProperty('modelReasoningEffort')
    })

    it('registers the local handoff RPC for an active DSH resume', async () => {
        await runDsh({
            existingSessionId: 'hapi-session-dsh',
            resumeSessionId: 'dsh-session-1',
            startedBy: 'terminal',
            startingMode: 'remote',
            workingDirectory: '/tmp/project'
        })

        expect(harness.session.rpcHandlerManager.registerHandler).toHaveBeenCalledWith(
            RPC_METHODS.HandoffLocal,
            expect.any(Function)
        )
    })

    afterEach(() => {
        delete process.env[HAPI_MODEL_LAUNCH_ENV]
        delete process.env.HAPI_DSH_KEY_bbbbbbbb
        delete process.env.HAPI_DSH_KEY_cccccccc
    })

    it('reads HAPI_MODEL_LAUNCH at startup, starts the per-session proxy, writes a per-session 0600 route table without keys, and handles launch updates in set-session-config', async () => {
        process.env[HAPI_MODEL_LAUNCH_ENV] = JSON.stringify({
            catalogRevision: 1,
            dsh: {
                routes: [{
                    route: 'hapi-bbbbbbbb',
                    displayName: 'Gateway B',
                    baseUrl: 'https://gw-b.example.com',
                    apiKeyEnv: 'HAPI_DSH_KEY_bbbbbbbb',
                    apiKey: 'sk-dsh-b-secret',
                    models: [{ id: 'm1' }],
                }],
            },
        })

        let resolveLaunch!: () => void
        harness.launcherLaunch.mockImplementationOnce(() => new Promise<void>((resolve) => {
            resolveLaunch = resolve
        }))

        harness.bootstrapSession.mockResolvedValue({
            api: {},
            session: harness.session,
            sessionInfo: { id: 'hapi-session-dsh', metadata: {} },
            metadata: {},
        })

        const runPromise = runDsh({ startedBy: 'runner', workingDirectory: '/tmp/project' })
        await vi.waitFor(() => {
            expect(harness.launcherConstructor).toHaveBeenCalled()
        })

        // HAPI_MODEL_LAUNCH deleted from process.env.
        expect(HAPI_MODEL_LAUNCH_ENV in process.env).toBe(false)

        const launcherOpts = harness.launcherConstructor.mock.calls.at(-1)![1] as {
            catalogOverlayPath?: string
            catalogRevision?: number
        }
        expect(launcherOpts.catalogRevision).toBe(1)
        expect(launcherOpts.catalogOverlayPath).toBeTruthy()
        expect(existsSync(launcherOpts.catalogOverlayPath!)).toBe(true)
        if (process.platform !== 'win32') {
            expect(statSync(launcherOpts.catalogOverlayPath!).mode & 0o777).toBe(0o600)
        }
        const initialOverlay = readFileSync(launcherOpts.catalogOverlayPath!, 'utf8')
        expect(initialOverlay).toContain('hapi-bbbbbbbb')
        // The route table names this session's loopback proxy, never the gateway's real address or key.
        expect(initialOverlay).toMatch(/baseURL: '?http:\/\/127\.0\.0\.1:\d+\/dsh\/hapi-bbbbbbbb'?/)
        expect(initialOverlay).not.toContain('https://gw-b.example.com')
        expect(initialOverlay).not.toContain('sk-dsh-b-secret')
        // The child's environment carries the proxy's one-off token under the route's key name, never the real key:
        // the real key lives only in the wrapper's memory.
        const routeKey = process.env.HAPI_DSH_KEY_bbbbbbbb
        expect(routeKey).toMatch(/^hapi-proxy-[a-f0-9]{48}$/)
        expect(routeKey).not.toBe('sk-dsh-b-secret')
        expect(JSON.stringify(process.env)).not.toContain('sk-dsh-b-secret')
        // Loopback is kept out of system/corporate proxies.
        expect(process.env.NO_PROXY).toContain('127.0.0.1')
        expect(process.env.no_proxy).toContain('127.0.0.1')

        // Mid-session set-session-config carrying a new launch plan updates overlay, env, and launcher.
        const rpcOpts = harness.registerSessionConfigRpc.mock.calls.at(-1)![0] as {
            onApply: (config: Record<string, unknown>) => Promise<void>
        }
        await rpcOpts.onApply({
            model: '["hapi-cccccccc","m2"]',
            launch: {
                catalogRevision: 2,
                dsh: {
                    routes: [{
                        route: 'hapi-cccccccc',
                        displayName: 'Gateway C',
                        baseUrl: 'https://gw-c.example.com',
                        apiKeyEnv: 'HAPI_DSH_KEY_cccccccc',
                        apiKey: 'sk-dsh-c-secret',
                        models: [{ id: 'm2' }],
                    }],
                },
            },
        })

        // Same one-off token for the new route (one proxy per session); the real key C never leaves the wrapper.
        expect(process.env.HAPI_DSH_KEY_cccccccc).toBe(routeKey)
        expect(JSON.stringify(process.env)).not.toContain('sk-dsh-c-secret')
        expect(harness.launcherUpdateCatalogLaunch).toHaveBeenCalledWith({
            overlayPath: launcherOpts.catalogOverlayPath,
            revision: 2,
        })
        const updatedOverlay = readFileSync(launcherOpts.catalogOverlayPath!, 'utf8')
        expect(updatedOverlay).toContain('hapi-cccccccc')
        expect(updatedOverlay).toMatch(/127\.0\.0\.1:\d+\/dsh\/hapi-cccccccc/)
        expect(updatedOverlay).not.toContain('https://gw-c.example.com')
        expect(updatedOverlay).not.toContain('sk-dsh-c-secret')

        // Closing the session runs the lifecycle's before-close hook (the lifecycle itself is mocked here):
        // awaited, it removes the per-session route table and stops the proxy.
        expect(existsSync(launcherOpts.catalogOverlayPath!)).toBe(true)
        await harness.lifecycleOptions.onBeforeClose!()
        expect(existsSync(launcherOpts.catalogOverlayPath!)).toBe(false)

        resolveLaunch()
        await runPromise
        delete process.env.HAPI_DSH_KEY_bbbbbbbb
        delete process.env.HAPI_DSH_KEY_cccccccc
    })

    it('advertises modelCatalogLaunch in the session capabilities, keeping the other flags', async () => {
        harness.session.updateMetadata.mockClear()
        await launchFresh()

        const mutators = harness.session.updateMetadata.mock.calls.map((call) => call[0] as (metadata: Record<string, unknown>) => Record<string, unknown>)
        expect(mutators.length).toBeGreaterThan(0)
        const next = mutators[0]({ capabilities: { terminal: true }, flavor: 'dsh' })
        expect(next).toEqual({
            capabilities: { terminal: true, modelCatalogLaunch: true },
            flavor: 'dsh',
        })
    })
})
