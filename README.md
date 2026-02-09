# Async Job API (AWS Console-first + CI/CD)

A minimal asynchronous job processing system built on AWS.

The system accepts jobs via HTTP, stores state in DynamoDB, processes jobs asynchronously via SQS + Lambda, and supports retries + DLQ. CI/CD deploys Lambda code and runs an end-to-end smoke test.

---

# 🏗 Architecture

Client  
↓  
API Gateway (HTTP API)  
↓  
Lambda: api-handler  
↓  
DynamoDB (job state)  
↓  
SQS (main queue)  
↓  
Lambda: worker  
↳ retries → DLQ

---

# 🔧 AWS Resources

## API Gateway (HTTP API)

Routes:
- GET /health
- POST /jobs
- GET /jobs/{jobId}

Auto-deploy enabled ($default stage).

---

## Lambda: async-jobs-kat-api-handler

Responsibilities:
- Validates requests
- Supports idempotency via DynamoDB mapping item
- Writes initial job record (PENDING)
- Sends message to SQS
- Reads job status from DynamoDB
- Loads configuration from SSM Parameter Store

---

## Lambda: async-jobs-kat-worker

Triggered by SQS.

For each job:
- Updates status → PROCESSING
- Sleeps 2–8 seconds (observable transitions)
- Random success (~85%) or failure (~15%)
- Forced failure supported via "failMode":"always"
- On exception → message retried and eventually sent to DLQ

---

## DynamoDB Table: async-jobs-kat-jobs

Partition key: jobId

Attributes:
- status
- createdAt
- updatedAt
- startedAt
- finishedAt
- durationMs
- attemptCount
- errorMessage
- idempotencyKey (real job items)
- mappedJobId (idempotency mapping item)

Idempotency mapping record format:

jobId = IDEMP#<Idempotency-Key>

Conditional write ensures the same key cannot enqueue twice.

---

## SQS

- Main queue: async-jobs-kat-queue
- DLQ: async-jobs-kat-dlq
- Redrive policy: maxReceiveCount = 3

DLQ ensures poison messages do not retry forever.

---

## SSM Parameter Store

Configuration externalized via SSM:

- /async-jobs-kat/config/tableName
- /async-jobs-kat/config/queueUrl

This keeps infrastructure config separate from code.

---

## CloudWatch

- Logs for both Lambdas
- Alarm: Worker error rate
- Alarm: DLQ message count > 0

---

# 🚀 API Usage

## Health Check

curl <API_BASE_URL>/health

---

## Submit Job

curl -X POST <API_BASE_URL>/jobs \
-H "content-type: application/json" \
-H "Idempotency-Key: test-1" \
-d '{"payload":{"hello":"world"}}'

Response:

{
"jobId": "..."
}

---

## Get Job Status

curl <API_BASE_URL>/jobs/<jobId>

Possible statuses:
- PENDING
- PROCESSING
- SUCCEEDED
- FAILED

---

## Forced Failure (DLQ Test)

curl -X POST <API_BASE_URL>/jobs \
-H "content-type: application/json" \
-H "Idempotency-Key: poison-1" \
-d '{"failMode":"always","payload":{"boom":true}}'

After retries, the message appears in the DLQ.

---

# 🔁 CI/CD

## CI (Pull Requests)

- Builds both Lambda modules
- Runs tests
- Produces artifacts

## Deploy (Push to main)

- Builds + tests
- Updates both Lambda functions via aws lambda update-function-code
- Executes post-deploy smoke test:
    - Calls /health
    - Submits job
    - Polls until terminal state

Authentication:
- AWS credentials stored in GitHub Secrets
- OIDC recommended for production environments

---

# 🛠 Troubleshooting

## Where are logs?

CloudWatch log groups:
- /aws/lambda/async-jobs-kat-api-handler
- /aws/lambda/async-jobs-kat-worker

---

## Job stuck in PENDING?

Check:
1. SQS queue metrics
2. Worker Lambda invocation metrics
3. Event source mapping status
4. Worker logs in CloudWatch

---

## Verify DLQ Behavior

SQS → async-jobs-kat-dlq → Poll for messages.
