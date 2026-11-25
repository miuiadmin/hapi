/**
 * Render probe for the session-open study (branch perf/research-probe only).
 *
 * Inert unless the page sets `window.__hapiProbe` before the app boots (the
 * measurement harness does that with an init script). The harness owns the
 * object and resets `events` / `counts` / `t0` before every open; the `prev*`
 * maps survive a reset so the first render of an open is compared against the
 * previous render, not against nothing.
 *
 * Everything here is a plain function call on a module-level object: no
 * React state, no subscriptions, nothing that can change what the app renders.
 */

type AnyRecord = Record<string, any>

export interface RenderProbe {
    /** performance.now() of the tap, set by the harness. */
    t0: number
    events: AnyRecord[]
    counts: Record<string, number>
    renderStart: Record<string, number>
    prevProps: Record<string, AnyRecord | undefined>
    prevFields: Record<string, AnyRecord | undefined>
    /** Set by the harness when it wants store notifications to carry a stack. */
    stacks?: boolean
}

export function renderProbe(): RenderProbe | null {
    if (typeof window === 'undefined') return null
    const probe = (window as unknown as { __hapiProbe?: RenderProbe }).__hapiProbe
    return probe && Array.isArray(probe.events) ? probe : null
}

export function probeEnabled(): boolean {
    return renderProbe() !== null
}

export function probeNow(): number {
    return performance.now()
}

/** Bump the render counter for `name`; returns the render's start time (undefined when off). */
export function probeRenderStart(name: string): number | undefined {
    const probe = renderProbe()
    if (!probe) return undefined
    const now = performance.now()
    probe.counts[name] = (probe.counts[name] ?? 0) + 1
    probe.renderStart[name] = now
    // One small event per render, so the analysis can bucket renders per commit.
    probe.events.push({ k: 'render', name, t: now })
    return now
}

/** Count something other than a render (a highlight pass, a storage write...). */
export function probeCount(name: string, by = 1): void {
    const probe = renderProbe()
    if (!probe) return
    probe.counts[name] = (probe.counts[name] ?? 0) + by
}

/** End of a commit: `start` is what probeRenderStart returned in the render body. */
export function probeCommit(name: string, start: number | undefined, extra?: AnyRecord): void {
    const probe = renderProbe()
    if (!probe || start === undefined) return
    const now = performance.now()
    probe.events.push({ k: 'commit', name, start, t: now, dur: now - start, ...extra })
}

export function probeMark(name: string, extra?: AnyRecord): void {
    const probe = renderProbe()
    if (!probe) return
    probe.events.push({ k: 'mark', name, t: performance.now(), ...extra })
}

/** Time a synchronous function: records {name, dur} and returns the function's value. */
export function probeTime<T>(name: string, fn: () => T, extra?: AnyRecord): T {
    const probe = renderProbe()
    if (!probe) return fn()
    const start = performance.now()
    try {
        return fn()
    } finally {
        const end = performance.now()
        probe.events.push({ k: 'time', name, start, t: end, dur: end - start, ...extra })
    }
}

/**
 * Compare an object of scalar/identity fields against the previous call.
 * Records the keys whose value is not Object.is to the previous one (an empty
 * list means "rendered again with nothing changed").
 */
export function probeDiffFields(name: string, fields: AnyRecord): string[] | undefined {
    const probe = renderProbe()
    if (!probe) return undefined
    const previous = probe.prevFields[name]
    probe.prevFields[name] = fields
    const changed: string[] = []
    for (const key of Object.keys(fields)) {
        const before = previous === undefined ? fields[key] : previous[key]
        if (!Object.is(before, fields[key])) changed.push(key)
    }
    probe.events.push({ k: 'diff', name, t: performance.now(), changed })
    return changed
}

/** Same, for a component's props object (its own enumerable keys). */
export function probeDiffProps(name: string, props: AnyRecord): string[] | undefined {
    const probe = renderProbe()
    if (!probe) return undefined
    const previous = probe.prevProps[name]
    probe.prevProps[name] = props
    const changed: string[] = []
    for (const key of Object.keys(props)) {
        const before = previous === undefined ? props[key] : previous[key]
        if (!Object.is(before, props[key])) changed.push(key)
    }
    probe.events.push({ k: 'props', name, t: performance.now(), changed, total: Object.keys(props).length })
    return changed
}

/** First stack frames of the caller (function name + chunk line), for attributing store writes. */
export function probeStack(depth = 4): string[] | undefined {
    const probe = renderProbe()
    if (!probe || !probe.stacks) return undefined
    const stack = new Error().stack ?? ''
    return stack.split('\n').slice(2, 2 + depth).map((line) => line.trim().replace(/^at\s+/, '').replace(/\(http[^)]*\/assets\//, '('))
}
