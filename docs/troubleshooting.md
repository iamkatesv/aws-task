# Troubleshooting

## Logs

CloudWatch → Log groups:
- /aws/lambda/async-api-handler-dev
- /aws/lambda/async-worker-dev

Search by jobId to correlate events.

## Job stuck in PENDING

Check:
- SQS queue depth
- worker Lambda errors
- CloudWatch alarm async-worker-errors-dev

## DLQ growing

CloudWatch alarm async-dlq-visible-dev will trigger.

Inspect messages:
aws sqs receive-message --queue-url <DLQ_URL>

## Find trace for job

Search CloudWatch logs for jobId → get traceId → open in X-Ray.

Trace shows:
- api-handler segment
- worker segment
- downstream calls

## Cleanup / migration from Task 1 (console resources)

Task 1 resources were created manually in the AWS Console. Task 2 replaces them with SAM-managed resources created by the CloudFormation stack `async-job-api-dev`.

After validating Task 2 works end-to-end, you should delete or disable the Task 1 console-created resources to avoid confusion and duplicate charges:
- old API Gateway routes / stages
- old Lambda functions
- old SQS queues / DLQ
- old DynamoDB table
- any old CloudWatch alarms

Only the SAM stack resources are required going forward.

## Find a trace for a job

1) Submit a job and copy `jobId`.

2) In CloudWatch logs (api-handler or worker), search for the `jobId`.
    - logs include jobId and (optionally) traceId.

3) In X-Ray, set time window to "Last 15 minutes" and open traces around the request time.
    - verify segments include `async-api-handler-dev` and `async-worker-dev`.

If trace context propagation across SQS is enabled, the API and worker appear in a single trace.
If not, you can still correlate by jobId across two traces (API trace and worker trace) using logs.