import { Hono, type Context } from 'hono'
import {
    MACHINE_CAPABILITIES,
    RPC_TARGET_MISSING_ERROR_CODE,
    UpdateAgentModelConfigRequestSchema,
} from '@hapi/protocol'
import { readAgentModelConfig, writeAgentModelConfig } from '../../config/agentModelConfig'
import { AgentModelConfigNotConfiguredError } from '../../sync/agentModelConfigCoordinator'
import { RpcTargetMissingError, RpcTimeoutError } from '../../sync/rpcGateway'
import type { Machine, SyncEngine } from '../../sync/syncEngine'
import type { WebAppEnv } from '../middleware/auth'
import { requireMachine, requireSyncEngine } from './guards'

const OWNER_ONLY_ERROR = 'Agent model configuration is only available to the hub owner'

function requireOwner(c: Context<WebAppEnv>): Response | null {
    if (c.get('namespace') !== 'default') {
        return c.json({ error: OWNER_ONLY_ERROR }, 403)
    }
    return null
}

function requireAgentModelConfigCapability(
    c: Context<WebAppEnv>,
    machine: Machine | Response
): Response | null {
    if (machine instanceof Response) return machine
    if (!machine.metadata?.capabilities?.includes(MACHINE_CAPABILITIES.AgentModelConfig)) {
        return c.json({
            error: 'This runner must be upgraded before applying centralized model configuration',
            code: 'runner_upgrade_required',
        }, 409)
    }
    return null
}

export function createAgentModelConfigRoutes(
    dataDir: string,
    getSyncEngine: () => SyncEngine | null
): Hono<WebAppEnv> {
    const app = new Hono<WebAppEnv>()

    app.get('/agent-model-config', async (c) => {
        const forbidden = requireOwner(c)
        if (forbidden) return forbidden

        c.header('Cache-Control', 'no-store')
        const engine = getSyncEngine()
        if (engine) {
            return c.json(await engine.getAgentModelConfigStatus())
        }
        const config = await readAgentModelConfig(dataDir)
        return c.json({ config, machines: [] })
    })

    app.put('/agent-model-config', async (c) => {
        const forbidden = requireOwner(c)
        if (forbidden) return forbidden

        const json = await c.req.json().catch(() => null)
        const parsed = UpdateAgentModelConfigRequestSchema.safeParse(json)
        if (!parsed.success) {
            return c.json({
                error: 'Invalid agent model configuration',
                issues: parsed.error.issues.map((issue) => ({
                    path: issue.path.join('.'),
                    message: issue.message,
                })),
            }, 400)
        }

        c.header('Cache-Control', 'no-store')
        const engine = getSyncEngine()
        if (engine) {
            return c.json(await engine.saveAgentModelConfig(dataDir, parsed.data))
        }
        const config = await writeAgentModelConfig(dataDir, parsed.data)
        return c.json({ config, machines: [] })
    })

    app.post('/agent-model-config/machines/:id/reapply', async (c) => {
        const forbidden = requireOwner(c)
        if (forbidden) return forbidden

        const engine = requireSyncEngine(c, getSyncEngine)
        if (engine instanceof Response) return engine

        const machineId = c.req.param('id')
        const machine = requireMachine(c, engine, machineId)
        if (machine instanceof Response) return machine

        if (!machine.active) {
            return c.json({ error: 'Machine is offline', code: 'machine_offline' }, 409)
        }

        const capErr = requireAgentModelConfigCapability(c, machine)
        if (capErr) return capErr

        c.header('Cache-Control', 'no-store')
        try {
            const result = await engine.reapplyAgentModelConfig(machineId)
            return c.json(result)
        } catch (error) {
            if (error instanceof AgentModelConfigNotConfiguredError) {
                return c.json({ error: error.message, code: 'agent_model_config_not_configured' }, 400)
            }
            if (error instanceof RpcTargetMissingError) {
                return c.json({ error: error.message, code: RPC_TARGET_MISSING_ERROR_CODE }, 503)
            }
            if (error instanceof RpcTimeoutError) {
                return c.json({ error: error.message, code: 'rpc_timeout' }, 504)
            }
            const message = error instanceof Error ? error.message : 'Failed to reapply model configuration'
            return c.json({ error: message }, 500)
        }
    })

    return app
}
