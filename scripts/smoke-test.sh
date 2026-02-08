#!/usr/bin/env bash
set -euo pipefail

API_BASE_URL="${API_BASE_URL:?API_BASE_URL not set}"

echo "Smoke test against: $API_BASE_URL"

echo "→ /health"
curl -sf "$API_BASE_URL/health" > /dev/null
echo "✓ health OK"

IDEMP_KEY="ci-$(date +%s)"
echo "→ submit job (idempotency=$IDEMP_KEY)"

RESP=$(curl -s -X POST "$API_BASE_URL/jobs" \
  -H "content-type: application/json" \
  -H "Idempotency-Key: $IDEMP_KEY" \
  -d '{"payload":{"from":"ci"}}')

JOB_ID=$(echo "$RESP" | sed -n 's/.*"jobId":"\([^"]*\)".*/\1/p')

if [[ -z "$JOB_ID" ]]; then
  echo "❌ Failed to extract jobId from response: $RESP"
  exit 1
fi

echo "✓ jobId=$JOB_ID"

echo "→ polling job status"
for i in {1..30}; do
  STATUS_RESP=$(curl -s "$API_BASE_URL/jobs/$JOB_ID")
  STATUS=$(echo "$STATUS_RESP" | sed -n 's/.*"status":"\([^"]*\)".*/\1/p')

  echo "  [$i] status=$STATUS"

  if [[ "$STATUS" == "SUCCEEDED" || "$STATUS" == "FAILED" ]]; then
    echo "✓ terminal status reached: $STATUS"
    exit 0
  fi

  sleep 2
done

echo "❌ timeout waiting for terminal job status"
exit 1
