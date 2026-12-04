import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { RPC_METHODS } from '@hapi/protocol/rpcMethods'
import { MessageQueue2 } from '@/utils/MessageQueue2'
import { HAPI_MODEL_LAUNCH_ENV } from '@/agentModelConfig/sessionLaunch'
import { generateHookSettingsFile, rewriteHookSettingsEnv } from '@/modules/common/hooks/generateHookSettings'
import { runClaude } from './runClaude'
import { Session } from './session'
import type { EnhancedMode } from './loop'

const harness = vi.hoisted(() => {
    const rpcHandlers = new Map<string, (payload: unknown) => Promise<unknown>>()
    let userMessageHandler: ((message: unknown, localId?: string) => void) | null = null
    const generatedCalls: Array<{ options: Record<string, unknown>; path: string }> = []
    const metadataWrites: unknown[] = []
    // Mirrors ApiSessionClient.updateMetadata: mutators run in order against the local metadata.
    const state = { metadata: {} as Record<string, unknown> }
    const sessionStub: any = {
        rpcHandlerManager: {
            registerHandler: (method: string, handler: (payload: unknown) => Promise<unknown>) => {
                rpcHandlers.set(method, handler)
            }
        },
        updateMetadata: (mutator: (metadata: Record<string, unknown>) => Record<string, unknown>) => {
            state.metadata = mutator(structuredClone(state.metadata)) ?? state.metadata
            metadataWrites.push(structuredClone(state.metadata))
        },
        updateAgentState: () => {},
        getMetadata: () => state.metadata,
        flushMetadata: async () => true,
        refreshMetadata: async () => true,
        onReconnect: () => {},
        onMetadataApplied: () => {},
        keepAlive: () => {},
        sendSessionEvent: () => {},
        sendAgentMessage: () => {},
        sendClaudeSessionMessage: () => {},
        sendSessionDeath: () => {},
        flush: async () => true,
        close: async () => {},
        emitMessagesConsumed: () => {},
        notePendingHubPromptEcho: () => {},
        discardPendingHubPromptEcho: () => {},
        discardPendingHubPromptEchoText: () => {},
        onUserMessage: (handler: (message: unknown, localId?: string) => void) => {
            userMessageHandler = handler
        },
        onCancelQueuedMessage: () => {},
    }
    return {
        rpcHandlers,
        sessionStub,
        state,
        metadataWrites,
        getUserMessageHandler: () => userMessageHandler,
        resetUserMessageHandler: () => { userMessageHandler = null },
        generatedCalls,
        loopOpts: [] as any[],
        runError: null as unknown,
    }
})

vi.mock('@/agent/sessionFactory', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/agent/sessionFactory')>()
    return {
        ...actual,
        bootstrapSession: async () => ({
            api: {},
            session: harness.sessionStub,
            sessionInfo: { id: 'hapi-claude-launch-test', metadata: {} },
        }),
        bootstrapExistingSession: async () => ({
            api: {},
            session: harness.sessionStub,
            sessionInfo: { id: 'hapi-claude-launch-test', metadata: {} },
        }),
    }
})

vi.mock('@/claude/loop', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/claude/loop')>()
    return {
        ...actual,
        // The real loop runs for the session's lifetime, and letting it return
        // makes runClaude's cleanup call process.exit(); the test drives the
        // handlers directly instead.
        loop: async (opts: any) => {
            harness.loopOpts.push(opts)
            await new Promise<void>(() => {})
        },
    }
})

vi.mock('@/claude/utils/startHappyServer', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/claude/utils/startHappyServer')>()
    return {
        ...actual,
        startHappyServer: async () => ({ url: 'http://127.0.0.1:4999', toolNames: [], stop: async () => {} }),
        toClaudeAllowedHapiMcpTools: (names: string[]) => names,
    }
})

vi.mock('@/claude/utils/startHookServer', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/claude/utils/startHookServer')>()
    return {
        ...actual,
        startHookServer: async () => ({ port: 4998, token: 'hook-tok', stop: async () => {} }),
    }
})

vi.mock('@/claude/sdk/metadataExtractor', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/claude/sdk/metadataExtractor')>()
    return {
        ...actual,
        extractSDKMetadata: async () => ({ slashCommands: undefined }),
    }
})

vi.mock('./sdk/utils', async (importOriginal) => {
    const actual = await importOriginal<typeof import('./sdk/utils')>()
    return {
        ...actual,
        getDefaultClaudeCodePath: () => '/nonexistent/claude',
    }
})

vi.mock('@/modules/common/hooks/generateHookSettings', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/modules/common/hooks/generateHookSettings')>()
    return {
        ...actual,
        generateHookSettingsFile: (port: number, token: string, options: any) => {
            const path = actual.generateHookSettingsFile(port, token, options)
            harness.generatedCalls.push({ options, path })
            return path
        },
        rewriteHookSettingsEnv: vi.fn((filepath: string, env: Record<string, string>) => {
            actual.rewriteHookSettingsEnv(filepath, env)
        }),
    }
})

describe('runClaude model catalog launch plan', () => {
    const dirs: string[] = []
    let previousLoopCount = 0

    beforeEach(() => {
        harness.rpcHandlers.clear()
        harness.resetUserMessageHandler()
        harness.generatedCalls.length = 0
        harness.metadataWrites.length = 0
        // What bootstrap hands over for a runner-started session (sessionFactory).
        harness.state.metadata = { capabilities: { terminal: true }, flavor: 'claude' }
        previousLoopCount = harness.loopOpts.length
        harness.runError = null
        delete process.env[HAPI_MODEL_LAUNCH_ENV]
        vi.mocked(rewriteHookSettingsEnv).mockClear()
    })

    afterEach(async () => {
        delete process.env[HAPI_MODEL_LAUNCH_ENV]
        while (dirs.length > 0) {
            rmSync(dirs.pop()!, { recursive: true, force: true })
        }
    })

    /** Starts runClaude and waits until this instance reached the loop (identified by a fresh loop opts object). */
    async function startWrapper(options: NonNullable<Parameters<typeof runClaude>[0]>) {
        const runPromise = runClaude(options)
        runPromise.catch((error) => { harness.runError = error })
        await vi.waitFor(() => {
            if (harness.runError) throw harness.runError
            expect(harness.loopOpts.length).toBeGreaterThan(previousLoopCount)
            // The session-wide RPC handlers of THIS run are registered after the hook files exist.
            expect(harness.rpcHandlers.get(RPC_METHODS.SetSessionConfig)).toBeDefined()
        }, { timeout: 10_000, interval: 25 })
        const loopOpts = harness.loopOpts[harness.loopOpts.length - 1]

        // User messages stay deferred until the launcher reported a live
        // session (the mocked loop never does), so announce one and let the
        // catalog load settle.
        const liveSession = new Session({
            api: {} as never,
            client: harness.sessionStub,
            path: options.workingDirectory!,
            logPath: '/tmp/hapi-claude-launch-test.log',
            sessionId: null,
            claudeEnvVars: {},
            mcpServers: {},
            messageQueue: new MessageQueue2<EnhancedMode>((mode) => JSON.stringify(mode)),
            onModeChange: () => {},
            allowedTools: [],
            mode: 'remote',
            startedBy: 'runner',
            startingMode: 'remote',
            hookSettingsPath: '/tmp/hapi-claude-launch-test-hooks.json',
            permissionMode: 'default'
        })
        liveSession.stopKeepAlive()
        loopOpts.onSessionReady(liveSession)
        await vi.waitFor(() => {
            // The first message is handled synchronously once the pipeline is ready.
            harness.getUserMessageHandler()!({ content: { text: 'probe', attachments: [] } }, 'local-probe')
            expect(loopOpts.messageQueue.queue.length).toBeGreaterThan(0)
        }, { timeout: 5_000, interval: 10 })
        loopOpts.messageQueue.queue.length = 0
        return loopOpts
    }

    it('reads and deletes HAPI_MODEL_LAUNCH, writes env into both 0600 hook files, and rewrites + bumps launchRevision on set-session-config', async () => {
        const workDir = mkdtempSync(join(tmpdir(), 'hapi-claude-launch-'))
        dirs.push(workDir)
        process.env[HAPI_MODEL_LAUNCH_ENV] = JSON.stringify({
            catalogRevision: 1,
            claude: {
                sourceId: 'src_aaaaaaaa',
                env: {
                    ANTHROPIC_BASE_URL: 'https://gw-a.example.com',
                    ANTHROPIC_AUTH_TOKEN: 'sk-gw-a-secret',
                    ANTHROPIC_MODEL: 'glm-5.4[1m]',
                    UNALLOWED_KEY: 'must-be-filtered',
                },
            },
        })

        const loopOpts = await startWrapper({
            workingDirectory: workDir,
            startedBy: 'runner',
            startingMode: 'remote',
            model: 'glm-5.4[1m]',
        })

        // Deleted from process.env before any child starts.
        expect(HAPI_MODEL_LAUNCH_ENV in process.env).toBe(false)

        // Both remote and local hook settings files point at the per-session loopback proxy
        // (mode 0600) and NEVER write the real gateway secret key to disk.
        expect(harness.generatedCalls).toHaveLength(2)
        const remotePath = harness.generatedCalls[0].path
        const localPath = harness.generatedCalls[1].path
        let proxyUrl = ''
        let proxyToken = ''
        for (const filepath of [remotePath, localPath]) {
            if (process.platform !== 'win32') {
                expect(statSync(filepath).mode & 0o777).toBe(0o600)
            }
            const raw = readFileSync(filepath, 'utf8')
            expect(raw).not.toContain('sk-gw-a-secret')
            expect(raw).not.toContain('must-be-filtered')
            const parsed = JSON.parse(raw)
            expect(parsed.hooks.SessionStart).toHaveLength(1)
            expect(parsed.env.ANTHROPIC_BASE_URL).toMatch(/^http:\/\/127\.0\.0\.1:\d+\/claude$/)
            expect(parsed.env.ANTHROPIC_AUTH_TOKEN).toMatch(/^hapi-proxy-[a-f0-9]{48}$/)
            expect(parsed.env.ANTHROPIC_API_KEY).toBe('')
            expect(parsed.env.ANTHROPIC_MODEL).toBe('glm-5.4[1m]')
            proxyUrl = parsed.env.ANTHROPIC_BASE_URL
            proxyToken = parsed.env.ANTHROPIC_AUTH_TOKEN
        }

        // First user turn carries launchRevision: 1.
        harness.getUserMessageHandler()!({ content: { text: 'turn 1', attachments: [] } }, 'local-1')
        expect(loopOpts.messageQueue.queue[0].mode.launchRevision).toBe(1)

        // Switch gateway via set-session-config with the same model string.
        const setConfig = harness.rpcHandlers.get(RPC_METHODS.SetSessionConfig)!
        const rpcResult = await setConfig({
            model: 'glm-5.4[1m]',
            launch: {
                catalogRevision: 2,
                claude: {
                    sourceId: 'src_bbbbbbbb',
                    env: {
                        ANTHROPIC_BASE_URL: 'https://gw-b.example.com',
                        ANTHROPIC_API_KEY: 'sk-gw-b-secret',
                        ANTHROPIC_MODEL: 'glm-5.4[1m]',
                        CLAUDE_CODE_USE_BEDROCK: '',
                    },
                },
            },
            respawn: true,
        })

        // RPC response never echoes the secret key.
        expect(JSON.stringify(rpcResult)).not.toContain('sk-gw-b-secret')

        // Both hook settings files were atomically rewritten, still pointing at the same
        // per-session loopback proxy with zero real keys on disk and preserving blankers.
        expect(rewriteHookSettingsEnv).toHaveBeenCalledTimes(2)
        for (const filepath of [remotePath, localPath]) {
            const raw = readFileSync(filepath, 'utf8')
            expect(raw).not.toContain('sk-gw-b-secret')
            const parsed = JSON.parse(raw)
            expect(parsed.env).toEqual({
                ANTHROPIC_BASE_URL: proxyUrl,
                ANTHROPIC_AUTH_TOKEN: proxyToken,
                ANTHROPIC_API_KEY: '',
                ANTHROPIC_MODEL: 'glm-5.4[1m]',
                CLAUDE_CODE_USE_BEDROCK: '',
            })
        }

        // Next user turn carries launchRevision: 2, forcing a relaunch even though model stayed 'glm-5.4[1m]'.
        harness.getUserMessageHandler()!({ content: { text: 'turn 2', attachments: [] } }, 'local-2')
        expect(loopOpts.messageQueue.queue[1].mode.launchRevision).toBe(2)
    })

    it('keeps legacy sessions without HAPI_MODEL_LAUNCH unchanged (no env block, no launchRevision)', async () => {
        const workDir = mkdtempSync(join(tmpdir(), 'hapi-claude-legacy-'))
        dirs.push(workDir)

        const loopOpts = await startWrapper({
            workingDirectory: workDir,
            startedBy: 'runner',
            startingMode: 'remote',
        })

        expect(harness.generatedCalls).toHaveLength(2)
        for (const call of harness.generatedCalls) {
            expect(call.options.env).toBeUndefined()
            expect(JSON.parse(readFileSync(call.path, 'utf8')).env).toBeUndefined()
        }

        harness.getUserMessageHandler()!({ content: { text: 'legacy turn', attachments: [] } }, 'local-legacy')
        expect(loopOpts.messageQueue.queue[0].mode).not.toHaveProperty('launchRevision')

        // A set-session-config without a launch plan changes nothing about the hook files.
        const setConfig = harness.rpcHandlers.get(RPC_METHODS.SetSessionConfig)!
        await setConfig({ model: 'opus' })
        expect(rewriteHookSettingsEnv).not.toHaveBeenCalled()
        harness.getUserMessageHandler()!({ content: { text: 'legacy turn 2', attachments: [] } }, 'local-legacy-2')
        expect(loopOpts.messageQueue.queue[1].mode).not.toHaveProperty('launchRevision')
    })

    it('advertises modelCatalogLaunch in the session capabilities before any turn, keeping the other flags', async () => {
        const workDir = mkdtempSync(join(tmpdir(), 'hapi-claude-cap-'))
        dirs.push(workDir)

        await startWrapper({
            workingDirectory: workDir,
            startedBy: 'runner',
            startingMode: 'remote',
        })

        // The very first metadata write carries the flag, before the loop (and so
        // before the SetSessionConfig handler) exists.
        const first = harness.metadataWrites[0] as { capabilities: Record<string, unknown> }
        expect(first.capabilities.modelCatalogLaunch).toBe(true)
        expect(first.capabilities.terminal).toBe(true)

        // The later startup write (version probe -> conversationHistory) spreads
        // the existing capabilities instead of rebuilding them.
        const last = harness.state.metadata as { capabilities: Record<string, unknown> }
        expect(last.capabilities.modelCatalogLaunch).toBe(true)
        expect(last.capabilities.terminal).toBe(true)
        expect(last.capabilities.conversationHistory).toBeDefined()
    })
})
