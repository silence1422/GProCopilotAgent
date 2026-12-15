#!/bin/bash
# Credential preflight must fail closed without touching local signing material.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

for mode in optional required; do
    args=()
    if [ "$mode" = required ]; then args+=(--require-credentials); fi
    # Exercise every incomplete subset; these are inert strings, not credentials.
    for mask in 0 1 2 3 4 5 6; do
        vars=()
        if (( mask & 1 )); then vars+=(AGENT_KEYSTORE_P12_BASE64=not-a-key); fi
        if (( mask & 2 )); then vars+=(AGENT_KEYSTORE_PASSWORD=not-a-secret); fi
        if (( mask & 4 )); then vars+=(AGENT_KEY_ALIAS=test-only); fi
        if env -u AGENT_KEYSTORE_P12_BASE64 -u AGENT_KEYSTORE_PASSWORD -u AGENT_KEY_ALIAS \
            ${vars[@]+"${vars[@]}"} GPRO_AGENT_SIGNING_DIR="$TMP/signing" GPRO_RELEASE_RUNTIME_DIR="$TMP/runtime" \
            "$ROOT/Scripts/prepare_agent_release.sh" ${args[@]+"${args[@]}"} > "$TMP/stdout" 2> "$TMP/stderr"; then
            printf 'FAIL: incomplete credentials accepted (mode=%s mask=%s)\n' "$mode" "$mask" >&2
            exit 1
        fi
        if ! grep -qi 'credentials' "$TMP/stderr"; then
            printf 'FAIL: missing credential preflight (mode=%s mask=%s)\n' "$mode" "$mask" >&2
            exit 1
        fi
        [ ! -s "$TMP/stdout" ] && [ ! -e "$TMP/signing" ] && [ ! -e "$TMP/runtime" ] || {
            printf 'FAIL: incomplete credentials caused side effects\n' >&2
            exit 1
        }
    done
done
printf 'Release credential preflight: 14 passed, 0 failed\n'
