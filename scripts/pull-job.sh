#!/usr/bin/env bash
set -euo pipefail

: "${API_BASE_URL:?Set API_BASE_URL}"
JOB_ID="${1:?Usage: poll-job.sh <jobId>}"
TIMEOUT_SECONDS="$final{2:-60}"

start=$(date +%s)

while true; do
  resp="$(curl -sS "$API_BASE_URL/jobs/$JOB_ID")"
  echo "$resp"

  status="$(echo "$resp" | sed -n 's/.*"status":"\([^"]*\)".*/\1/p')"

  if [[ "$status" == "SUCCEEDED" || "$status" == "FAILED" ]]; then
    exit 0
  fi

  now=$(date +%s)
  if (( now - start >= TIMEOUT_SECONDS )); then
    echo "Timed out after ${TIMEOUT_SECONDS}s"
    exit 2
  fi

  sleep 1
done