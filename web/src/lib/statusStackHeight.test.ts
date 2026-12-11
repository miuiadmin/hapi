import { describe, expect, it } from 'vitest'
import { statusStackHeight } from './statusStackHeight'

describe('statusStackHeight', () => {
    it('reserves nothing while nothing floats over the page', () => {
        expect(statusStackHeight(0, 0)).toBe(0)
    })

    it('reserves the update banner\'s band when it is the only one covering the top', () => {
        // 147 is a measured bottom edge: safe area, offset and the card itself (2026-12-11 audit, W2).
        expect(statusStackHeight(0, 147)).toBe(147)
    })

    it('reserves the connection banner\'s height when the update banner is a block of the column', () => {
        // In the status stack the update banner takes its space in the flow and reports 0: adding the two would
        // reserve its height twice.
        expect(statusStackHeight(52, 0)).toBe(52)
    })

    it('never stacks the two, and never shrinks below the taller', () => {
        // Out-of-order measurements: the band is the taller of the two, not their sum.
        expect(statusStackHeight(52, 147)).toBe(147)
        expect(statusStackHeight(147, 52)).toBe(147)
    })

    it('treats a measurement that never landed as no band', () => {
        expect(statusStackHeight(Number.NaN, 0)).toBe(0)
        expect(statusStackHeight(0, -1)).toBe(0)
    })
})