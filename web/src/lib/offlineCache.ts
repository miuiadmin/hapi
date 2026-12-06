import type { AuthResponse } from '@/types/api'

export const OFFLINE_CACHE_DB_NAME = 'hapi-offline-cache'
export const OFFLINE_CACHE_DB_VERSION = 1
export const OFFLINE_META_STORE = 'meta'
export const OFFLINE_WINDOWS_STORE = 'windows'
export const OFFLINE_WINDOWS_SCOPE_LRU_INDEX = 'by_scope_lru'

export const OFFLINE_WINDOW_MAX_COUNT = 15
export const OFFLINE_WINDOW_MAX_BYTES = 5 * 1024 * 1024
export const OFFLINE_WINDOW_TOTAL_BUDGET_BYTES = 40 * 1024 * 1024

export type OfflineMetaKind = 'sessions' | 'machines' | 'auth_hint'

export type OfflineAuthHint = {
    user: AuthResponse['user']
    jwt: string
    expMs: number
    savedAt: number
}

type MetaRow = { key: string; scope: string; kind: string; value: unknown; updatedAt: number }
type WindowRow<T = unknown> = { pk: string; scope: string; sessionId: string; payload: T; bytes: number; lruAt: number }

let dbPromise: Promise<IDBDatabase | null> | null = null
let activeScope: string | null = null
let lastLruAt = 0
let maxWindows = OFFLINE_WINDOW_MAX_COUNT
let maxWinBytes = OFFLINE_WINDOW_MAX_BYTES
let maxTotalBytes = OFFLINE_WINDOW_TOTAL_BUDGET_BYTES

const nextLruAt = () => (lastLruAt = Math.max(Date.now(), lastLruAt + 1))

function normalizeOrigin(origin: string): string {
    const s = origin.trim()
    if (!s) return typeof window !== 'undefined' && window.location?.origin ? window.location.origin : 'local'
    try { return new URL(s).origin } catch { return s.replace(/\/+$/, '') }
}

export function buildOfflineCacheScope(logicalHubOrigin: string, accountNs = 'default'): string {
    return `${normalizeOrigin(logicalHubOrigin)}::${accountNs.trim() || 'default'}`
}

export function decodeJwtClaims(token: string): { expMs: number | null; ns: string } {
    const part = token.split('.')[1]
    if (!part) return { expMs: null, ns: 'default' }
    try {
        const b64 = part.replace(/-/g, '+').replace(/_/g, '/').padEnd(Math.ceil(part.length / 4) * 4, '=')
        const p = JSON.parse(globalThis.atob(b64)) as { exp?: unknown; ns?: unknown }
        return {
            expMs: typeof p.exp === 'number' && Number.isFinite(p.exp) ? p.exp * 1000 : null,
            ns: typeof p.ns === 'string' && p.ns.trim() ? p.ns.trim() : 'default'
        }
    } catch {
        return { expMs: null, ns: 'default' }
    }
}

export function inferAuthSourceNamespace(
    source: { type: 'telegram' | 'accessToken' | 'passkey'; token?: string } | null
): string | null {
    if (!source || source.type !== 'accessToken' || typeof source.token !== 'string') return null
    const s = source.token.trim()
    const sep = s.lastIndexOf(':')
    if (sep > 0 && sep < s.length - 1) {
        const ns = s.slice(sep + 1).trim()
        if (ns) return ns
    }
    return 'default'
}

export const setActiveOfflineCacheScope = (scope: string | null): void => { activeScope = scope }
export const getActiveOfflineCacheScope = (): string => activeScope ?? buildOfflineCacheScope('', 'default')

export function isIndexedDbAvailable(): boolean {
    try { return typeof globalThis.indexedDB?.open === 'function' } catch { return false }
}

function openDb(): Promise<IDBDatabase | null> {
    if (!isIndexedDbAvailable()) return Promise.resolve(null)
    if (dbPromise) return dbPromise
    return (dbPromise = new Promise((resolve) => {
        try {
            const req = globalThis.indexedDB.open(OFFLINE_CACHE_DB_NAME, OFFLINE_CACHE_DB_VERSION)
            req.onupgradeneeded = () => {
                const db = req.result
                if (!db.objectStoreNames.contains(OFFLINE_META_STORE)) {
                    db.createObjectStore(OFFLINE_META_STORE, { keyPath: 'key' })
                }
                if (!db.objectStoreNames.contains(OFFLINE_WINDOWS_STORE)) {
                    db.createObjectStore(OFFLINE_WINDOWS_STORE, { keyPath: 'pk' })
                        .createIndex(OFFLINE_WINDOWS_SCOPE_LRU_INDEX, ['scope', 'lruAt'], { unique: false })
                }
            }
            req.onsuccess = () => {
                const db = req.result
                db.onversionchange = () => { try { db.close() } catch { /* noop */ } dbPromise = null }
                resolve(db)
            }
            req.onerror = req.onblocked = () => { dbPromise = null; resolve(null) }
        } catch {
            dbPromise = null
            resolve(null)
        }
    }))
}

const reqP = <T>(req: IDBRequest<T>) => new Promise<T>((res, rej) => {
    req.onsuccess = () => res(req.result)
    req.onerror = () => rej(req.error)
})

async function withTx<T>(
    stores: string | string[],
    mode: IDBTransactionMode,
    run: (tx: IDBTransaction) => Promise<T>,
    fallback: T
): Promise<T> {
    const db = await openDb()
    if (!db) return fallback
    try {
        const tx = db.transaction(stores, mode)
        const done = mode === 'readwrite'
            ? new Promise<void>((res, rej) => {
                tx.oncomplete = () => res()
                tx.onerror = tx.onabort = () => rej(tx.error)
            })
            : null
        const result = await run(tx)
        if (done) await done
        return result
    } catch {
        return fallback
    }
}

export function estimateStructuredBytes(value: unknown, cap = maxWinBytes + 1): number {
    let n = 0
    const walk = (v: unknown, d: number): void => {
        if (n > cap || v == null) return
        const t = typeof v
        if (t === 'string') { n += (v as string).length * 2; return }
        if (t === 'number' || t === 'boolean') { n += 8; return }
        if (t !== 'object' || d > 16) return
        n += 16
        if (Array.isArray(v)) {
            for (let i = 0; i < v.length && n <= cap; i++) walk(v[i], d + 1)
            return
        }
        for (const k in v as Record<string, unknown>) {
            if (Object.prototype.hasOwnProperty.call(v, k)) {
                n += k.length * 2
                walk((v as Record<string, unknown>)[k], d + 1)
                if (n > cap) return
            }
        }
    }
    walk(value, 0)
    return n
}

async function getScopeWindows(store: IDBObjectStore, scope: string): Promise<WindowRow[]> {
    const range = typeof IDBKeyRange !== 'undefined'
        ? IDBKeyRange.bound([scope, 0], [scope, Number.MAX_SAFE_INTEGER])
        : undefined
    const rows = await reqP<WindowRow[]>(store.index(OFFLINE_WINDOWS_SCOPE_LRU_INDEX).getAll(range))
    return range ? rows : rows.filter((r) => r.scope === scope)
}

export function readOfflineMeta<T>(scope: string, kind: OfflineMetaKind | string): Promise<T | null> {
    return withTx(OFFLINE_META_STORE, 'readonly', async (tx) => {
        const r = await reqP<MetaRow | undefined>(tx.objectStore(OFFLINE_META_STORE).get(`${scope}::${kind}`))
        return r && r.scope === scope ? r.value as T : null
    }, null)
}

export function writeOfflineMeta(scope: string, kind: OfflineMetaKind | string, value: unknown): Promise<boolean> {
    return withTx(OFFLINE_META_STORE, 'readwrite', async (tx) => {
        tx.objectStore(OFFLINE_META_STORE).put({ key: `${scope}::${kind}`, scope, kind, value, updatedAt: Date.now() })
        return true
    }, false)
}

export function deleteOfflineMeta(scope: string, kind: OfflineMetaKind | string): Promise<void> {
    return withTx(OFFLINE_META_STORE, 'readwrite', async (tx) => {
        tx.objectStore(OFFLINE_META_STORE).delete(`${scope}::${kind}`)
    }, undefined)
}

export function writeOfflineAuthHint(scope: string, hint: OfflineAuthHint): Promise<boolean> {
    return writeOfflineMeta(scope, 'auth_hint', {
        user: hint.user,
        jwt: hint.jwt,
        expMs: hint.expMs,
        savedAt: hint.savedAt
    })
}

export async function readOfflineAuthHint(scope: string, now = Date.now()): Promise<OfflineAuthHint | null> {
    const h = await readOfflineMeta<Partial<OfflineAuthHint>>(scope, 'auth_hint')
    if (!h || !h.jwt || typeof h.jwt !== 'string' || typeof h.expMs !== 'number' || !Number.isFinite(h.expMs) || h.expMs <= now || !h.user || typeof h.savedAt !== 'number') {
        return null
    }
    return { user: h.user, jwt: h.jwt, expMs: h.expMs, savedAt: h.savedAt }
}

export const clearOfflineAuthHint = (scope: string): Promise<void> => deleteOfflineMeta(scope, 'auth_hint')

export function readOfflineWindow<T>(scope: string, sessionId: string): Promise<T | null> {
    return withTx(OFFLINE_WINDOWS_STORE, 'readwrite', async (tx) => {
        const store = tx.objectStore(OFFLINE_WINDOWS_STORE)
        const r = await reqP<WindowRow<T> | undefined>(store.get(`${scope}::${sessionId}`))
        if (!r || r.scope !== scope) return null
        r.lruAt = nextLruAt()
        store.put(r)
        return r.payload
    }, null)
}

export function writeOfflineWindow<T>(scope: string, sessionId: string, payload: T, approxBytes?: number): Promise<boolean> {
    const bytes = approxBytes ?? estimateStructuredBytes(payload)
    if (bytes > maxWinBytes) return Promise.resolve(false)
    return withTx(OFFLINE_WINDOWS_STORE, 'readwrite', async (tx) => {
        const store = tx.objectStore(OFFLINE_WINDOWS_STORE)
        const pk = `${scope}::${sessionId}`
        store.put({ pk, scope, sessionId, payload, bytes, lruAt: nextLruAt() })

        const deleted = new Set<string>()
        const scoped = await getScopeWindows(store, scope)
        if (scoped.length > maxWindows) {
            scoped.sort((a, b) => a.lruAt - b.lruAt)
            let excess = scoped.length - maxWindows
            for (const r of scoped) {
                if (excess <= 0) break
                if (r.pk !== pk) { store.delete(r.pk); deleted.add(r.pk); excess -= 1 }
            }
        }

        const remaining = (await reqP<WindowRow[]>(store.getAll())).filter((r) => !deleted.has(r.pk))
        let total = remaining.reduce((s, r) => s + r.bytes, 0)
        if (total > maxTotalBytes) {
            remaining.sort((a, b) => a.lruAt - b.lruAt)
            for (const r of remaining) {
                if (total <= maxTotalBytes) break
                if (r.pk !== pk) { store.delete(r.pk); total -= r.bytes }
            }
        }
        return true
    }, false)
}

export function deleteOfflineWindow(scope: string, sessionId: string): Promise<void> {
    return withTx(OFFLINE_WINDOWS_STORE, 'readwrite', async (tx) => {
        tx.objectStore(OFFLINE_WINDOWS_STORE).delete(`${scope}::${sessionId}`)
    }, undefined)
}

export function listOfflineWindows(scope: string): Promise<Array<{ sessionId: string; bytes: number; lruAt: number }>> {
    return withTx(OFFLINE_WINDOWS_STORE, 'readonly', async (tx) =>
        (await getScopeWindows(tx.objectStore(OFFLINE_WINDOWS_STORE), scope))
            .map(({ sessionId, bytes, lruAt }) => ({ sessionId, bytes, lruAt })), [])
}

export function clearOfflineScope(scope: string): Promise<void> {
    return withTx([OFFLINE_META_STORE, OFFLINE_WINDOWS_STORE], 'readwrite', async (tx) => {
        const meta = tx.objectStore(OFFLINE_META_STORE)
        for (const r of await reqP<MetaRow[]>(meta.getAll())) {
            if (r.scope === scope) meta.delete(r.key)
        }
        const wins = tx.objectStore(OFFLINE_WINDOWS_STORE)
        for (const r of await getScopeWindows(wins, scope)) wins.delete(r.pk)
    }, undefined)
}

export function setOfflineCacheLimitsForTests(
    limits: { maxWindowsPerScope?: number; maxWindowBytes?: number; maxTotalWindowBytes?: number } | null
): void {
    maxWindows = limits?.maxWindowsPerScope ?? OFFLINE_WINDOW_MAX_COUNT
    maxWinBytes = limits?.maxWindowBytes ?? OFFLINE_WINDOW_MAX_BYTES
    maxTotalBytes = limits?.maxTotalWindowBytes ?? OFFLINE_WINDOW_TOTAL_BUDGET_BYTES
}

export function resetOfflineCacheForTests(): void {
    if (dbPromise) void dbPromise.then((db) => { try { db?.close() } catch { /* noop */ } })
    dbPromise = null
    activeScope = null
    lastLruAt = 0
    setOfflineCacheLimitsForTests(null)
}
