# Async Job API (AWS SAM, Java 21)

Minimal asynchronous job processing system built on AWS using Lambda, SQS, DynamoDB, and API Gateway. Fully reproducible via AWS SAM and deployed using GitHub Actions with OIDC authentication.

This project demonstrates infrastructure-as-code, async processing, idempotency, observability, and CI/CD deployment.

---

# Architecture

High-level flow:

Client  
↓  
API Gateway (HTTP API)  
↓  
api-handler Lambda  
↓  
DynamoDB (job created with status=PENDING)  
↓  
SQS queue  
↓  
worker Lambda  
↓  
DynamoDB (status transitions: PROCESSING → SUCCEEDED / FAILED)  
↓  
DLQ (after retries exhausted)

---

## AWS resources (created via SAM)

CloudFormation stack name:

async-job-api-dev

Resources created automatically from template.yaml:

- API Gateway HTTP API
- Lambda function: async-api-handler-dev
- Lambda function: async-worker-dev
- SQS queue: async-jobs-dev
- Dead Letter Queue: async-jobs-dlq-dev
- DynamoDB table: async-jobs-dev
- SSM Parameter Store config under /app/dev/config/*
- IAM roles and least-privilege policies
- CloudWatch alarms:
    - async-worker-errors-dev
    - async-dlq-visible-dev
- X-Ray tracing enabled

No manual AWS console setup is required except initial GitHub OIDC role creation.

---

# API Endpoints

Base URL is available in CloudFormation Outputs as ApiBaseUrl.

Example:

https://xxxx.execute-api.eu-north-1.amazonaws.com/dev

---

## Health check

GET /health

Response:

OK

Used for smoke tests and monitoring.

---

## Submit job

POST /jobs

Headers:

Content-Type: application/json  
Idempotency-Key: unique-key

Body example:

{"hello":"world"}

Response:

{
"jobId": "uuid"
}

Returns immediately (HTTP 202 Accepted). Job is processed asynchronously.

---

## Get job status

GET /jobs/{jobId}

Response example:

{
"jobId": "uuid",
"status": "SUCCEEDED",
"createdAt": "...",
"updatedAt": "...",
"startedAt": "...",
"finishedAt": "...",
"errorMessage": null
}

Possible statuses:

- PENDING
- PROCESSING
- SUCCEEDED
- FAILED

---

# Job Processing Behavior

Worker Lambda:

- Triggered by SQS
- Updates job status transitions in DynamoDB
- Simulates processing delay (2–8 seconds)
- Random failure rate (configurable)
- Supports forced failure mode: {"failMode":"always"}

Used to test DLQ and retry behavior.

---

# Configuration

Configuration stored in AWS SSM Parameter Store:

/app/dev/config/tableName  
/app/dev/config/queueUrl  
/app/dev/config/logLevel  
/app/dev/config/failRate

Lambdas read configuration dynamically. No hardcoded resource names in code.

---

# Local build

Requirements:

- Java 21
- Gradle
- AWS SAM CLI

Build project:

./gradlew clean test  
sam validate  
sam build

---

# Deployment

Deploy infrastructure and code:

sam deploy \
--stack-name async-job-api-dev \
--region eu-north-1 \
--capabilities CAPABILITY_IAM \
--no-confirm-changeset \
--no-fail-on-empty-changeset

SAM creates or updates all AWS resources.

---

# CI/CD

GitHub Actions workflows automate build and deployment.

## CI workflow (.github/workflows/ci.yml)

Runs on pull request.

Steps:

- Checkout code
- Run tests
- Validate SAM template
- Build SAM artifacts

Ensures build is reproducible.

## Deploy workflow (.github/workflows/deploy.yml)

Runs on push to main branch.

Steps:

- Assume AWS role via GitHub OIDC
- Validate SAM template
- Build SAM artifacts
- Deploy stack using SAM
- Read stack outputs
- Run smoke test

Authentication uses AWS_DEPLOY_ROLE_ARN. No static AWS keys used.

---

# Smoke Test

Run manually:

export API_BASE_URL="https://xxxx.execute-api.eu-north-1.amazonaws.com/dev"  
./scripts/smoke-test.sh

Test performs:

- health check
- job submission
- polling job status until completion

---

# Helper Scripts

Scripts located in scripts/

Available scripts:

Submit job:  
./scripts/submit-job.sh

Poll job status:  
./scripts/poll-job.sh <jobId>

Send poison job (forces DLQ):  
./scripts/send-poison-job.sh

Smoke test:  
./scripts/smoke-test.sh

---

# Observability

## CloudWatch Logs

Log groups:

/aws/lambda/async-api-handler-dev  
/aws/lambda/async-worker-dev

Logs include:

- jobId
- status transitions
- errors
- processing duration

---

## CloudWatch Alarms

Configured alarms:

Worker errors: async-worker-errors-dev  
DLQ messages: async-dlq-visible-dev

Triggers when DLQ contains messages.

---

## X-Ray Tracing

Tracing enabled for both Lambdas.

Trace shows:

- API request execution
- worker execution
- DynamoDB operations
- SQS operations
- execution timing

Trace helps debug job processing end-to-end.

---

# DLQ Behavior

Failed jobs retry automatically.

After retry limit exceeded:

- message moves to DLQ
- CloudWatch alarm triggers

Inspect DLQ:

aws sqs receive-message --queue-url <DLQ_URL>

---

# Troubleshooting

Job stuck in PENDING:

- check worker logs
- check SQS queue depth
- check worker error alarm

Job failed:

- inspect worker logs
- inspect errorMessage in DynamoDB

DLQ growing:

- inspect DLQ messages
- inspect worker Lambda errors

Deployment failed:

- inspect GitHub Actions logs
- inspect CloudFormation events

---

# Migration from Task 1 (Console Setup)

Task 1 created resources manually via AWS Console.

Task 2 replaces them with SAM-managed infrastructure.

All required resources now managed by CloudFormation stack async-job-api-dev.

Old console-created resources should be removed to avoid duplication.

---

# Tech Stack

Java 21  
AWS Lambda  
AWS SAM  
API Gateway HTTP API  
Amazon SQS + DLQ  
Amazon DynamoDB  
AWS Systems Manager Parameter Store  
AWS CloudWatch  
AWS X-Ray  
GitHub Actions (OIDC authentication)

---

# Demo Checklist

Deploy system via GitHub Actions  
Call /health endpoint  
Submit job and observe jobId  
Show DynamoDB status transitions  
Show worker logs processing job  
Send forced-failure job  
Show DLQ message and alarm  
Show X-Ray trace  
Explain CI/CD deploy process

---

# Project Structure

api-handler/        API Lambda  
worker/             Worker Lambda  
template.yaml       SAM infrastructure  
scripts/            Helper scripts  
.github/workflows/  CI/CD pipelines  
docs/               Architecture and troubleshooting docs

---

# Summary

This project demonstrates a production-style async processing system with:

- fully reproducible infrastructure
- async queue-based processing
- idempotent job creation
- DLQ and retry handling
- distributed tracing
- automated CI/CD deployment via GitHub Actions