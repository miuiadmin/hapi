#!/usr/bin/env bash
#
# acceptance-restart.test.sh — the self-test for `acceptance-restart.sh`.
#
# The acceptance run is what says a build is good, so it is the one script that must not be able to say "green"
# about a build that is not: a step that cannot fail, a plan check that passes on the wrong body, or a `--dry-run`
# that starts a run are all found here, offline, with a fake `curl` on PATH (2026-12-11 audit, C).
#
# The stub answers from a fixture directory, one file per (method, path), slugged `METHOD_path_with_underscores`:
# `<slug>.code` + `<slug>.body`, or `<slug>.queue` — a list of body files, one consumed per call (that is how "the
# run of the moment before / after" and the restart poll are expressed; the last entry is not consumed, so a
# repeated call keeps answering). Every call it serves is appended to a `calls` file, so a scenario can also assert
# what was *not* sent — that a refused option never reaches the hub.
#
# Run: bash deploy/scripts/acceptance-restart.test.sh        (exit 0 = every scenario held)
set -uo pipefail

readonly HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
readonly SCRIPT="$HERE/acceptance-restart.sh"

failures=0
pass() { printf '  ok   %s\n' "$1"; }
fail() { printf '  FAIL %s\n' "$1"; failures=$((failures + 1)); }

# ---- the stub ---------------------------------------------------------------------------------------------------

make_stub() {
    STUB_DIR="$(mktemp -d "${TMPDIR:-/tmp}/acceptance-stub.XXXXXX")"
    cat > "$STUB_DIR/curl" <<'STUB'
#!/usr/bin/env bash
# A curl that answers from files: `$FAKE_ROOT/<slug>.code` + `.body`, or `.queue` (a list of body files, the first
# consumed per call, the last one kept so a repeated call keeps answering). Every call is recorded.
set -uo pipefail
root="${FAKE_ROOT:?}"
out=""
url=""
method="GET"
while [ $# -gt 0 ]; do
    case "$1" in
        -o) out="$2"; shift 2 ;;
        -w) shift 2 ;;
        -X) method="$2"; shift 2 ;;
        -H) case "${2:-}" in Authorization:*) printf 'auth %s\n' "${2#Authorization: Bearer }" >> "${FAKE_STATE:?}/calls" ;; esac; shift 2 ;;
        --max-time | --data-binary) shift 2 ;;
        -*) shift ;;
        *) url="$1"; shift ;;
    esac
done
path="/${url#*://*/}"
printf '%s %s\n' "$method" "$path" >> "${FAKE_STATE:?}/calls"

slug="$(printf '%s%s' "$method" "$path" | tr '/' '_' | tr -d '?&=')"
body_file="$root/$slug.body"
if [ -f "$root/$slug.queue" ]; then
    body_file="$(head -n 1 "$root/$slug.queue")"
    lines="$(wc -l < "$root/$slug.queue" | tr -d ' ')"
    if [ "${lines:-0}" -gt 1 ]; then
        tail -n +2 "$root/$slug.queue" > "$root/$slug.queue.tmp" && mv "$root/$slug.queue.tmp" "$root/$slug.queue"
    fi
fi
code="404"
[ -f "$root/$slug.code" ] && code="$(cat "$root/$slug.code")"
if [ -n "$out" ]; then
    if [ -f "$body_file" ]; then cp "$body_file" "$out"; else : > "$out"; fi
else
    [ -f "$body_file" ] && cat "$body_file"
fi
printf '%s' "$code"
STUB
    chmod +x "$STUB_DIR/curl"
}

# ---- fixtures ---------------------------------------------------------------------------------------------------

new_case() {
    FIX="$(mktemp -d "${TMPDIR:-/tmp}/acceptance-case.XXXXXX")"
    FAKE_ROOT="$FIX/root"
    FAKE_STATE="$FIX/state"
    CALLS="$FAKE_STATE/calls"
    mkdir -p "$FAKE_ROOT" "$FAKE_STATE"
    : > "$CALLS"
    fixture_health
    fixture_page
    fixture_plan
    fixture_current_before_after '{"current":null}' '{"current":null}'
}

fixture() { # slug code body
    printf '%s' "$2" > "$FAKE_ROOT/$1.code"
    printf '%s' "$3" > "$FAKE_ROOT/$1.body"
}

fixture_health() {
    fixture GET_health 200 '{"status":"ok","protocolVersion":1,"version":"v-test-stack"}'
}

fixture_page() {
    fixture GET_ 200 '<html><body><script type="module" src="/assets/app-abc.js"></script></body></html>'
    fixture GET_assets_app-abc.js 200 'const a="status-stack";const b="toast-container";'
}

fixture_plan() {
    fixture POST_api_maintenance_sessions_restart-all 200 '{"plan":{"candidates":[],"decisions":[{"sessionId":"a"},{"sessionId":"b"}],"counts":{"total":2,"queued":1,"skipped":1,"staleJobs":0},"truncated":false},"counts":{"total":2,"queued":1,"skipped":1,"byReason":{},"staleJobs":0}}'
}

# `GET /maintenance/sessions/restart-all` answers "the run of the moment": one answer per call, in order.
fixture_current_before_after() { # before-json after-json
    printf '%s' "$1" > "$FAKE_ROOT/current-before.json"
    printf '%s' "$2" > "$FAKE_ROOT/current-after.json"
    printf '%s\n%s\n' "$FAKE_ROOT/current-before.json" "$FAKE_ROOT/current-after.json" \
        > "$FAKE_ROOT/GET_api_maintenance_sessions_restart-all.queue"
    printf '200' > "$FAKE_ROOT/GET_api_maintenance_sessions_restart-all.code"
}

fixture_current_body() { # one answer, for every call
    printf '%s' "$1" > "$FAKE_ROOT/current-only.json"
    printf '%s\n' "$FAKE_ROOT/current-only.json" > "$FAKE_ROOT/GET_api_maintenance_sessions_restart-all.queue"
    printf '200' > "$FAKE_ROOT/GET_api_maintenance_sessions_restart-all.code"
}

# The full answer a current hub gives: `primary` is the row to draw, `primaryState` is
# what it means (this one's heartbeat is ancient, so the row is a record, not work).
fixture_jobs() {
    fixture GET_api_sessions_s1_jobs 200 '{"jobs":[{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1}],"primary":{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1},"primaryState":"stale","serverTime":1700000000000}'
}

# A hub that grew `jobs` but not the state that says what `primary` means.
fixture_jobs_without_state() {
    fixture GET_api_sessions_s1_jobs 200 '{"jobs":[{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1}],"primary":{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1},"serverTime":1700000000000}'
}

# A hub that carries the verdict but not the clock it was measured on: `primaryState`
# is an answer about an age, and the client needs the hub's `serverTime` to age the row.
fixture_jobs_without_server_time() {
    fixture GET_api_sessions_s1_jobs 200 '{"jobs":[{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1}],"primary":{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1},"primaryState":"stale"}'
}

# The field, with a value no client knows: a build half-way through the vocabulary.
fixture_jobs_with_bad_state() {
    fixture GET_api_sessions_s1_jobs 200 '{"jobs":[{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1}],"primary":{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1},"primaryState":"probably-fine","serverTime":1700000000000}'
}

fixture_restart_ok() {
    fixture POST_api_sessions_s1_restart 200 '{"ok":true,"outcome":"restarted","ms":1200,"beforeHostPid":100,"afterHostPid":200}'
    fixture GET_api_sessions_s1 200 '{"session":{"id":"s1","active":true}}'
}

# ---- running ----------------------------------------------------------------------------------------------------

run_script() { # extra args... -> sets OUTPUT and RC
    OUTPUT="$(FAKE_ROOT="$FAKE_ROOT" FAKE_STATE="$FAKE_STATE" PATH="$STUB_DIR:$PATH" \
        bash "$SCRIPT" --url http://hub.test "$@" 2>&1)"
    RC=$?
}

run_script_stdin() { # text extra args... -> same as run_script, with the text on stdin
    local text="$1"
    shift
    OUTPUT="$(printf '%s' "$text" | FAKE_ROOT="$FAKE_ROOT" FAKE_STATE="$FAKE_STATE" PATH="$STUB_DIR:$PATH" \
        bash "$SCRIPT" --url http://hub.test "$@" 2>&1)"
    RC=$?
}

expect_in_output() { # needle label
    # A `case` and not `printf ... | grep -q`: with `pipefail`, a grep that matched and left early can fail the
    # pipeline on the producer's SIGPIPE, which made this suite pass or fail on timing.
    case "$OUTPUT" in
        *"$1"*)
            pass "$2"
            ;;
        *)
            fail "$2 (missing: $1)"
            printf '%s\n' "$OUTPUT" | sed 's/^/       | /'
            ;;
    esac
}

expect_rc() {
    if [ "$RC" = "$1" ]; then pass "exit $1"; else fail "exit $RC, expected $1"; printf '%s\n' "$OUTPUT" | sed 's/^/       | /'; fi
}

expect_no_calls() { # label
    if [ -s "$CALLS" ]; then
        fail "$1 (the hub was called: $(tr '\n' ';' < "$CALLS"))"
    else
        pass "$1"
    fi
}

make_stub

# ---- scenarios --------------------------------------------------------------------------------------------------

echo "scenario: a build that holds — every step PASS, exit 0"
new_case
fixture_jobs
fixture_restart_ok
run_script --token t --expect-version v-test-stack --session s1 --restart-session s1
expect_rc 0
expect_in_output "PASS  health" "health passes"
expect_in_output "PASS  page" "the served bundle is this build"
expect_in_output "PASS  plan-dry-run" "the plan adds up"
expect_in_output "PASS  dry-run-starts" "a dry run started nothing"
expect_in_output "PASS  session-jobs" "the meters answer"
expect_in_output "PASS  restart-session" "one session restarted and came back"
expect_in_output "RESULT pass=6 fail=0 skip=0" "the summary counts 6 passes"
# The dry run is a POST; the only other write is the single restart that was asked for by name.
if [ "$(grep -c 'POST /api/maintenance/sessions/restart-all' "$CALLS")" = "1" ] \
    && [ "$(grep -c 'POST /api/sessions/s1/restart' "$CALLS")" = "1" ]; then
    pass "one dry run, one named restart, no other write"
else
    fail "unexpected writes: $(tr '\n' ';' < "$CALLS")"
fi

echo "scenario: the token comes out of a settings file, not out of argv"
new_case
fixture_jobs
fixture_restart_ok
printf '%s' '{"cliApiToken":"from-settings","other":1}' > "$FIX/settings.json"
run_script --token-file "$FIX/settings.json#cliApiToken" --expect-version v-test-stack --session s1
expect_rc 0
# The bearer that reached the hub is the key's value, not the file.
if [ "$(grep '^auth ' "$CALLS" | head -1)" = "auth from-settings" ]; then
    pass "the key's value became the bearer"
else
    fail "the bearer was $(grep '^auth ' "$CALLS" | head -1)"
fi

echo "scenario: a settings file handed over as a whole is refused, not sent"
new_case
printf '%s' '{"cliApiToken":"from-settings"}' > "$FIX/settings.json"
run_script --token-file "$FIX/settings.json" --expect-version v-test-stack
expect_rc 2
expect_in_output "#cliApiToken" "the refusal says how to name the key"
expect_no_calls "nothing was sent"

echo "scenario: a bearer larger than a bearer is refused"
new_case
python3 -c 'import sys; sys.stdout.write("x" * 9000)' > "$FIX/huge"
run_script --token-file "$FIX/huge" --expect-version v-test-stack
expect_rc 2
expect_in_output "not a token" "the refusal says what it thinks that file is"
expect_no_calls "nothing was sent"

echo "scenario: the access token is exchanged for a JWT before /api is asked anything"
new_case
fixture_jobs
fixture_restart_ok
fixture POST_api_auth 200 '{"token":"jwt-from-hub"}'
run_script --token-file "$FIX/settings.json#cliApiToken" --expect-version v-test-stack --session s1
printf '%s' '{"cliApiToken":"access-token"}' > "$FIX/settings.json"
run_script --token-file "$FIX/settings.json#cliApiToken" --expect-version v-test-stack --session s1
expect_rc 0
if [ "$(grep -c '^POST /api/auth$' "$CALLS")" = "1" ]; then
    pass "one exchange"
else
    fail "the exchange ran $(grep -c '^POST /api/auth$' "$CALLS") times"
fi
if [ "$(grep '^auth ' "$CALLS" | sort -u | tr '\n' ' ')" = "auth jwt-from-hub " ]; then
    pass "every /api call carried the JWT, not the access token"
else
    fail "the bearers were: $(grep '^auth ' "$CALLS" | sort -u | tr '\n' ' ')"
fi

echo "scenario: the token can come from stdin, so no argv carries it"
new_case
fixture_jobs
fixture_restart_ok
run_script_stdin 'from-stdin' --token-stdin --expect-version v-test-stack --session s1
expect_rc 0
if [ "$(grep '^auth ' "$CALLS" | head -1)" = "auth from-stdin" ]; then
    pass "stdin became the bearer"
else
    fail "the bearer was $(grep '^auth ' "$CALLS" | head -1)"
fi

echo "scenario: a hub that carries half the field — jobs, but no primaryState"
new_case
fixture_jobs_without_state
run_script --token t --no-web --session s1
expect_rc 1
# A hub that answers `jobs` alone leaves every client deciding for itself whether a
# running row is work or a leftover — which is the whole bug. Not a PASS, not a SKIP.
expect_in_output "FAIL  session-jobs" "a missing primaryState fails the step"
expect_in_output "no primaryState" "the reason names the missing field"
expect_in_output "RESULT pass=3 fail=1 skip=2" "one failure, and the steps after it were not guessed"

echo "scenario: primaryState with a value no client knows"
new_case
fixture_jobs_with_bad_state
run_script --token t --no-web --session s1
expect_rc 1
expect_in_output "FAIL  session-jobs" "an unknown primaryState fails the step"
expect_in_output "probably-fine" "the reason prints the value it read"

echo "scenario: a body whose primaryState contradicts its primary row"
new_case
fixture GET_api_sessions_s1_jobs 200 '{"jobs":[],"primary":{"key":"import","label":"Import","status":"running","heartbeatAt":1,"startedAt":1,"updatedAt":1},"primaryState":"none","serverTime":1700000000000}'
run_script --token t --no-web --session s1
expect_rc 1
expect_in_output "FAIL  session-jobs" "a self-contradicting answer fails the step"
expect_in_output "primaryState is 'none'" "the reason says which side it does not believe"

echo "scenario: a body that carries the verdict but not the clock it was measured on"
new_case
fixture_jobs_without_server_time
run_script --token t --no-web --session s1
expect_rc 1
# `primaryState` is a verdict about an age, and that age is the hub's to measure. Without
# `serverTime` every client ages the same row against its own clock — a laptop minutes off
# reaches a different verdict from the body it is reading, which is the drift this field
# removes. Absent is a FAIL, not a SKIP (2026-12-11 audit, C).
expect_in_output "FAIL  session-jobs" "a missing serverTime fails the step"
expect_in_output "no serverTime" "the reason names the missing clock"
expect_in_output "RESULT pass=3 fail=1 skip=2" "one failure, and the steps after it were not guessed"

echo "scenario: the build is not the one that was asked for"
new_case
run_script --token t --expect-version v-other
expect_rc 1
expect_in_output "FAIL  health" "a version mismatch fails"
expect_in_output "RESULT pass=3 fail=1 skip=2" "one failure, and nothing after it was guessed"

echo "scenario: the plan's counts do not add up"
new_case
fixture POST_api_maintenance_sessions_restart-all 200 '{"plan":{"decisions":[],"counts":{}},"counts":{"total":9,"queued":1,"skipped":1,"staleJobs":0}}'
run_script --token t --no-web
expect_rc 1
expect_in_output "FAIL  plan-dry-run" "inconsistent counts fail"
expect_in_output "do not add up" "the reason names the numbers"

echo "scenario: the plan does not say what it would do"
new_case
fixture POST_api_maintenance_sessions_restart-all 200 '{"plan":{"decisions":[{"sessionId":"a"}],"counts":{}},"counts":{"total":1,"queued":1,"skipped":0}}'
run_script --token t --no-web
expect_rc 1
expect_in_output "FAIL  plan-dry-run" "a plan the page cannot read fails"
expect_in_output "staleJobs is missing" "the reason names the missing count"

echo "scenario: a 'dry run' that started a run"
new_case
fixture_current_before_after '{"current":null}' '{"current":{"runId":"run-1","state":"running"}}'
run_script --token t --no-web
expect_rc 1
expect_in_output "FAIL  dry-run-starts" "a run that appeared fails the step"
expect_in_output "started run run-1" "the reason names the run"

echo "scenario: a run of the moment was already going"
new_case
fixture_current_body '{"current":{"runId":"run-9","state":"running"}}'
run_script --token t --no-web
expect_rc 0
expect_in_output "SKIP  dry-run-starts" "an unattributable dry run is a skip, not a pass"
expect_in_output "already on its way" "the reason says why"

echo "scenario: a restart of many is refused before anything is sent"
new_case
run_script --token t --restart-all
expect_rc 2
expect_in_output "a restart of many is not something this script does" "the option is refused, not ignored"
expect_no_calls "nothing reached the hub"

echo "scenario: a dry run and a restart of one session at once is refused"
new_case
run_script --token t --dry-run --restart-session s1
expect_rc 2
expect_no_calls "nothing reached the hub"

echo "scenario: the one restart the hub would not do"
new_case
fixture POST_api_sessions_s1_restart 409 '{"ok":false,"code":"session_busy","error":"a turn is in the air"}'
run_script --token t --no-web --restart-session s1
expect_rc 1
expect_in_output "FAIL  restart-session" "a refused restart fails"
expect_in_output "session_busy" "the hub's own reason is printed"
if [ "$(grep -c 'POST /api/sessions/s1/restart' "$CALLS")" = "1" ]; then
    pass "the restart was asked for once"
else
    fail "the restart was retried: $(tr '\n' ';' < "$CALLS")"
fi

echo "scenario: a restart that closes the session without opening it again"
new_case
fixture POST_api_sessions_s1_restart 200 '{"ok":false,"outcome":"skipped","ms":40,"beforeHostPid":100,"afterHostPid":100}'
run_script --token t --no-web --restart-session s1
expect_rc 1
expect_in_output "FAIL  restart-session" "an outcome that is not 'restarted' fails"

echo "scenario: without a token the read-only steps skip rather than guess"
new_case
run_script
expect_rc 0
expect_in_output "PASS  health" "health needs no token"
expect_in_output "SKIP  plan-dry-run" "the plan step says what it is missing"
expect_in_output "SKIP  restart-session" "so does the restart"
expect_in_output "RESULT pass=2 fail=0 skip=4" "two public steps, four skips"
if grep -q '/api/' "$CALLS"; then
    fail "/api was called without a token: $(tr '\n' ';' < "$CALLS")"
else
    pass "no /api call without a token"
fi

echo "scenario: /health answers something that is not JSON"
new_case
fixture GET_health 200 'oops, a proxy'
run_script --no-web
expect_rc 1
expect_in_output "FAIL  health" "a body that is not JSON fails the step"

echo "scenario: the hub does not answer at all"
new_case
cat > "$STUB_DIR/curl" <<'STUB'
#!/usr/bin/env bash
echo "curl: (7) Failed to connect" >&2
exit 7
STUB
chmod +x "$STUB_DIR/curl"
run_script --no-web
expect_rc 1
expect_in_output "no answer" "a transport failure says so"
make_stub

echo "scenario: two green runs in a row"
new_case
fixture_jobs
fixture_restart_ok
run_script --token t --session s1 --restart-session s1
first_rc=$RC
: > "$CALLS"
fixture_current_body '{"current":null}'
fixture_jobs
fixture_restart_ok
run_script --token t --session s1 --restart-session s1
if [ "$first_rc" = "0" ] && [ "$RC" = "0" ]; then
    pass "re-runnable: green twice"
else
    fail "re-runnable: first=$first_rc second=$RC"
    printf '%s\n' "$OUTPUT" | sed 's/^/       | /'
fi

if [ -n "${ACCEPTANCE_NO_RECURSE:-}" ]; then
    echo "scenario: --self-test runs this file (skipped: already inside it)"
else
    echo "scenario: --self-test runs this file"
    if ACCEPTANCE_NO_RECURSE=1 bash "$SCRIPT" --self-test > /dev/null 2>&1; then
        pass "--self-test exits 0"
    else
        fail "--self-test did not exit 0"
    fi
fi

echo
if [ "$failures" -gt 0 ]; then
    printf 'SELF TEST FAILED: %s assertion(s)\n' "$failures"
    exit 1
fi
printf 'SELF TEST PASSED\n'
exit 0
