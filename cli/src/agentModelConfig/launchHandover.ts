import type { ChildProcess } from 'node:child_process'
import { logger } from '@/ui/logger'

/**
 * How the runner hands a session's wrapper the hub's launch plan.
 *
 * The plan carries the session's token for the hub's entry. It goes in over
 * the wrapper's standard input, which the runner writes and ends; it is never
 * put into the wrapper's environment: the operating system keeps a process's
 * initial environment for as long as the process lives, and any process of
 * the same user can read it (`ps -E`, `/proc/<pid>/environ`). A wrapper
 * deletes such a variable from its own view of its environment as soon as it
 * reads it, which keeps it from its children and from nobody else.
 */

/** The standard input a session's wrapper is started with: the pipe the plan is written into, or — with no plan — nothing, as it always was. */
export function launchPlanStdio(launch: unknown): 'pipe' | 'ignore' {
    return launch === undefined ? 'ignore' : 'pipe'
}

/**
 * Write the plan into the wrapper's standard input and end it. The wrapper
 * reads it to its end before it does anything else, so this is done at once.
 *
 * A pipe that cannot take the plan (the wrapper went already; the write
 * broke) is said in one line that quotes nothing of the plan, and the session
 * is left to start: without a plan, on what the machine has. It must not fail
 * the start of the session.
 */
export function handLaunchPlanToWrapper(
    child: Pick<ChildProcess, 'stdin'>,
    launch: unknown,
    log: Pick<typeof logger, 'warn'> = logger
): void {
    const stdin = child.stdin
    if (!stdin) return
    // A stream with no listener for its error event throws on one, which would take the runner down.
    stdin.on('error', (error: NodeJS.ErrnoException) => {
        log.warn(`[RUNNER RUN] The session's launch plan could not be handed over on the session's standard input (${describe(error)}); the session starts without a plan`)
    })
    try {
        stdin.end(JSON.stringify(launch))
    } catch (error) {
        log.warn(`[RUNNER RUN] The session's launch plan could not be handed over on the session's standard input (${describe(error as NodeJS.ErrnoException)}); the session starts without a plan`)
    }
}

/** An error's code, or its name: never its message, which may quote what was being written. */
function describe(error: NodeJS.ErrnoException): string {
    return typeof error.code === 'string' ? error.code : (error.name || 'Error')
}
