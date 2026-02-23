#!/usr/bin/env bash
set -euo pipefail

: "${API_BASE_URL:?Set API_BASE_URL, e.g. https://xxxx.execute-api.eu-north-1.amazonaws.com/dev}"

IDEMPOTENCY_KEY="${1:-local-$(date +%s)}"
BODY="${2:-{\"hello\":\"world\"}}"

curl -sS -X POST "$API_BASE_URL/jobs" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: ${IDEMPOTENCY_KEY}" \
  -d "${BODY}"
echo