import Foundation

#if !HAPI_SESSION_JOBS_HARNESS
import HapiProtocol
#endif

/// `shared/src/sessionJobs.fixtures.json` — the one conformance file for the
/// session-job liveness verdict.
///
/// The verdict has two hand-written implementations: TypeScript
/// `shared/src/sessionJobs.ts` (`isAttachedJobStale` / `isAttachedJobLive` /
/// `attachedJobPrimaryState`) and Swift `HapiProtocol.AttachedJob`
/// (`isStale` / `isLiveForSection`). Both suites read this file, so changing one
/// side alone turns one of them red instead of letting iOS and the web describe
/// the same row two ways (2026-12-11 audit, B).
///
/// Kept free of `import Testing` on purpose: the SPM test
/// (`SessionJobLivenessFixtureTests.swift`) and the runnable harness
/// (`ios/scripts/session-jobs-fixture.sh`, needed because Command Line Tools
/// ships no `swift-testing` module) share this one verifier.
enum SessionJobLivenessFixture {
    struct Expectation: Decodable {
        /// This row's own silence (`AttachedJob.isStale`); `null` when there is
        /// no row, because "no heartbeat to age" is not "a fresh heartbeat".
        let rowIsStale: Bool?
        /// The session-busy verdict (`AttachedJob.isLiveForSection`).
        let isLive: Bool
        /// The word `GET /sessions/:id/jobs` sends (`attachedJobPrimaryState`).
        let primaryState: String
    }

    struct FixtureCase: Decodable {
        let name: String
        let description: String
        let job: AttachedJob?
        let expected: Expectation
    }

    struct Document: Decodable {
        let fixtureVersion: Int
        let description: String
        let now: Int
        let staleAfterMs: Int
        let cases: [FixtureCase]
    }

    /// The cases the file must keep: the boundary that decides "busy" from
    /// "leftover", the sibling fallback, and the row-less case.
    static let requiredCases = [
        "exactly-fifteen-minutes-is-still-a-report",
        "one-millisecond-past-the-window",
        "fresh-sibling-behind-an-old-primary-row",
        "missing-latest-running-heartbeat-falls-back-to-the-row",
        "missing-latest-running-heartbeat-with-a-stopped-row",
        "completed-with-a-fresh-heartbeat",
        "no-running-row-at-all",
    ]

    /// Same resolution as `CatalogTests`: this file lives in
    /// `ios/Packages/HapiKit/Tests/HapiProtocolTests/`, so three levels up is the
    /// package root and the repo-root fixture sits at
    /// `../../../shared/src/sessionJobs.fixtures.json`.
    ///
    /// `#filePath` is read in the body, not taken as a default argument: a
    /// default argument's `#filePath` is the *caller's* file, which would
    /// resolve the fixture relative to wherever the harness lives.
    static func url() -> URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent() // HapiProtocolTests
            .deletingLastPathComponent() // Tests
            .deletingLastPathComponent() // ios/Packages/HapiKit
            .appendingPathComponent("../../../shared/src/sessionJobs.fixtures.json")
            .standardizedFileURL
    }

    static func load(from url: URL) throws -> Document {
        try JSONDecoder().decode(Document.self, from: Data(contentsOf: url))
    }

    /// The word the hub sends for a row (`attachedJobPrimaryState`).
    ///
    /// This is a *caller* of `AttachedJob.primaryState(nowMs:)`, not a second
    /// implementation of it: the derivation lives in `HapiProtocol` so the app,
    /// the list verdict (`SessionSummary.jobState(nowMs:)`) and this verifier
    /// cannot drift apart (2026-12-11 audit, A).
    static func primaryState(of job: AttachedJob?, nowMs: Int) -> String {
        (job?.primaryState(nowMs: nowMs) ?? .none).rawValue
    }

    /// Every disagreement, in words. Empty means the two ports agree.
    static func failures(in document: Document) -> [String] {
        var failures: [String] = []

        if document.fixtureVersion != 1 {
            failures.append("fixtureVersion is \(document.fixtureVersion); this suite implements 1")
        }
        if document.staleAfterMs != AttachedJob.staleAfterMs {
            failures.append(
                "staleAfterMs is \(document.staleAfterMs), but the port hardcodes \(AttachedJob.staleAfterMs)"
            )
        }
        let names = Set(document.cases.map(\.name))
        if names.count != document.cases.count {
            failures.append("duplicate case names: the file must name every case once")
        }
        for required in requiredCases where !names.contains(required) {
            failures.append("\(required): required case is missing")
        }
        if !document.cases.contains(where: { $0.job == nil }) {
            failures.append("no-row-at-all: the file must carry a case with no job (null)")
        }

        let now = document.now
        for testCase in document.cases {
            let live = testCase.job?.isLiveForSection(nowMs: now) ?? false
            if live != testCase.expected.isLive {
                failures.append(
                    "\(testCase.name): isLiveForSection=\(live), the fixture says \(testCase.expected.isLive)"
                )
            }

            let state = primaryState(of: testCase.job, nowMs: now)
            if state != testCase.expected.primaryState {
                failures.append(
                    "\(testCase.name): primaryState=\(state), the fixture says \(testCase.expected.primaryState)"
                )
            }

            guard let job = testCase.job else {
                if let expected = testCase.expected.rowIsStale {
                    failures.append(
                        "\(testCase.name): no row, but the fixture expects rowIsStale=\(expected)"
                    )
                }
                continue
            }
            let rowIsStale = job.isStale(nowMs: now)
            if rowIsStale != testCase.expected.rowIsStale {
                let expected = testCase.expected.rowIsStale.map { "\($0)" } ?? "null"
                failures.append(
                    "\(testCase.name): isStale=\(rowIsStale), the fixture says \(expected)"
                )
            }
        }

        return failures
    }
}
