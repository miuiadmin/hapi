/**
 * Maintenance: what is done to the hub's sessions as a whole rather than to
 * one of them ("restart all sessions", 2026-12-10).
 *
 * Owner-only, like the model catalog: a restart ends the processes of a
 * machine's sessions, which is a decision about the hub itself and not about
 * one namespace's work. `restartSessionNow` (the route of a single session)
 * stays where the session is, so nothing here is a second way into it.
 *
 * A restart of many is a run: planned first (which sessions, and why the rest
 * are left alone), then carried out in the hub's own process. `dryRun` answers
 * the plan and starts nothing — the page shows what a button would do before
 * anyone presses it.
 */
import { Hono, type Context } from 'hono'
import { z } from 'zod'
import type { SyncEngine } from '../../sync/syncEngine'
import { SessionRestartRefused } from '../../sync/syncEngine'
import type { WebAppEnv } from '../middleware/auth'
import { requireSyncEngine } from './guards'

const OWNER_ONLY_ERROR = 'Restarting every session is only available to the hub owner'

/** The body of a restart of many: strict, so a misspelt key is a 400 rather than a quiet default. */
const SessionRestartRunRequestSchema = z.object({
    machineIds: z.array(z.string().trim().min(1)).optional(),
    sessionIds: z.array(z.string().trim().min(1)).optional(),
    includeBusy: z.boolean().optional(),
    dryRun: z.boolean().optional()
}).strict()

/** The hub's engine for an owner of the default namespace; a 403 / 503 response otherwise. */
function maintenance(c: Context<WebAppEnv>, getSyncEngine: () => SyncEngine | null): SyncEngine | Response {
    if (c.get('namespace') !== 'default') {
        return c.json({ error: OWNER_ONLY_ERROR, code: 'namespace_forbidden' }, 403)
    }
    return requireSyncEngine(c, getSyncEngine)
}

export function createMaintenanceRoutes(getSyncEngine: () => SyncEngine | null): Hono<WebAppEnv> {
    const app = new Hono<WebAppEnv>()

    /**
     * What a restart of the namespace's sessions would do, and — unless this is
     * a `dryRun` — the run that does it. One run at a time: a second is refused
     * with the run already going (409), because what it would end is the
     * process the first one is in the middle of opening again.
     */
    app.post('/sessions/restart-all', async (c) => {
        const engine = maintenance(c, getSyncEngine)
        if (engine instanceof Response) return engine
        c.header('Cache-Control', 'no-store')

        // No body at all is a restart of everything the plan would queue: only a body that says something wrong is a 400.
        const parsed = SessionRestartRunRequestSchema.safeParse(await c.req.json().catch(() => null) ?? {})
        if (!parsed.success) {
            return c.json({
                error: 'Invalid restart options',
                issues: parsed.error.issues.map((issue) => ({ path: issue.path.join('.'), message: issue.message }))
            }, 400)
        }

        const namespace = c.get('namespace')
        try {
            const started = await engine.startSessionRestartRun(namespace, {
                ...(parsed.data.machineIds === undefined ? {} : { machineIds: parsed.data.machineIds }),
                ...(parsed.data.sessionIds === undefined ? {} : { sessionIds: parsed.data.sessionIds }),
                ...(parsed.data.includeBusy === undefined ? {} : { includeBusy: parsed.data.includeBusy }),
                dryRun: parsed.data.dryRun === true
            })
            const counts = started.plan.counts
            if (parsed.data.dryRun === true) {
                return c.json({ plan: started.plan, counts }, 200)
            }
            return c.json({ runId: started.runId, status: started.status, plan: started.plan, counts }, 202)
        } catch (error) {
            if (error instanceof SessionRestartRefused) {
                if (error.code === 'run_in_progress') {
                    const running = engine.currentSessionRestartRun(namespace)
                    return c.json({
                        error: error.message,
                        code: error.code,
                        ...(running === null ? {} : { runId: running.runId })
                    }, 409)
                }
                if (error.code === 'restart_disabled') {
                    return c.json({ error: error.message, code: error.code }, 503)
                }
                return c.json({ error: error.message, code: error.code }, 409)
            }
            throw error
        }
    })

    /** The run of the moment, if one is on its way — what a page opens with. */
    app.get('/sessions/restart-all', async (c) => {
        const engine = maintenance(c, getSyncEngine)
        if (engine instanceof Response) return engine
        c.header('Cache-Control', 'no-store')
        return c.json({ current: engine.currentSessionRestartRun(c.get('namespace')) })
    })

    /** One run by id, running or finished; a run of another namespace is not this namespace's to read. */
    app.get('/sessions/restart-all/:runId', async (c) => {
        const engine = maintenance(c, getSyncEngine)
        if (engine instanceof Response) return engine
        c.header('Cache-Control', 'no-store')
        const run = engine.getSessionRestartRun(c.req.param('runId'), c.get('namespace'))
        if (run === null) return c.json({ error: 'Run not found', code: 'run_not_found' }, 404)
        return c.json(run)
    })

    /**
     * Stops a run from starting anything more. What is in flight is not
     * interrupted — it is ending a process, and half of that is worse than
     * none — so the answer is "cancelling", not "cancelled".
     */
    app.post('/sessions/restart-all/:runId/cancel', async (c) => {
        const engine = maintenance(c, getSyncEngine)
        if (engine instanceof Response) return engine
        c.header('Cache-Control', 'no-store')
        const namespace = c.get('namespace')
        const runId = c.req.param('runId')
        if (engine.getSessionRestartRun(runId, namespace) === null) {
            return c.json({ error: 'Run not found', code: 'run_not_found' }, 404)
        }
        if (!engine.cancelSessionRestartRun(runId, namespace)) {
            return c.json({ error: 'Run is not running', code: 'run_not_running' }, 409)
        }
        return c.json({ cancelling: true })
    })

    return app
}