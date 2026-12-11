import Foundation

/// The hub's clock, sampled from a response that carried `serverTime`
/// (`GET /api/sessions?jobStates=true`, `GET /api/sessions/:id/jobs`).
///
/// Heartbeat instants belong to the hub, not to the device: a phone whose wall
/// clock is twenty minutes fast would age a live meter into a record (and offer
/// to erase work the hub still refuses to touch), and one twenty minutes slow
/// would keep a dead meter pulsing. So every `nowMs` a job predicate is handed
/// comes from here — the hub's own instant, advanced by *measured* elapsed time
/// rather than compared against the device's wall clock.
///
/// Mirrors web `HubClock` (`web/src/lib/hubClock.ts`): a sample pairs the hub's
/// `serverTime` with the device's monotonic uptime at the moment the response was
/// read, and samples are ordered by request start so a response to an older
/// in-flight request cannot overwrite a newer observation.
///
/// Without a sample the device's wall clock is the only answer available, and
/// every caller falls back to it (documented at each call site) — that is the
/// pre-v29.256 behaviour, kept only for hubs that never send `serverTime`.
public struct HubClock: Equatable, Sendable {
    public struct Sample: Equatable, Sendable {
        /// The hub's `serverTime` (epoch ms) at the moment the response was read.
        public var hubMs: Int
        /// The device's monotonic uptime (ms) at that same moment.
        public var deviceUptimeMs: Int
        /// Request-start ordering (`beginSample`); a response to an older
        /// in-flight request carries a smaller order and is ignored.
        public var order: Int

        public init(hubMs: Int, deviceUptimeMs: Int, order: Int) {
            self.hubMs = hubMs
            self.deviceUptimeMs = deviceUptimeMs
            self.order = order
        }
    }

    public private(set) var sample: Sample?
    /// The number of samples taken, i.e. the order of the next request.
    public private(set) var samplesTaken = 0

    public init() {}

    /// The device's monotonic clock — the one samples are taken on, so elapsed
    /// time survives a wall-clock change (NTP step, timezone, manual edit).
    public static var uptimeMs: Int {
        Int(ProcessInfo.processInfo.systemUptime * 1000)
    }

    /// The device's wall clock, used only when no sample exists at all.
    public static var wallClockMs: Int {
        Int(Date().timeIntervalSince1970 * 1000)
    }

    /// Reserve the order of a request that is about to be sent. Take it *before*
    /// the request starts, so two overlapping reads are ordered by start, not by
    /// arrival.
    public mutating func beginSample() -> Int {
        samplesTaken += 1
        return samplesTaken
    }

    /// Record a `serverTime` observation. A response to an older in-flight
    /// request (`order <` the standing sample's) is dropped: it describes a
    /// clock the hub has since moved past — including backwards, which is why
    /// the sample is not simply "the newest instant wins".
    public mutating func observe(hubMs: Int, order: Int, deviceUptimeMs: Int = HubClock.uptimeMs) {
        if let sample, order < sample.order { return }
        sample = Sample(hubMs: hubMs, deviceUptimeMs: deviceUptimeMs, order: order)
    }

    /// The hub's clock now: the sample advanced by the elapsed monotonic time.
    /// The device's wall clock until a sample exists.
    public func now(deviceUptimeMs: Int = HubClock.uptimeMs) -> Int {
        guard let sample else { return Self.wallClockMs }
        return sample.hubMs + (deviceUptimeMs - sample.deviceUptimeMs)
    }
}
