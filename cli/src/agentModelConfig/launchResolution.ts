import {
    MODEL_CALL_PREFIX,
    ModelLaunchPlanSchema,
    SessionLaunchPlanSchema,
    type ModelLaunchPlan,
    type SessionLaunchPlan,
} from '@hapi/protocol/modelCatalog'
import { normalizeGatewayUrl } from '@/modelRelay/machineKeys'
import { claudeKeyOnThisMachine } from './collect'
import { HAPI_HUB_ENTRY_ENV } from './sessionLaunch'
import { getActiveHubBaseUrl } from '@/api/hubEntryManager'

/**
 * What the hub sends a session, as the session's own wrapper process takes it.
 *
 * The hub's plan (`ModelLaunchPlan`) carries no key, and nothing has to be
 * added to it here except for one case: Claude Code on a gateway this machine
 * holds the key for — that key is this machine's own and is read where Claude
 * Code keeps it. Every other gateway is reached through the hub's entry, with
 * the session's token where its key would be (`framed`: the answer comes in
 * frames). dsh's own gateways are reached through dsh's own routes, whose keys
 * dsh reads itself; a catalog route is never one of them.
 *
 * The result exists in the wrapper's memory only and is written nowhere.
 */

/** The hub's entry for one gateway and agent: a session's calls go there, followed by the gateway's own path. */
export function entryFor(hubEntry: string, agent: 'claude' | 'dsh', sourceId: string): string {
    return `${hubEntry.replace(/\/+$/, '')}${MODEL_CALL_PREFIX}${agent}/${sourceId}`
}

/** Claude Code's key on this machine, when the wrapper was given none to look for itself. */
export interface ClaudeKeyOnThisMachine {
    baseUrl: string
    authEnvName: 'ANTHROPIC_AUTH_TOKEN' | 'ANTHROPIC_API_KEY'
    value: string
}

/** The hub asks for a session this machine cannot start as asked. The message names no secret. */
export class LaunchNotResolvableError extends Error {
    constructor(message: string) {
        super(message)
        this.name = 'LaunchNotResolvableError'
    }
}

function fromModelPlan(plan: ModelLaunchPlan, hubEntry: string, claudeKey: ClaudeKeyOnThisMachine | null): SessionLaunchPlan {
    const out: Record<string, unknown> = { catalogRevision: plan.catalogRevision }
    if (plan.claude) {
        const env: Record<string, string> = { ...plan.claude.env }
        // The hub blanks the auth variable the gateway is not used with; the other one is where the key goes.
        const authEnvName = env.ANTHROPIC_AUTH_TOKEN === '' ? 'ANTHROPIC_API_KEY' : 'ANTHROPIC_AUTH_TOKEN'
        if (plan.claude.keyHere) {
            const key = claudeKey && normalizeGatewayUrl(claudeKey.baseUrl) === normalizeGatewayUrl(plan.claude.baseUrl) ? claudeKey : null
            if (!key) throw new LaunchNotResolvableError('This machine holds no key for the gateway Claude Code is to use')
            env.ANTHROPIC_BASE_URL = plan.claude.baseUrl
            env[key.authEnvName] = key.value
            out.claude = { sourceId: plan.claude.sourceId, env }
        } else {
            if (!plan.relay?.sources.includes(plan.claude.sourceId)) throw new LaunchNotResolvableError('The hub named no way to the gateway Claude Code is to use')
            env.ANTHROPIC_BASE_URL = entryFor(hubEntry, 'claude', plan.claude.sourceId)
            env[authEnvName] = plan.relay.token
            out.claude = { sourceId: plan.claude.sourceId, env, framed: true }
        }
    }
    if (plan.dsh) {
        const routes = plan.dsh.routes.map((route) => {
            const { keyHere, sourceId, ...rest } = route
            if (keyHere) throw new LaunchNotResolvableError(`The gateway "${route.displayName}" is one of this machine's own dsh gateways: it is reached through dsh's own route, not through a route of the catalog`)
            if (!plan.relay?.sources.includes(sourceId)) throw new LaunchNotResolvableError(`The hub named no way to the gateway "${route.displayName}"`)
            return { ...rest, baseUrl: entryFor(hubEntry, 'dsh', sourceId), apiKey: plan.relay.token, framed: true as const }
        })
        // The fixed route as pointed at this session's proxy: every model of it is reached through the hub.
        let fixed: Record<string, unknown> | undefined
        if (plan.dsh.fixed) {
            const relay = plan.relay
            if (!relay || plan.dsh.fixed.models.some((entry) => !relay.sources.includes(entry.sourceId))) throw new LaunchNotResolvableError('The hub named no way to a gateway the fixed route lists')
            fixed = {
                original: plan.dsh.fixed.original,
                models: plan.dsh.fixed.models.map((entry) => ({ sourceId: entry.sourceId, entry: entryFor(hubEntry, 'dsh', entry.sourceId), apiKey: relay.token, model: entry.model })),
            }
        }
        if (plan.dsh.own || routes.length > 0 || fixed) {
            out.dsh = { ...(plan.dsh.own ? { own: plan.dsh.own } : {}), ...(fixed ? { fixed } : {}), routes }
        }
    }
    return SessionLaunchPlanSchema.parse(out)
}

/**
 * The plan the hub sent for a session, as the wrapper takes it. A hub of the
 * previous build sends the wrapper's own shape, keys in it; it is passed on as
 * it is, so that such a hub keeps working with this wrapper.
 *
 * @throws LaunchNotResolvableError when the plan cannot be started on this machine as asked.
 */
export async function resolveModelLaunch(
    raw: unknown,
    deps: { hubEntry: string; claudeKey?: () => Promise<ClaudeKeyOnThisMachine | null> }
): Promise<SessionLaunchPlan> {
    const plan = ModelLaunchPlanSchema.safeParse(raw)
    if (!plan.success) {
        const wrapperPlan = SessionLaunchPlanSchema.safeParse(raw)
        if (wrapperPlan.success) return wrapperPlan.data
        throw new Error('Invalid session launch plan')
    }
    // Claude Code's key is looked for only when the plan needs it.
    const claudeKey = plan.data.claude?.keyHere && deps.claudeKey ? await deps.claudeKey() : null
    return fromModelPlan(plan.data, deps.hubEntry, claudeKey)
}

/**
 * What a session's own wrapper process needs to take the hub's plan: the hub
 * entry this wrapper is on, and — when the plan asks for Claude Code on a
 * gateway this machine holds the key for — that key, read from this machine.
 */
export function resolveLaunchForThisWrapper(raw: unknown, env: NodeJS.ProcessEnv = process.env): Promise<SessionLaunchPlan> {
    return resolveModelLaunch(raw, {
        hubEntry: env[HAPI_HUB_ENTRY_ENV] || getActiveHubBaseUrl(),
        claudeKey: () => claudeKeyOnThisMachine({ env }),
    })
}

/** Whether a plan (of either shape) is one at all. */
export function isLaunchPlan(raw: unknown): raw is ModelLaunchPlan | SessionLaunchPlan {
    return ModelLaunchPlanSchema.safeParse(raw).success || SessionLaunchPlanSchema.safeParse(raw).success
}
