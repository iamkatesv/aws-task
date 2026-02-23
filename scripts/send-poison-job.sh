#!/usr/bin/env bash
set -euo pipefail

: "${API_BASE_URL:?Set API_BASE_URL}"

IDEMPOTENCY_KEY="${1:-poison-$(date +%s)}"

curl -sS -X POST "$API_BASE_URL/jobs" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: ${IDEMPOTENCY_KEY}" \
  -d '{"failMode":"always"}'
echo