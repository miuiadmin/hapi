import Foundation
import HapiProtocol
import Testing

/// The hub clock on the wire, iOS side: the header `X-Hapi-Server-Time` the list
/// read carries on a `200` **and** on a `304`, and the rule that keeps an older
/// answer from moving the device's idea of the hub's clock backwards.
///
/// The three properties the store depends on, all stated here because they are
/// properties of `HubClock` rather than of the transport:
/// 1. the header's value is the sample (`clockMs(headerValue:)`);
/// 2. an answer from an older in-flight read is dropped — never sampled into the
///    past, which would make an expired `live` verdict read `live` again;
/// 3. an answer with no readable header is not a sample at all, so the standing
///    sample (or the wall clock, with none) keeps answering.
@Suite("Hub clock header")
struct HubClockHeaderTests {
    /// The name is a literal on both sides of the wire — the hub's
    /// `HUB_CLOCK_HEADER` (`hub/src/web/listJobState.ts`) and this one — pinned
    /// so a rename cannot land on one side only. It is also what the hub's CORS
    /// `exposeHeaders` lets a browser read.
    @Test func theHeaderIsNamedAsTheHubSendsIt() {
        #expect(HubClock.headerName == "X-Hapi-Server-Time")
    }

    @Test func readsWholeEpochMillisecondsAndNothingElse() {
        #expect(HubClock.clockMs(headerValue: "1765584000000") == 1_765_584_000_000)
        #expect(HubClock.clockMs(headerValue: " 1765584000000\n") == 1_765_584_000_000)
        // Absent, empty, not a number, not a whole number, not a millisecond
        // count: no sample rather than a wrong one — `0` would put the hub's
        // clock at the epoch and freeze every verdict measured on it.
        for unreadable in [nil, "", "   ", "soon", "NaN", "1e3", "+12", "-1", "0", "1.5", "0x10"] as [String?] {
            #expect(HubClock.clockMs(headerValue: unreadable) == nil, "\(unreadable ?? "nil") is not a clock")
        }
        // Beyond `Int` the value is no longer a millisecond count this device can age.
        #expect(HubClock.clockMs(headerValue: "99999999999999999999999") == nil)
    }

    /// The header is the sample a `304` carries — the body has none to give.
    @Test func aHeaderSampleAgesOnMeasuredTime() {
        var clock = HubClock()
        let order = clock.beginSample(deviceUptimeMs: 1_000)
        let fromHeader = HubClock.clockMs(headerValue: "1700000000000")
        #expect(fromHeader == 1_700_000_000_000)
        if let fromHeader {
            clock.observe(hubMs: fromHeader, order: order, deviceUptimeMs: 1_000)
        }
        #expect(clock.now(deviceUptimeMs: 1_000) == 1_700_000_000_000)
        #expect(clock.now(deviceUptimeMs: 1_000 + 2_000) == 1_700_000_002_000)
    }

    /// A slow answer to a request that started *before* the sample cannot replace
    /// it: the order was reserved at request start, so the late header is older
    /// news even when it arrives later.
    @Test func aHeaderFromAnOlderRequestIsDropped() {
        var clock = HubClock()
        let olderOrder = clock.beginSample(deviceUptimeMs: 1_000)
        let newerOrder = clock.beginSample(deviceUptimeMs: 1_000)

        // The newer read answers first, and is adopted.
        if let header = HubClock.clockMs(headerValue: "1700000005000") {
            clock.observe(hubMs: header, order: newerOrder, deviceUptimeMs: 1_000)
        }
        #expect(clock.now(deviceUptimeMs: 1_000) == 1_700_000_005_000)

        // The older one lands afterwards with an instant the hub has already
        // passed: sampling it would move the clock 5 s into the past.
        if let header = HubClock.clockMs(headerValue: "1700000000000") {
            clock.observe(hubMs: header, order: olderOrder, deviceUptimeMs: 1_000)
        }
        #expect(clock.now(deviceUptimeMs: 1_000) == 1_700_000_005_000)
    }

    /// An answer that carried no readable header is not a sample: the standing
    /// one keeps answering, and with none at all the device's wall clock does.
    @Test func anAnswerWithoutAReadableHeaderIsNotASample() {
        var clock = HubClock()
        let order = clock.beginSample(deviceUptimeMs: 1_000)
        if let header = HubClock.clockMs(headerValue: "nonsense") {
            clock.observe(hubMs: header, order: order, deviceUptimeMs: 1_000)
        }
        #expect(clock.sample == nil, "an unreadable header must not become a sample")
        let now = clock.now(deviceUptimeMs: 1_000)
        #expect(abs(now - HubClock.wallClockMs) < 5_000, "the wall clock is the documented fallback")
        // …for an *age* only. The same state is no claim at all: a verdict aged on the
        // device's wall clock is a claim nobody made (`HubClock.hubNowMs()`).
        #expect(clock.hubNowMs(deviceUptimeMs: 1_000) == nil)

        // With a sample standing, a header-less answer leaves it untouched.
        clock.observe(hubMs: 1_700_000_000_000, order: order, deviceUptimeMs: 1_000)
        let nextOrder = clock.beginSample(deviceUptimeMs: 1_500)
        if let header = HubClock.clockMs(headerValue: nil) {
            clock.observe(hubMs: header, order: nextOrder, deviceUptimeMs: 1_500)
        }
        #expect(clock.now(deviceUptimeMs: 1_500) == 1_700_000_000_500)
        #expect(clock.hubNowMs(deviceUptimeMs: 1_500) == 1_700_000_000_500, "with a sample, the claim clock is the hub's")
    }

    /// The claim clock is the age clock while there is a sample, and nothing at all
    /// without one — never the wall clock, which is the whole point (`hubNowMs`).
    @Test func theClaimClockIsTheHubOrNothing() {
        var clock = HubClock()
        #expect(clock.hubNowMs(deviceUptimeMs: 5_000) == nil)
        clock.observe(hubMs: 1_700_000_000_000, order: 1, deviceUptimeMs: 5_000)
        #expect(clock.hubNowMs(deviceUptimeMs: 5_000) == 1_700_000_000_000)
        #expect(clock.hubNowMs(deviceUptimeMs: 5_000 + 1_234) == 1_700_000_001_234)
        #expect(clock.hubNowMs(deviceUptimeMs: 5_000) == clock.now(deviceUptimeMs: 5_000))
    }
}
