import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { en, ja, ru, zhCN } from '@/lib/locales'
import { RESTART_FAILURE_CODES, RESTART_SKIP_CODES } from '@/lib/restartWords'

const HUB = resolve(process.cwd(), '..', 'hub', 'src')

function readHub(path: string): string {
    return readFileSync(resolve(HUB, path), 'utf8')
}

/**
 * The codes `RestartSkipReason` declares, read out of the hub's own source.
 *
 * The page's word table is a copy of the hub's table, and a copy drifts. The
 * 2026-12-11 audit found four codes the copy had never been told about
 * (`busy`, `no_machine`, `retry_pending`, `session_not_found`), each of which a
 * Chinese page then showed as a bare code — `busy` on every session that became
 * busy after the plan was made, which is to say on ordinary runs. Reading the
 * union here is what keeps the copy honest.
 */
function planReasonCodes(): string[] {
    const source = readHub('sync/restartPlan.ts')
    const union = source.match(/export type RestartSkipReason =([\s\S]*?)\n\n/)
    expect(union, 'RestartSkipReason should be a union in restartPlan.ts').not.toBeNull()
    return [...union![1]!.matchAll(/'([a-z_]+)'/g)].map((match) => match[1]!)
}

/** The refusal codes the single-session route answers with, read out of its own table. */
function refusalCodes(): string[] {
    const source = readHub('web/routes/sessions.ts')
    const table = source.match(/const RESTART_REFUSED_STATUS[^=]*=\s*\{([\s\S]*?)\n\}/)
    expect(table, 'RESTART_REFUSED_STATUS should be a table in sessions.ts').not.toBeNull()
    return [...table![1]!.matchAll(/^\s{4}([a-z_]+):/gm)].map((match) => match[1]!)
}

const locales: Array<[string, Record<string, string>]> = [
    ['en', en],
    ['zh-CN', zhCN],
    ['ja', ja],
    ['ru', ru]
]

describe('restart code → words', () => {
    it('reads the hub’s own tables', () => {
        // A guard on the parsers: a rename in the hub would otherwise empty the list and pass.
        expect(planReasonCodes().length).toBeGreaterThanOrEqual(20)
        expect(refusalCodes().length).toBeGreaterThanOrEqual(20)
    })

    it('has words for every code the hub can put on a row', () => {
        const known = new Set<string>([...RESTART_SKIP_CODES, ...RESTART_FAILURE_CODES])
        const missing = [...new Set([...planReasonCodes(), ...refusalCodes()])].filter((code) => !known.has(code))
        expect(missing, 'codes the hub sends and the page has no words for').toEqual([])
    })

    it('ships every code in every locale', () => {
        // A missing key falls back to English — or, worse, to the bare code — silently. Nothing else notices a gap.
        for (const [name, dict] of locales) {
            const keys = [
                ...RESTART_SKIP_CODES.map((code) => `settings.machines.restartAll.skip.${code}`),
                ...RESTART_FAILURE_CODES.map((code) => `settings.machines.restartAll.failed.${code}`)
            ]
            expect(keys.filter((key) => !(dict[key] ?? '').trim()), `${name} is missing codes`).toEqual([])
        }
    })

    it('says a skip and a terminal state in different words', () => {
        // "Left alone" twice on one row read as a stutter: the status and its explanation said the same thing.
        for (const [name, dict] of locales) {
            expect(dict['settings.machines.restartAll.skip.other'], name)
                .not.toBe(dict['settings.machines.restartAll.status.skipped'])
        }
    })
})
