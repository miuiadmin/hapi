/**
 * The band at the top of the page that floating banners cover, in pixels — the number the app shell reserves above
 * every route, so a route's header starts below the banners instead of underneath them.
 *
 * One band, not two. The connection banners (`SyncingBanner`, `ReconnectingBanner`, …) and the update banner never
 * stack: while a connection banner is up the update banner is a block of the column (`inStatusStack`) and takes its
 * space in the flow, so it reports 0 here. The taller of the two is therefore the whole band — and a measurement that
 * arrives out of order cannot shrink it below the other banner's.
 *
 * The settings header was the page that showed what a floating card over an unreserved band costs: the update banner
 * sat on its title and its back button (2026-12-11 audit, W2).
 */
export function statusStackHeight(connectionBannerHeight: number, updateBannerHeight: number): number {
    const band = Math.max(connectionBannerHeight, updateBannerHeight)
    return Number.isFinite(band) && band > 0 ? band : 0
}