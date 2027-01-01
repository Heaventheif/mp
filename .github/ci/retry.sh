#!/usr/bin/env bash
# Usage: retry.sh command [args...]
# Runs the command again only when it failed on a download error.
# Compile errors and failing tests are reported at once.
set -uo pipefail

attempts=${RETRY_ATTEMPTS:-3}
delay=${RETRY_DELAY:-60}
transient="Received status code (429|5[0-9][0-9])|Could not (GET|HEAD) 'http"
log=$(mktemp)
trap 'rm -f "$log"' EXIT

for ((i = 1; ; i++)); do
  "$@" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ] || [ "$i" -ge "$attempts" ] || ! grep -qE "$transient" "$log"; then
    exit "$status"
  fi
  echo "::warning::Download failed (attempt $i of $attempts). Retrying in ${delay}s."
  sleep "$delay"
  delay=$((delay * 2))
done
