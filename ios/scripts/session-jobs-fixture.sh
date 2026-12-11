#!/usr/bin/env bash
#
# session-jobs-fixture.sh — run the session-job liveness conformance pair on this
# machine.
#
# `shared/src/sessionJobs.fixtures.json` is read by two hand-written
# implementations of the same predicate: TypeScript `shared/src/sessionJobs.ts`
# (via `bun test`, `shared/src/sessionJobs.fixtures.test.ts`) and Swift
# `HapiProtocol.AttachedJob` (via `SessionJobLivenessFixtureTests.swift`). This
# script is the Swift half's runnable form: `swift test` cannot run in this repo
# (Command Line Tools ships no `swift-testing` module; `xcodebuild` is blocked on
# an unaccepted Xcode licence), so the same verifier is compiled with `swiftc`
# against the real `HapiProtocol` sources and executed.
#
# Exit 0 = both ports agree on every case in the file. Exit 1 = they do not (or
# the file is unreadable), with one line per disagreement.
#
# Run: bash ios/scripts/session-jobs-fixture.sh
set -uo pipefail

readonly HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly PKG="$(cd "$HERE/../Packages/HapiKit" && pwd)"
readonly FIXTURE="$PKG/../../../shared/src/sessionJobs.fixtures.json"

if [ ! -f "$FIXTURE" ]; then
    printf 'FAIL  session-jobs-fixture  the conformance file is missing: %s\n' "$FIXTURE"
    exit 1
fi

BUILD="$(mktemp -d "${TMPDIR:-/tmp}/hapi-session-jobs.XXXXXX")"
cleanup() { rm -rf "$BUILD"; }
trap cleanup EXIT

# The real module, source by source: no stubs, so a port that only compiles is
# not mistaken for a port that agrees.
SOURCES=()
while IFS= read -r file; do
    SOURCES+=("$file")
done < <(find "$PKG/Sources/HapiProtocol" -name '*.swift' -print | LC_ALL=C sort)
if [ "${#SOURCES[@]}" -eq 0 ]; then
    printf 'FAIL  session-jobs-fixture  no HapiProtocol sources under %s\n' "$PKG/Sources/HapiProtocol"
    exit 1
fi

# One compilation: HapiProtocol + the shared verifier + this harness. The
# verifier drops its `import HapiProtocol` under this flag (single-module build).
if ! swiftc \
    -D HAPI_SESSION_JOBS_HARNESS \
    -module-name session_jobs_fixture_harness \
    -o "$BUILD/harness" \
    "${SOURCES[@]}" \
    "$PKG/Tests/HapiProtocolTests/SessionJobLivenessFixture.swift" \
    "$HERE/session-jobs-fixture-main.swift"; then
    printf 'FAIL  session-jobs-fixture  the harness did not compile\n'
    exit 1
fi

"$BUILD/harness"
