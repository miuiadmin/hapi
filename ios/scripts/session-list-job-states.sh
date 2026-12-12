#!/usr/bin/env bash
#
# session-list-job-states.sh — run the iOS session list's job-verdict harness on
# this machine.
#
# `?jobStates=true` puts the hub's own answer beside each list row
# (`attachedJobState` / `attachedJobLiveUntil`, hub v29.258+). The list must
# *age* that answer on the hub's clock and keep both keys across every rebuild
# path — a full `Session` event, a `SessionPatch`, a refresh reconcile. The web
# list lost them on every full event because `upsertSessionSummary` simply did
# not carry them (2026-12-11 audit, A); this harness pins the iOS half.
#
# `swift test` cannot run on a Mac whose toolchain is Command Line Tools only (no
# `swift-testing` module, and `xcodebuild` is blocked on an unaccepted Xcode
# licence), so the *real* `SessionListModel.swift` is compiled above the real
# `HapiClient` module with `swiftc` and driven through the store's real rebuild
# paths. Only the HTTP transport is scripted; there is no hub, no network and no
# disk snapshot.
#
# CI: yes — `.github/workflows/ios.yml`, job `package-tests` (runner `xcode-27`,
# after `swift test`, as its own serial step with `timeout-minutes: 15`). It runs
# there because the only thing it needs is what that job has already built:
# `swift build` fills `.build/debug` with the real `HapiProtocol`/`HapiClient`
# objects and modules, which this harness links instead of rebuilding them, and
# the run then takes seconds. The "cannot run here" note above is about a Mac
# with Command Line Tools only, not about CI. It stays a separate step from the
# fixture harness so a hang names the harness it hung in.
#
# Exit 0 = every assertion holds. Exit 1 = one line per disagreement (or the
# harness did not compile / the package did not build).
#
# Run: bash ios/scripts/session-list-job-states.sh
set -uo pipefail

readonly HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly IOS="$(cd "$HERE/.." && pwd)"
readonly PKG="$IOS/Packages/HapiKit"
readonly MODEL="$IOS/Hapi/Features/Sessions/SessionListModel.swift"
# `swift build --show-bin-path` rather than the literal `.build/debug`: that symlink is a
# convenience of a build this machine performed, and it is absent after `swift test` has built
# the *test* product in the same checkout — which is exactly what CI does before this script
# runs, so the first CI run failed here with "no built modules" while it passed locally
# (2026-12-12).
readonly BUILD_DIR="$(swift build --package-path "$PKG" --show-bin-path 2>/dev/null || printf '%s' "$PKG/.build/debug")"

if [ ! -f "$MODEL" ]; then
    printf 'FAIL  session-list-job-states  the model is missing: %s\n' "$MODEL"
    exit 1
fi

# The real modules (and their objects) come from the package build, so the
# harness runs against exactly what the app links.
if ! swift build --package-path "$PKG" >/dev/null; then
    printf 'FAIL  session-list-job-states  swift build --package-path %s failed\n' "$PKG"
    exit 1
fi

MODULES="$BUILD_DIR/Modules"
OBJECTS=()
for target in HapiProtocol HapiClient; do
    while IFS= read -r object; do
        OBJECTS+=("$object")
    done < <(find "$BUILD_DIR/$target.build" -name '*.o' -print 2>/dev/null | LC_ALL=C sort)
done
if [ "${#OBJECTS[@]}" -eq 0 ] || [ ! -d "$MODULES" ]; then
    printf 'FAIL  session-list-job-states  no built modules under %s\n' "$BUILD_DIR"
    exit 1
fi

BUILD="$(mktemp -d "${TMPDIR:-/tmp}/hapi-session-list-job-states.XXXXXX")"
cleanup() { rm -rf "$BUILD"; }
trap cleanup EXIT

if ! swiftc \
    -I "$MODULES" \
    -o "$BUILD/harness" \
    "$HERE/session-list-job-states-main.swift" \
    "$MODEL" \
    "${OBJECTS[@]}"; then
    printf 'FAIL  session-list-job-states  the harness did not compile\n'
    exit 1
fi

"$BUILD/harness"
