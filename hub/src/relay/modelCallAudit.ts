import { appendFileSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs'
import { dirname } from 'node:path'
import { MODEL_RELAY_AUDIT_DAYS, ModelCallAuditRowSchema, type ModelCallAuditRow } from '@hapi/protocol/modelCatalog'

/** How many rows are kept in memory for the settings page. */
const KEPT_IN_MEMORY = 500
const DAY_MS = 24 * 60 * 60_000
/** When a row cannot be written, it is said again no sooner than this: once and never more hid a disk that stayed full. */
const WARN_EVERY_MS = 10 * 60_000

/**
 * The hub's record of the calls that went through its entry: one line of JSON
 * per call and per refusal, in one file, kept for `MODEL_RELAY_AUDIT_DAYS`
 * days. A row names a session, machines, a gateway, a model and sizes — never
 * a key, a token, or anything that was said. Without a file nothing is kept
 * beyond what fits in memory.
 */
export class ModelCallAudit {
    private rows: ModelCallAuditRow[] = []
    private warnedAt: number | null = null
    /** Rows and rewrites that could not be written, since the hub started. */
    failures = 0

    constructor(
        private readonly file: string | undefined,
        private readonly now: () => number = Date.now
    ) {}

    /** At start: drop what has aged out, and take the newest rows into memory for the page. */
    start(): void {
        this.prune()
    }

    add(row: ModelCallAuditRow): void {
        this.rows.push(row)
        if (this.rows.length > KEPT_IN_MEMORY) this.rows.splice(0, this.rows.length - KEPT_IN_MEMORY)
        if (!this.file) return
        try {
            appendFileSync(this.file, `${JSON.stringify(row)}\n`, { mode: 0o600 })
        } catch (error) {
            this.warn(error)
        }
    }

    /** The newest `limit` rows, newest first; only those of one machine when `machine` is named (the one that asked or the one that answered). */
    recent(limit = 200, machine?: string): ModelCallAuditRow[] {
        const rows = machine ? this.rows.filter((row) => row.caller === machine || row.provider === machine) : this.rows
        return rows.slice(-limit).reverse()
    }

    /** Rewrite the file without what has aged out. */
    prune(): void {
        if (!this.file) return
        try {
            let text = ''
            try {
                text = readFileSync(this.file, 'utf8')
            } catch {
                return // nothing was written yet
            }
            const cutoff = this.now() - MODEL_RELAY_AUDIT_DAYS * DAY_MS
            const kept: ModelCallAuditRow[] = []
            for (const line of text.split('\n')) {
                if (!line) continue
                let row: ModelCallAuditRow | null = null
                try {
                    const parsed = ModelCallAuditRowSchema.safeParse(JSON.parse(line))
                    if (parsed.success) row = parsed.data
                } catch {
                    row = null // a line cut short by a crash: dropped
                }
                if (row && row.at >= cutoff) kept.push(row)
            }
            mkdirSync(dirname(this.file), { recursive: true, mode: 0o700 })
            const temporary = `${this.file}.tmp`
            writeFileSync(temporary, kept.map((row) => `${JSON.stringify(row)}\n`).join(''), { mode: 0o600 })
            renameSync(temporary, this.file)
            this.rows = kept.slice(-KEPT_IN_MEMORY)
        } catch (error) {
            this.warn(error)
        }
    }

    private warn(error: unknown): void {
        this.failures += 1
        const now = this.now()
        if (this.warnedAt !== null && now - this.warnedAt < WARN_EVERY_MS) return
        this.warnedAt = now
        console.warn(`[MODEL RELAY] could not keep the record of calls (${this.failures} time(s) since the hub started): ${error instanceof Error ? error.message : String(error)}`)
    }
}
