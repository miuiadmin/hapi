import { Fragment, type CSSProperties, type ReactNode } from 'react'
import { orderStatusSlots, type StatusStackSlots } from '@/lib/statusStack'

/**
 * The top of the app: the status column, then the page.
 *
 * Why it is a layout and not a widget: `--route-safe-area-top` has to have exactly one owner, and the owner has to know
 * whether the top of the screen is the status column or a route's own header. Before this, the shell padded itself by
 * the number a `fixed` banner reported and set `--route-safe-area-top: 0px` from that same number, so the CSS variable
 * had two owners (the shell and every route's `env(safe-area-inset-top)` fallback) and a banner that did not report a
 * height — `Syncing`, `Offline`, `VoiceError`, `RunnerVersionSkew` — silently covered the route header it sat on.
 *
 * Here the column is the first block of the column layout and it takes the safe-area inset itself, always, whether or
 * not it has anything to show: an empty padded block is exactly the band the route headers used to reserve for
 * themselves. Routes therefore always get `0px` and never add the inset twice.
 *
 * Everything the column can show is a block of it (`StatusStrip`, the two cards). Nothing in it may be `fixed`: a
 * positioned layer cannot reserve its space, and this whole change exists because the last set of positioned layers
 * stacked on top of each other. If a status ever genuinely has to float over a page — a modal, not a banner — it
 * belongs outside this component, and `StatusStack.test.tsx` fails when one appears here.
 */
export function StatusStack({
    slots,
    children,
}: {
    /** Which status sources are up. One entry per source, so a source cannot appear twice. */
    slots: StatusStackSlots
    /** The page. It starts below the column, never underneath it. */
    children: ReactNode
}) {
    const ordered = orderStatusSlots(slots)

    return (
        <div
            className="h-full min-h-0 flex flex-col"
            style={{ '--route-safe-area-top': '0px' } as CSSProperties}
        >
            {/* The single owner of the top inset, and of nothing else: `bg-[var(--app-bg)]` so the inset band is the
                same colour whether or not a strip is in it. */}
            <div
                data-testid="status-stack"
                className="shrink-0 flex flex-col bg-[var(--app-bg)] pt-[env(safe-area-inset-top)]"
            >
                {ordered.map(({ kind, node }) => (
                    <Fragment key={kind}>{node}</Fragment>
                ))}
            </div>
            <div className="flex min-h-0 flex-1 flex-col">{children}</div>
        </div>
    )
}
