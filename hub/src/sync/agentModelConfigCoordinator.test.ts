import { describe, expect, it } from 'bun:test'
import {
    MACHINE_CAPABILITIES,
    RPC_METHODS,
    type ApplyAgentModelConfigRequest,
    type ApplyAgentModelConfigResponse,
    type HubAgentModelConfig,
} from '@hapi/protocol'
import type { Machine } from './machineCache'
import {
    AgentModelConfigCoordinator,
    AgentModelConfigNotConfiguredError,
} from './agentModelConfigCoordinator'

function makeMachine(
    id: string,
    opts?: {
        active?: boolean
        capable?: boolean
        namespace?: string
        displayName?: string
        host?: string
    }
): Machine {
    const capable = opts?.capable ?? true
    return {
        id,
        seq: 1,
        active: opts?.active ?? true,
        activeAt: Date.now(),
        createdAt: Date.now(),
        updatedAt: Date.now(),
        namespace: opts?.namespace ?? 'default',
        metadataVersion: 1,
        runnerStateVersion: 1,
        metadata: {
            host: opts?.host ?? `${id}.local`,
            platform: 'darwin',
            happyCliVersion: '0.36.7',
            homeDir: '/Users/test',
            happyHomeDir: '/Users/test/.hapi',
            happyLibDir: '/Users/test/.hapi/lib',
            ...(opts?.displayName ? { displayName: opts.displayName } : {}),
            capabilities: capable ? [MACHINE_CAPABILITIES.AgentModelConfig] : [],
        },
        runnerState: null,
    } as Machine
}

function makeOkResponse(revision: number, state: 'synced' | 'drifted' | 'conflict' = 'synced'): ApplyAgentModelConfigResponse {
    return {
        ok: true,
        revision,
        appliedAt: 1700000000000 + revision,
        flavors: {
            claude: {
                flavor: 'claude',
                state,
                changedKeys: ['ANTHROPIC_BASE_URL'],
                files: ['/tmp/.claude/settings.json'],
            },
        },
    }
}

describe('AgentModelConfigCoordinator', () => {
    it('stays inert and never calls runners when hub has no saved config', async () => {
        const calls: Array<{ machineId: string; request: ApplyAgentModelConfigRequest }> = []
        const machines = new Map<string, Machine>([['m1', makeMachine('m1')]])
        const coordinator = new AgentModelConfigCoordinator({
            readConfig: async () => null,
            listMachines: () => Array.from(machines.values()),
            getMachine: (id) => machines.get(id),
            applyToMachine: async (machineId, request) => {
                calls.push({ machineId, request })
                return makeOkResponse(request.revision)
            },
        })

        coordinator.handleRpcRegister({
            machineId: 'm1',
            method: RPC_METHODS.ApplyAgentModelConfig,
            namespace: 'default',
        })
        coordinator.handleMachineAlive('m1', 'default')
        await new Promise((resolve) => setTimeout(resolve, 10))

        expect(calls).toHaveLength(0)
        const status = await coordinator.getStatus()
        expect(status.config).toBeNull()
        expect(status.machines[0]?.state).toBe('inert')
    })

    it('fans out on save to online capable machines, marks needs-upgrade and offline without calling them', async () => {
        let storedConfig: HubAgentModelConfig | null = null
        const calls: Array<{ machineId: string; request: ApplyAgentModelConfigRequest }> = []
        const machines = new Map<string, Machine>([
            ['m-ok', makeMachine('m-ok', { displayName: 'Alpha' })],
            ['m-old', makeMachine('m-old', { displayName: 'Beta', capable: false })],
            ['m-off', makeMachine('m-off', { displayName: 'Gamma', active: false })],
        ])
        const coordinator = new AgentModelConfigCoordinator({
            readConfig: async () => storedConfig,
            listMachines: () => Array.from(machines.values()),
            getMachine: (id) => machines.get(id),
            applyToMachine: async (machineId, request) => {
                calls.push({ machineId, request })
                return makeOkResponse(request.revision)
            },
        })

        const result = await coordinator.saveAndFanOut(async () => {
            storedConfig = {
                revision: 1,
                updatedAt: 1000,
                defaults: { claude: { baseUrl: 'https://llm.example.com' } },
                machineOverrides: {
                    'm-ok': { claude: { model: 'override-model' } },
                },
            }
            return storedConfig
        })

        expect(calls).toHaveLength(1)
        expect(calls[0]?.machineId).toBe('m-ok')
        expect(calls[0]?.request.profile.claude).toEqual({
            baseUrl: 'https://llm.example.com',
            model: 'override-model',
        })

        const byId = new Map(result.machines.map((m) => [m.machineId, m]))
        expect(byId.get('m-ok')?.state).toBe('synced')
        expect(byId.get('m-old')?.state).toBe('needs-upgrade')
        expect(byId.get('m-off')?.state).toBe('offline')
    })

    it('pushes immediately on rpc-register and reconciles behind machines on heartbeat without overwriting drift', async () => {
        let nowMs = 10_000
        const config: HubAgentModelConfig = {
            revision: 2,
            updatedAt: 9_000,
            defaults: { claude: { baseUrl: 'https://llm.example.com' } },
        }
        const calls: ApplyAgentModelConfigRequest[] = []
        const machines = new Map<string, Machine>([['m1', makeMachine('m1')]])
        const coordinator = new AgentModelConfigCoordinator({
            readConfig: async () => config,
            listMachines: () => Array.from(machines.values()),
            getMachine: (id) => machines.get(id),
            applyToMachine: async (_id, request) => {
                calls.push(request)
                return makeOkResponse(request.revision)
            },
            now: () => nowMs,
        })

        // Runner registers ApplyAgentModelConfig -> immediate push
        coordinator.handleRpcRegister({
            machineId: 'm1',
            method: RPC_METHODS.ApplyAgentModelConfig,
            namespace: 'default',
        })
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(calls).toHaveLength(1)
        expect(calls[0]?.revision).toBe(2)

        // Runner reports drift at current revision 2 -> MUST NOT auto-push
        coordinator.handleMachineAlive('m1', 'default', {
            revision: 2,
            appliedAt: 10_500,
            flavors: {
                claude: { state: 'drifted', driftedKeys: ['ANTHROPIC_BASE_URL'] },
            },
        })
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(calls).toHaveLength(1)
        expect((await coordinator.getStatus()).machines[0]?.state).toBe('drifted')

        // Explicit reapply forces push even when drifted
        const reapplied = await coordinator.reapplyMachine('m1')
        expect(calls).toHaveLength(2)
        expect(calls[1]?.force).toBe(true)
        expect(reapplied.machine.state).toBe('synced')

        // Runner reports an older revision -> heartbeat triggers reconcile
        coordinator.handleMachineAlive('m1', 'default', {
            revision: 1,
            flavors: { claude: { state: 'synced' } },
        })
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(calls).toHaveLength(3)
    })

    it('applies exponential backoff on heartbeat retries and resets backoff on rpc-register', async () => {
        let nowMs = 100_000
        let shouldFail = true
        const config: HubAgentModelConfig = {
            revision: 1,
            updatedAt: 90_000,
            defaults: { claude: { baseUrl: 'https://llm.example.com' } },
        }
        let callCount = 0
        const machines = new Map<string, Machine>([['m1', makeMachine('m1')]])
        const coordinator = new AgentModelConfigCoordinator({
            readConfig: async () => config,
            listMachines: () => Array.from(machines.values()),
            getMachine: (id) => machines.get(id),
            applyToMachine: async (_id, request) => {
                callCount += 1
                if (shouldFail) throw new Error('temporary failure')
                return makeOkResponse(request.revision)
            },
            now: () => nowMs,
        })

        // First heartbeat attempt fails -> next retry at +5000ms
        coordinator.handleMachineAlive('m1', 'default')
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(callCount).toBe(1)
        expect((await coordinator.getStatus()).machines[0]?.state).toBe('error')

        // Before 5s elapsed -> skipped
        nowMs += 4_000
        coordinator.handleMachineAlive('m1', 'default')
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(callCount).toBe(1)

        // After 5s -> second attempt fails -> next retry at +15000ms
        nowMs += 2_000
        coordinator.handleMachineAlive('m1', 'default')
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(callCount).toBe(2)

        // Before 15s -> skipped
        nowMs += 10_000
        coordinator.handleMachineAlive('m1', 'default')
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(callCount).toBe(2)

        // Runner reconnects (rpc-register) -> bypasses backoff immediately
        shouldFail = false
        coordinator.handleRpcRegister({
            machineId: 'm1',
            method: RPC_METHODS.ApplyAgentModelConfig,
            namespace: 'default',
        })
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(callCount).toBe(3)
        expect((await coordinator.getStatus()).machines[0]?.state).toBe('synced')
    })

    it('coalesces concurrent auto-pushes to a single in-flight RPC per machine', async () => {
        const config: HubAgentModelConfig = {
            revision: 1,
            updatedAt: 1000,
            defaults: { claude: { baseUrl: 'https://llm.example.com' } },
        }
        let callCount = 0
        let releaseRpc!: () => void
        const machines = new Map<string, Machine>([['m1', makeMachine('m1')]])
        const coordinator = new AgentModelConfigCoordinator({
            readConfig: async () => config,
            listMachines: () => Array.from(machines.values()),
            getMachine: (id) => machines.get(id),
            applyToMachine: async (_id, request) => {
                callCount += 1
                await new Promise<void>((resolve) => { releaseRpc = resolve })
                return makeOkResponse(request.revision)
            },
        })

        coordinator.handleRpcRegister({
            machineId: 'm1',
            method: RPC_METHODS.ApplyAgentModelConfig,
            namespace: 'default',
        })
        coordinator.handleMachineAlive('m1', 'default')
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect(callCount).toBe(1)
        expect((await coordinator.getStatus()).machines[0]?.state).toBe('pending')

        releaseRpc()
        await new Promise((resolve) => setTimeout(resolve, 10))
        expect((await coordinator.getStatus()).machines[0]?.state).toBe('synced')
    })

    it('throws AgentModelConfigNotConfiguredError on reapply when hub has no config', async () => {
        const coordinator = new AgentModelConfigCoordinator({
            readConfig: async () => null,
            listMachines: () => [],
            getMachine: () => undefined,
            applyToMachine: async () => makeOkResponse(1),
        })
        await expect(coordinator.reapplyMachine('m1')).rejects.toThrow(AgentModelConfigNotConfiguredError)
    })
})
