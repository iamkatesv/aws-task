package api;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;

public class WorkerHandler implements RequestHandler<SQSEvent, Void> {

  private static final String APP_PREFIX = env("APP_PREFIX", "async-jobs-kat");

  private static final DynamoDbClient DDB = DynamoDbClient.create();
  private static final SsmClient SSM = SsmClient.create();

  private static final SecureRandom RND = new SecureRandom();

  private static volatile String TABLE_NAME;

  @Override
  public Void handleRequest(SQSEvent event, Context context) {
    loadConfigIfNeeded();

    for (SQSEvent.SQSMessage msg : event.getRecords()) {
      String body = msg.getBody();
      String jobId = extractString(body, "jobId");
      if (jobId == null || jobId.isBlank()) {
        context.getLogger()
            .log("Missing jobId in message: " + body + "\n");
        continue; // don't throw, otherwise we poison the queue with garbage
      }

      long startMs = System.currentTimeMillis();
      String startedAt = Instant.now()
          .toString();

      // 1) Mark PROCESSING (+ startedAt, attemptCount++)
      updateToProcessing(jobId, startedAt);

      // 2) Sleep 2–8 sec so you can observe state changes
      sleepSeconds(2 + RND.nextInt(7));

      // 3) Decide failure mode
      boolean failAlways = body.contains("\"failMode\"") && body.contains("always");

      try {
        if (failAlways) {
          throw new RuntimeException("Forced failure (failMode=always)");
        }

        // 10–20% random failure
        boolean shouldFail = RND.nextInt(100) < 15;
        if (shouldFail) {
          throw new RuntimeException("Random failure (simulated)");
        }

        // 4) Success
        long duration = System.currentTimeMillis() - startMs;
        updateFinal(jobId, "SUCCEEDED", startedAt, duration, null);
        context.getLogger()
            .log("Job " + jobId + " SUCCEEDED in " + duration + "ms\n");
      } catch (RuntimeException e) {
        long duration = System.currentTimeMillis() - startMs;

        // Best-effort: mark FAILED in DynamoDB, then throw to trigger retry/DLQ
        try {
          updateFinal(jobId, "FAILED", startedAt, duration, e.getMessage());
        } catch (Exception ignored) {
          // ignore secondary failures; we still throw to let DLQ do its job
        }

        context.getLogger()
            .log("Job " + jobId + " FAILED: " + e.getMessage() + "\n");
        throw e; // IMPORTANT: this triggers retry and eventually DLQ
      }
    }
    return null;
  }

  private static void updateToProcessing(String jobId, String startedAt) {
    DDB.updateItem(UpdateItemRequest.builder()
        .tableName(TABLE_NAME)
        .key(Map.of("jobId", AttributeValue.fromS(jobId)))
        .updateExpression("SET #s = :processing, startedAt = :startedAt, updatedAt = :u ADD attemptCount :one")
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(Map.of(
            ":processing", AttributeValue.fromS("PROCESSING"),
            ":startedAt", AttributeValue.fromS(startedAt),
            ":u", AttributeValue.fromS(Instant.now()
                .toString()),
            ":one", AttributeValue.fromN("1")
        ))
        .build());
  }

  private static void updateFinal(String jobId, String status, String startedAt, long durationMs, String errorMessage) {
    String finishedAt = Instant.now()
        .toString();

    // set finishedAt/duration/errorMessage when present
    String expr = "SET #s = :status, finishedAt = :finishedAt, durationMs = :durationMs, updatedAt = :u";
    var values = new java.util.HashMap<String, AttributeValue>();
    values.put(":status", AttributeValue.fromS(status));
    values.put(":finishedAt", AttributeValue.fromS(finishedAt));
    values.put(":durationMs", AttributeValue.fromN(Long.toString(durationMs)));
    values.put(":u", AttributeValue.fromS(finishedAt));

    if (errorMessage != null) {
      expr += ", errorMessage = :err";
      values.put(":err", AttributeValue.fromS(errorMessage));
    }

    DDB.updateItem(UpdateItemRequest.builder()
        .tableName(TABLE_NAME)
        .key(Map.of("jobId", AttributeValue.fromS(jobId)))
        .updateExpression(expr)
        .expressionAttributeNames(Map.of("#s", "status"))
        .expressionAttributeValues(values)
        .build());
  }

  private static void loadConfigIfNeeded() {
    if (TABLE_NAME != null) {
      return;
    }
    synchronized (WorkerHandler.class) {
      if (TABLE_NAME == null) {
        TABLE_NAME = getParam("/" + APP_PREFIX + "/config/tableName");
      }
    }
  }

  private static String getParam(String name) {
    return SSM.getParameter(GetParameterRequest.builder()
            .name(name)
            .build())
        .parameter()
        .value();
  }

  // super tiny JSON extractor (good enough for {"jobId":"..."} in our own message)
  private static String extractString(String json, String key) {
    if (json == null) {
      return null;
    }
    String pattern = "\"" + key + "\":\"";
    int i = json.indexOf(pattern);
    if (i < 0) {
      return null;
    }
    int start = i + pattern.length();
    int end = json.indexOf('"', start);
    if (end < 0) {
      return null;
    }
    return json.substring(start, end);
  }

  private static void sleepSeconds(int s) {
    try {
      Thread.sleep(s * 1000L);
    } catch (InterruptedException ignored) {
      Thread.currentThread()
          .interrupt();
    }
  }

  private static String env(String name, String def) {
    String v = System.getenv(name);
    return (v == null || v.isBlank()) ? def : v;
  }
}
