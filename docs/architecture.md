# Architecture

Async job system deployed via AWS SAM.

## Flow

Client

↓

API Gateway (HTTP API)

↓

api-handler Lambda

↓

DynamoDB (status=PENDING)

↓

SQS queue

↓

worker Lambda

↓

DynamoDB (PROCESSING → SUCCEEDED/FAILED)

↓

DLQ if retries exhausted


## Resources created by SAM

- API Gateway: async-job-api-dev
- Lambda: async-api-handler-dev
- Lambda: async-worker-dev
- SQS: async-jobs-dev
- DLQ: async-jobs-dlq-dev
- DynamoDB: async-jobs-dev
- SSM params: /app/dev/config/*
- CloudWatch alarms:
    - async-worker-errors-dev
    - async-dlq-visible-dev

## Observability

- CloudWatch logs for both lambdas
- X-Ray tracing enabled
- jobId used as correlation id