#!/usr/bin/env bash
#
# acceptance-restart.sh — the acceptance run for the session-restart work, as a script instead of a memory.
#
# Every round of `restart-guard` was accepted the same way: a one-off python file in `~/hapi-work`, rewritten for
# each build, printing numbers nobody could compare with last time's (2026-12-11 audit, C). What has to hold is the
# same each time, and it is written down here:
#
#   health             the build answers, and it is the build you think it is
#   page               the page served with it carries the one status column (and the toasts inside it)
#   plan-dry-run       the batch plan is answerable, its counts add up, and it says what it would do
#   dry-run-starts     a dry run starts nothing — the run of the moment is the one it was before
#   session-jobs       one session's job meters answer in the shape the page reads — `jobs` a list,
#                      `primaryState` one of live|stale|none, and `serverTime` a number (only with --session)
#   restart-session    one session can actually be restarted, and comes back (only with --restart-session)
#
# Read-only, except for the one step that was asked for: `POST /sessions/:id/restart` for the session named with
# `--restart-session`. The default run writes nothing at all (`--dry-run` states that promise); a restart of *many*
# is a `dryRun` and nothing else — this script has no way to start one, and says so rather than accepting an option
# it would go on to ignore.
#
# Every step prints PASS / FAIL / SKIP, and any FAIL is a non-zero exit — so "green" is a fact about the build, not
# about who read the screen. Run it twice in a row; a step that only passes once is a step that passes by accident.
#
# Usage:     bash deploy/scripts/acceptance-restart.sh --url https://berry.ucyy.cn --token-file /root/.hapi/settings.json#cliApiToken --session d1136dbe
# Self test: bash deploy/scripts/acceptance-restart.test.sh      (or: this script --self-test)
#
set -uo pipefail

readonly HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

EXPECT_VERSION=""
SESSION=""
RESTART_SESSION=""
DRY_RUN=0
CHECK_WEB=1
URL="${HAPI_ACCEPTANCE_URL:-https://berry.ucyy.cn}"
TOKEN="${HAPI_ACCEPTANCE_TOKEN:-}"
TIMEOUT="${HAPI_ACCEPTANCE_TIMEOUT:-20}"
RESTART_WAIT="${HAPI_ACCEPTANCE_RESTART_WAIT:-60}"
MAX_PLAN_MS=0

passes=0
failures=0
skips=0

pass() { passes=$((passes + 1)); printf 'PASS  %-18s %s\n' "$1" "${2:-}"; }
fail() { failures=$((failures + 1)); printf 'FAIL  %-18s %s\n' "$1" "${2:-}"; }
skip() { skips=$((skips + 1)); printf 'SKIP  %-18s %s\n' "$1" "${2:-}"; }

usage() {
    cat <<'USAGE'
usage: acceptance-restart.sh [options]

  --url URL              hub base URL (default $HAPI_ACCEPTANCE_URL, else https://berry.ucyy.cn)
  --token TOKEN          bearer token for /api (default $HAPI_ACCEPTANCE_TOKEN); without it the /api steps SKIP
  --token-file FILE     read that token from a file (trailing newline ignored)
  --token-file F#KEY     read F as JSON and take KEY out of it: `--token-file /root/.hapi/settings.json#cliApiToken`
  --token-stdin          read the token from stdin — neither form puts a token in `ps` or in shell history
  --expect-version TAG   /health.version must be exactly TAG
  --session ID           also check one existing session's job meters (read only)
  --restart-session ID   restart exactly that one session — the only write this script can do
  --dry-run              nothing is written: the plan only. This is also the default run, and the only
                         batch mode there is — a restart of many is never started from here
  --no-web               skip the page / bundle check
  --timeout SEC          per-request timeout (default 20)
  --restart-wait SEC     how long a restarted session has to come back (default 60)
  --max-plan-ms MS       fail when the dry-run plan takes longer than this (default 0 = no limit)
  --self-test            run acceptance-restart.test.sh (a fake curl; touches nothing)
  -h | --help            this text

Exit: 0 every step PASS (SKIP allowed) · 1 at least one FAIL · 2 usage.
USAGE
}

usage_error() {
    printf 'acceptance-restart: %s\n\n' "$1" >&2
    usage >&2
    exit 2
}

while [ $# -gt 0 ]; do
    case "$1" in
        --url) URL="${2:-}"; shift 2 ;;
        --url=*) URL="${1#--url=}"; shift ;;
        --token) TOKEN="${2:-}"; shift 2 ;;
        --token=*) TOKEN="${1#--token=}"; shift ;;
        --token-file) TOKEN_FILE="${2:?--token-file needs a path}"; shift 2 ;;
        --token-file=*) TOKEN_FILE="${1#--token-file=}"; shift ;;
        --token-stdin) TOKEN_STDIN=1; shift ;;
        --expect-version) EXPECT_VERSION="${2:-}"; shift 2 ;;
        --expect-version=*) EXPECT_VERSION="${1#--expect-version=}"; shift ;;
        --session) SESSION="${2:-}"; shift 2 ;;
        --session=*) SESSION="${1#--session=}"; shift ;;
        --restart-session) RESTART_SESSION="${2:-}"; shift 2 ;;
        --restart-session=*) RESTART_SESSION="${1#--restart-session=}"; shift ;;
        --dry-run) DRY_RUN=1; shift ;;
        --no-web) CHECK_WEB=0; shift ;;
        --timeout) TIMEOUT="${2:-}"; shift 2 ;;
        --restart-wait) RESTART_WAIT="${2:-}"; shift 2 ;;
        --max-plan-ms) MAX_PLAN_MS="${2:-}"; shift 2 ;;
        --self-test) exec bash "$HERE/acceptance-restart.test.sh" ;;
        -h | --help) usage; exit 0 ;;
        # A restart of many is a plan and nothing else. Accepting `--restart-all` "as long as --dry-run is also
        # given" would make the day someone forgets the flag the day this script ends every session on the hub.
        --restart-all | --restart-all=* | --include-busy | --include-busy=*)
            usage_error "a restart of many is not something this script does; use --dry-run for the plan" ;;
        *) usage_error "unknown option: $1" ;;
    esac
done

# A token from a file, or from one key of a JSON file. `--token-file /root/.hapi/settings.json` with no `#KEY` used
# to pass the whole settings file as a bearer: argv's limit was the first thing to say so, on the hub, in a stack
# trace about curl. A bearer is a few hundred bytes; a settings file is not.
token_from_file() { # FILE -> prints the token
    local file="$1" key='' path="$1"
    case "$file" in
        *'#'*) path="${file%%#*}"; key="${file#*#}" ;;
    esac
    [ -r "$path" ] || usage_error "cannot read token file: $path"
    if [ -n "$key" ]; then
        python3 - "$path" "$key" <<'PYTOKEN'
import json, sys
try:
    with open(sys.argv[1], encoding='utf-8') as handle:
        settings = json.load(handle)
except (OSError, ValueError) as error:
    sys.exit(f'acceptance-restart: {sys.argv[1]} is not JSON: {error}')
token = settings.get(sys.argv[2])
if not isinstance(token, str) or not token:
    sys.exit(f'acceptance-restart: {sys.argv[1]} has no {sys.argv[2]}')
print(token)
PYTOKEN
        return
    fi
    if [ "$(head -c 1 "$path" 2>/dev/null)" = "{" ]; then
        usage_error "$path is JSON, not a token; name the key: --token-file $path#cliApiToken"
    fi
    tr -d '\r\n' < "$path"
}

if [ "${TOKEN_STDIN:-0}" = "1" ]; then
    TOKEN="$(tr -d '\r\n')"
fi
if [ -n "${TOKEN_FILE:-}" ]; then
    TOKEN="$(token_from_file "$TOKEN_FILE")" || exit 2
fi
# The hub's /api wants a JWT; the settings file holds the CLI access token. One exchange, exactly as the page does it.
# The body is built from stdin so the access token does not appear in argv either. A hub that answers anything else is
# taken at its word: the token is then used as it is (a JWT handed over directly, or a hub without the exchange).
exchange_token() {
    [ -n "$TOKEN" ] || return 0
    local body code jwt
    body="$(printf '%s' "$TOKEN" | python3 -c 'import json, sys; print(json.dumps({"accessToken": sys.stdin.read()}))')" || return 0
    code="$(curl -sS --max-time "$TIMEOUT" -o "$WORK/auth.json" -w '%{http_code}' -X POST \
        -H 'Content-Type: application/json' --data-binary "$body" "$URL/api/auth" 2>"$WORK/auth.err")" || code="000"
    [ "$code" = "200" ] || return 0
    jwt="$(python3 -c 'import json, sys
try:
    print(json.load(open(sys.argv[1])).get("token") or "")
except Exception:
    print("")' "$WORK/auth.json")"
    [ -n "$jwt" ] && TOKEN="$jwt"
    return 0
}

if [ "${#TOKEN}" -gt 8192 ]; then
    usage_error "the bearer is ${#TOKEN} bytes; that is a settings file, not a token (--token-file FILE#cliApiToken)"
fi

[ -n "$URL" ] || usage_error "--url is empty"
URL="${URL%/}"
if [ "$DRY_RUN" = "1" ] && [ -n "$RESTART_SESSION" ]; then
    # A dry run that also restarts something is two intentions at once; the operator meant one of them.
    usage_error "--dry-run and --restart-session are different runs; ask for one of them"
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/acceptance-restart.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

# ---- plumbing ---------------------------------------------------------------------------------------------------
#
# One curl invocation per request, in one shape: body to a file, status code on stdout, "000" when the request did
# not happen at all (the reason is kept beside the body). `-sS` and `--max-time` so a hub that stopped answering
# cannot hang the acceptance run it is being measured by.
request() { # method path outfile [payload] -> prints the status code
    local method="$1" path="$2" out="$3" payload="${4:-}" url code
    local -a auth
    auth=()
    if [ -n "$TOKEN" ]; then auth=(-H "Authorization: Bearer $TOKEN"); fi
    url="$URL$path"
    if [ "$method" = "GET" ]; then
        code="$(curl -sS --max-time "$TIMEOUT" -o "$out" -w '%{http_code}' \
            "${auth[@]+"${auth[@]}"}" "$url" 2>"$out.err")" || code="000"
    else
        code="$(curl -sS --max-time "$TIMEOUT" -o "$out" -w '%{http_code}' -X "$method" \
            -H 'Content-Type: application/json' "${auth[@]+"${auth[@]}"}" \
            --data-binary "$payload" "$url" 2>"$out.err")" || code="000"
    fi
    [ -n "$code" ] || code="000"
    printf '%s' "$code"
}

exchange_token

# What went wrong, in one line: the transport's own sentence when there was no answer, else the body.
why() { # code bodyfile
    if [ "$1" = "000" ]; then
        printf 'no answer (%s)' "$(tr '\n' ' ' < "$2.err" 2>/dev/null | head -c 200)"
    else
        printf '%s' "$(head -c 300 "$2" 2>/dev/null | tr '\n' ' ')"
    fi
}

# A JSON value out of a response body, by a python expression over `d`. `true` prints as "true" and false / null
# print nothing, so a bare `[ "$(json_eval ...)" = "true" ]` is the whole assertion. Not-JSON exits 3 with the
# reason on stderr, so the caller decides what that means.
json_eval() { # file expression
    python3 - "$1" "$2" <<'PY'
import json, sys
path, expr = sys.argv[1], sys.argv[2]
try:
    with open(path, encoding="utf-8") as handle:
        d = json.load(handle)
except Exception as exc:  # noqa: BLE001 - the reason is the whole message
    print(f"not JSON: {exc}", file=sys.stderr)
    raise SystemExit(3)
try:
    # Expressions are literals in this file, never anything that came off the wire.
    value = eval(expr, {"d": d, "len": len, "sorted": sorted, "str": str})  # noqa: S307
except Exception as exc:  # noqa: BLE001
    print(f"expression failed: {exc}", file=sys.stderr)
    raise SystemExit(4)
if value is True:
    print("true")
elif value is None or value is False:
    print("")
else:
    print(value)
PY
}

now_ms() { python3 -c 'import time; print(int(time.time() * 1000))'; }

needs_token() { [ -n "$TOKEN" ]; }

# ---- steps ------------------------------------------------------------------------------------------------------

step_health() {
    local body="$WORK/health.json" code version protocol
    code="$(request GET /health "$body")"
    if [ "$code" != "200" ]; then
        fail "health" "GET /health answered $code: $(why "$code" "$body")"
        return
    fi
    if [ "$(json_eval "$body" 'd["status"] == "ok"')" != "true" ]; then
        fail "health" "status is not ok: $(why "$code" "$body")"
        return
    fi
    if ! version="$(json_eval "$body" 'd["version"]')"; then
        fail "health" "/health is not the JSON this script knows: $(why "$code" "$body")"
        return
    fi
    protocol="$(json_eval "$body" 'd["protocolVersion"]' 2>/dev/null)"
    if [ -n "$EXPECT_VERSION" ] && [ "$version" != "$EXPECT_VERSION" ]; then
        fail "health" "version is '${version:-null}', expected '$EXPECT_VERSION' — the swap did not land"
        return
    fi
    pass "health" "version=${version:-null} protocol=${protocol:-?}"
}

step_page() {
    local index="$WORK/index.html" asset="$WORK/asset.js" code assetPath lastPath=""
    code="$(request GET / "$index")"
    if [ "$code" != "200" ]; then
        fail "page" "GET / answered $code: $(why "$code" "$index")"
        return
    fi
    # The page and the binary are one file (the web assets are embedded), so a bundle that does not carry these
    # strings is a build that does not carry the change, whatever /health says.
    for assetPath in $(grep -oE '/assets/[A-Za-z0-9_.-]+\.js' "$index" | sort -u | head -8); do
        code="$(request GET "$assetPath" "$asset")"
        [ "$code" = "200" ] || continue
        if grep -q 'status-stack' "$asset" && grep -q 'toast-container' "$asset"; then
            pass "page" "the served bundle carries status-stack + toast-container ($assetPath)"
            return
        fi
        lastPath="$assetPath"
    done
    fail "page" "no served bundle carries both status-stack and toast-container${lastPath:+ (last read: $lastPath)} — the page is an older build"
}

# The run of the moment, as the page asks for it on open. Prints "<code> <runId or empty>".
read_current() { # outfile
    local body="$1" code run
    code="$(request GET /api/maintenance/sessions/restart-all "$body")"
    run="$(json_eval "$body" 'None if d.get("current") is None else (d["current"].get("runId") or "?")' 2>/dev/null)"
    printf '%s %s' "$code" "$run"
}

step_plan_dry_run() {
    local before="$WORK/current-before.json" after="$WORK/current-after.json" body="$WORK/plan.json"
    local code total queued skipped stale started elapsed_ms beforeRun afterRun
    local -a head

    if ! needs_token; then
        skip "plan-dry-run" "no --token: the /api steps are read-only and need one"
        skip "dry-run-starts" "no --token"
        return
    fi

    # Read the run of the moment *before* asking, so "a dry run started nothing" is about this dry run.
    read -r -a head <<< "$(read_current "$before")"
    if [ "${head[0]:-000}" != "200" ]; then
        fail "plan-dry-run" "GET /maintenance/sessions/restart-all answered ${head[0]:-000}: $(why "${head[0]:-000}" "$before")"
        return
    fi
    beforeRun="${head[1]:-}"

    started="$(now_ms)"
    code="$(request POST /api/maintenance/sessions/restart-all "$body" '{"dryRun":true}')"
    elapsed_ms=$(( $(now_ms) - started ))

    if [ "$code" != "200" ]; then
        fail "plan-dry-run" "POST /maintenance/sessions/restart-all {dryRun:true} answered $code: $(why "$code" "$body")"
        return
    fi
    if ! total="$(json_eval "$body" 'd["counts"]["total"]')"; then
        fail "plan-dry-run" "the answer is not a plan: $(why "$code" "$body")"
        return
    fi
    queued="$(json_eval "$body" 'd["counts"]["queued"]' 2>/dev/null)"
    skipped="$(json_eval "$body" 'd["counts"]["skipped"]' 2>/dev/null)"
    stale="$(json_eval "$body" 'd["counts"]["staleJobs"]' 2>/dev/null)"
    if [ "$total" != "$(( ${queued:-0} + ${skipped:-0} ))" ]; then
        fail "plan-dry-run" "counts do not add up: total=$total queued=${queued:-?} skipped=${skipped:-?}"
        return
    fi
    if [ -z "$stale" ]; then
        fail "plan-dry-run" "counts.staleJobs is missing — the page cannot name the meters it should clear"
        return
    fi
    if [ "$(json_eval "$body" 'len(d["plan"]["decisions"]) == d["counts"]["total"]' 2>/dev/null)" != "true" ]; then
        fail "plan-dry-run" "plan.decisions does not cover every session the counts name"
        return
    fi
    if [ "$MAX_PLAN_MS" != "0" ] && [ "$elapsed_ms" -gt "$MAX_PLAN_MS" ]; then
        fail "plan-dry-run" "the plan took ${elapsed_ms}ms, over the ${MAX_PLAN_MS}ms allowed (total=$total queued=$queued skipped=$skipped)"
        return
    fi
    pass "plan-dry-run" "total=$total queued=$queued skipped=$skipped staleJobs=$stale in ${elapsed_ms}ms"

    if [ -n "$beforeRun" ]; then
        skip "dry-run-starts" "a run ($beforeRun) was already on its way; this dry run cannot be judged"
        return
    fi
    read -r -a head <<< "$(read_current "$after")"
    if [ "${head[0]:-000}" != "200" ]; then
        fail "dry-run-starts" "GET /maintenance/sessions/restart-all answered ${head[0]:-000}: $(why "${head[0]:-000}" "$after")"
        return
    fi
    afterRun="${head[1]:-}"
    if [ -n "$afterRun" ]; then
        fail "dry-run-starts" "a dry run started run $afterRun — a plan must start nothing"
        return
    fi
    pass "dry-run-starts" "nothing is on its way after a dry run"
}

step_session_jobs() {
    local body="$WORK/jobs.json" code count running state
    if [ -z "$SESSION" ]; then
        skip "session-jobs" "no --session"
        return
    fi
    if ! needs_token; then
        skip "session-jobs" "no --token"
        return
    fi
    code="$(request GET "/api/sessions/$SESSION/jobs" "$body")"
    if [ "$code" != "200" ]; then
        fail "session-jobs" "GET /sessions/$SESSION/jobs answered $code: $(why "$code" "$body")"
        return
    fi
    if [ "$(json_eval "$body" 'isinstance(d.get("jobs"), list)' 2>/dev/null)" != "true" ]; then
        fail "session-jobs" "the answer carries no jobs list: $(why "$code" "$body")"
        return
    fi
    # `primaryState` is the field that answers the question the page asks: is this
    # session busy, or is `primary` a record whose supervisor stopped reporting? A
    # hub that carries `jobs` and not this one leaves every client computing
    # liveness itself — which is how the same meter read as work on one client and
    # as a leftover on another. Absent or out of vocabulary is a FAIL, not a skip.
    state="$(json_eval "$body" 'd.get("primaryState", "<missing>")' 2>/dev/null)"
    case "$state" in
        live | stale | none) ;;
        "<missing>" | "")
            fail "session-jobs" "the answer carries no primaryState (jobs + primary only) — this hub cannot say whether the meter is live work or a leftover: $(why "$code" "$body")"
            return
            ;;
        *)
            fail "session-jobs" "primaryState is '${state}', not one of live|stale|none: $(why "$code" "$body")"
            return
            ;;
    esac
    # The two must agree: `none` is "no running row at all", so a row in `primary`
    # beside it is a body that contradicts itself.
    if [ "$state" = "none" ] \
        && [ "$(json_eval "$body" 'd.get("primary") is None' 2>/dev/null)" != "true" ]; then
        fail "session-jobs" "primaryState is 'none' but primary names a row: $(why "$code" "$body")"
        return
    fi
    # `serverTime` is the clock the age behind `primaryState` was measured on. A hub
    # that omits it leaves every client aging heartbeats against its own clock — a
    # laptop minutes off then reads a different verdict from the same row. Weak on
    # purpose: a number is the whole contract here; the window is not recomputed.
    if [ "$(json_eval "$body" 'isinstance(d.get("serverTime"), (int, float)) and not isinstance(d.get("serverTime"), bool)' 2>/dev/null)" != "true" ]; then
        fail "session-jobs" "the answer carries no serverTime (a hub clock in ms) — clients would age heartbeats against their own clocks: $(why "$code" "$body")"
        return
    fi
    count="$(json_eval "$body" 'len(d["jobs"])' 2>/dev/null)"
    running="$(json_eval "$body" 'sum(1 for j in d["jobs"] if j.get("status") == "running")' 2>/dev/null)"
    pass "session-jobs" "$count meter(s), ${running:-0} running, primaryState=$state"
}

step_restart_session() {
    local body="$WORK/restart.json" detail="$WORK/session.json"
    local code outcome before after waited=0
    if [ -z "$RESTART_SESSION" ]; then
        skip "restart-session" "no --restart-session"
        return
    fi
    if ! needs_token; then
        skip "restart-session" "no --token"
        return
    fi
    code="$(request POST "/api/sessions/$RESTART_SESSION/restart" "$body" '{}')"
    if [ "$code" != "200" ]; then
        # 409 is the hub's answer for "not this one, and here is why" (a live meter, a turn in the air, a build
        # that changed under the run). It is a FAIL here: the step was asked for by name and did not happen.
        fail "restart-session" "POST /sessions/$RESTART_SESSION/restart answered $code: $(why "$code" "$body")"
        return
    fi
    outcome="$(json_eval "$body" 'd.get("outcome")' 2>/dev/null)"
    if [ "$outcome" != "restarted" ]; then
        fail "restart-session" "the hub did not restart it: outcome=${outcome:-?} $(why "$code" "$body")"
        return
    fi
    before="$(json_eval "$body" 'd.get("beforeHostPid")' 2>/dev/null)"
    after="$(json_eval "$body" 'd.get("afterHostPid")' 2>/dev/null)"
    if [ -n "$before" ] && [ -n "$after" ] && [ "$before" = "$after" ]; then
        fail "restart-session" "the host process is the same one ($before) — nothing was opened again"
        return
    fi
    # …and it has to come back, not merely be closed: the row the page draws reads `active`.
    while :; do
        code="$(request GET "/api/sessions/$RESTART_SESSION" "$detail")"
        if [ "$code" = "200" ] && [ "$(json_eval "$detail" 'd["session"]["active"] == True' 2>/dev/null)" = "true" ]; then
            pass "restart-session" "outcome=restarted ${before:-?}→${after:-?} active after ${waited}s"
            return
        fi
        if [ "$waited" -ge "$RESTART_WAIT" ]; then
            fail "restart-session" "restarted, but not active after ${RESTART_WAIT}s (last answer $code)"
            return
        fi
        sleep 1
        waited=$((waited + 1))
    done
}

# ---- run --------------------------------------------------------------------------------------------------------

printf 'acceptance-restart: %s build=%s\n' "$URL" "${EXPECT_VERSION:-<whatever it says>}"
step_health
if [ "$CHECK_WEB" = "1" ]; then step_page; else skip "page" "--no-web"; fi
step_plan_dry_run
step_session_jobs
step_restart_session

printf 'RESULT pass=%s fail=%s skip=%s\n' "$passes" "$failures" "$skips"
[ "$failures" -eq 0 ] || exit 1
exit 0
