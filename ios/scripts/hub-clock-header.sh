#!/usr/bin/env bash
#
# hub-clock-header.sh — run the iOS hub-clock harness on this machine.
#
# The session list read is conditional: the hub answers `304`s, and a `304` has
# no body — so the clock the rows' job verdicts are aged on rides the
# `X-Hapi-Server-Time` header, on the `200` **and** the `304` (hub v29.265+).
# Before this round the hub sent it and no client read it: every verdict the list
# showed was aged from the `serverTime` of the last full body, which a polling
# client on a quiet hub may not have seen for minutes.
#
# `swift test` cannot run on a Mac whose toolchain is Command Line Tools only (no
# `swift-testing` module, and `xcodebuild` is blocked on an unaccepted Xcode
# licence), so the *real* `SessionListStore` is compiled above the real
# `HapiClient` module with `swiftc` and driven through `refresh()`. Only the HTTP
# transport is scripted; there is no hub, no network and no disk snapshot.
#
# CI: yes — `.github/workflows/ios.yml`, job `package-tests` (runner `xcode-27`,
# after `swift test`, as its own serial step with `timeout-minutes: 10`). It runs
# there because it needs nothing a runner lacks: `swift build` fills
# `.build/debug` with the real `HapiProtocol`/`HapiClient` objects and modules,
# which this harness links instead of rebuilding. The "cannot run here" note
# above is about a Mac with Command Line Tools only, not about CI.
#
# Exit 0 = every assertion holds. Exit 1 = one line per disagreement (or the
# harness did not compile / the package did not build).
#
# Run: bash ios/scripts/hub-clock-header.sh
set -uo pipefail

readonly HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly IOS="$(cd "$HERE/.." && pwd)"
readonly PKG="$IOS/Packages/HapiKit"
# `swift build --show-bin-path` rather than the literal `.build/debug`: that symlink is a
# convenience of a build this machine performed, and it is absent after `swift test` has built
# the *test* product in the same checkout — which is exactly what CI does before this script
# runs, so the first CI run failed here with "no built modules" while it passed locally
# (2026-12-12).
readonly BUILD_DIR="$(swift build --package-path "$PKG" --show-bin-path 2>/dev/null || printf '%s' "$PKG/.build/debug")"

# The real modules (and their objects) come from the package build, so the
# harness runs against exactly what the app links.
if ! swift build --package-path "$PKG" >/dev/null; then
    printf 'FAIL  hub-clock-header  swift build --package-path %s failed\n' "$PKG"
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
    printf 'FAIL  hub-clock-header  no built modules under %s\n' "$BUILD_DIR"
    exit 1
fi

BUILD="$(mktemp -d "${TMPDIR:-/tmp}/hapi-hub-clock-header.XXXXXX")"
cleanup() { rm -rf "$BUILD"; }
trap cleanup EXIT

# `-parse-as-library`: the harness is one source file plus the package's objects.
# A lone source file is otherwise compiled in script mode (top-level code, no
# `@main`), which is not what a module with an entry point is.
if ! swiftc \
    -parse-as-library \
    -I "$MODULES" \
    -o "$BUILD/harness" \
    "$HERE/hub-clock-header-main.swift" \
    "${OBJECTS[@]}"; then
    printf 'FAIL  hub-clock-header  the harness did not compile\n'
    exit 1
fi

"$BUILD/harness"
