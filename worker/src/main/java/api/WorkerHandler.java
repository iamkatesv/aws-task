package api;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.amazonaws.xray.AWSXRay;
import com.amazonaws.xray.entities.Subsegment;
import io.opentelemetry.api.trace.Span;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;

public class WorkerHandler implements RequestHandler<SQSEvent, Void> {

  private static final String TABLE_NAME_PARAM = env("SSM_TABLE_NAME_PARAM", null);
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
        continue;
      }
      Span.current().setAttribute("job.id", jobId);
      xrayAnnotateJobId(context, jobId);
      long startMs = System.currentTimeMillis();
      String startedAt = Instant.now()
          .toString();

      updateToProcessing(jobId, startedAt);

      sleepSeconds(2 + RND.nextInt(7));

      boolean failAlways = body.contains("\"failMode\"") && body.contains("always");

      try {
        if (failAlways) {
          throw new RuntimeException("Forced failure (failMode=always)");
        }

        boolean shouldFail = RND.nextInt(100) < 15;
        if (shouldFail) {
          throw new RuntimeException("Random failure (simulated)");
        }

        long duration = System.currentTimeMillis() - startMs;
        updateFinal(jobId, "SUCCEEDED", startedAt, duration, null);
        context.getLogger()
            .log("Job " + jobId + " SUCCEEDED in " + duration + "ms\n");
      } catch (RuntimeException e) {
        long duration = System.currentTimeMillis() - startMs;

        try {
          updateFinal(jobId, "FAILED", startedAt, duration, e.getMessage());
        } catch (Exception ignored) {
        }

        context.getLogger()
            .log("Job " + jobId + " FAILED: " + e.getMessage() + "\n");
        throw e;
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
        if (TABLE_NAME_PARAM == null || TABLE_NAME_PARAM.isBlank()) {
          throw new IllegalStateException("Missing env var SSM_TABLE_NAME_PARAM");
        }
        TABLE_NAME = getParam(TABLE_NAME_PARAM);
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

  private static void xrayAnnotateJobId(Context context, String jobId) {
    try {
      Subsegment sub = AWSXRay.beginSubsegment("job-annotate");
      sub.putAnnotation("jobId", jobId);
      context.getLogger().log("XRAY subsegment annotated jobId=" + jobId + "\n");
    } catch (Throwable t) {
      context.getLogger().log("XRAY subsegment FAILED: " + t + "\n");
    } finally {
      try { AWSXRay.endSubsegment(); } catch (Throwable ignored) {}
    }
  }


}
