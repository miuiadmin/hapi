/**
 * Whether an error is SQLite saying that the database is in another process's hands right now — a maintenance
 * job's transaction, a checkpoint, the recovery of a WAL — rather than anything wrong with the statement itself.
 * Such an error says nothing about the hub's own work: the same statement goes through once the other process
 * lets go.
 */
export function isLockError(error: unknown): boolean {
    const code = (error as { code?: unknown } | null)?.code
    if (typeof code === 'string') return code.startsWith('SQLITE_BUSY') || code.startsWith('SQLITE_LOCKED')
    // The same thing said in words, by a layer that kept the message and dropped the code.
    return /database (?:table )?is locked/i.test(String((error as { message?: unknown } | null)?.message ?? ''))
}

/** The SQLite code of an error, as the log names it: `SQLITE_BUSY_SNAPSHOT`; `unknown` when it has none. */
export function lockCode(error: unknown): string {
    const code = (error as { code?: unknown } | null)?.code
    return typeof code === 'string' ? code : 'unknown'
}
