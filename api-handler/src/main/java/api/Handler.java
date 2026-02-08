package api;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public class Handler implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

  private static final String APP_PREFIX = env("APP_PREFIX", "async-jobs-kat");

  private static final DynamoDbClient DDB = DynamoDbClient.create();
  private static final SqsClient SQS = SqsClient.create();
  private static final SsmClient SSM = SsmClient.create();

  // Cached config (loaded once per warm container)
  private static volatile String TABLE_NAME;
  private static volatile String QUEUE_URL;

  @Override
  public APIGatewayV2HTTPResponse handleRequest(APIGatewayV2HTTPEvent event, Context context) {
    try {
      String path = event.getRawPath();
      String method = event.getRequestContext()
          .getHttp()
          .getMethod();

      if ("GET".equals(method) && "/health".equals(path)) {
        return text(200, "OK");
      }

      // Ensure config available for /jobs endpoints
      loadConfigIfNeeded();

      if ("POST".equals(method) && "/jobs".equals(path)) {
        return handleCreateJob(event);
      }

      // Route: GET /jobs/{jobId}
      if ("GET".equals(method) && path != null && path.startsWith("/jobs/")) {
        String jobId = path.substring("/jobs/".length());
        if (jobId.isBlank()) {
          return json(400, "{\"message\":\"jobId is required\"}");
        }
        return handleGetJob(jobId);
      }

      return json(404, "{\"message\":\"Not Found\"}");
    } catch (Exception e) {
      // Log full error; API Gateway will show 500 otherwise
      context.getLogger()
          .log("ERROR: " + e + "\n");
      for (StackTraceElement ste : e.getStackTrace()) {
        context.getLogger()
            .log(ste + "\n");
      }
      return json(500, "{\"message\":\"Internal Server Error\"}");
    }
  }

  private APIGatewayV2HTTPResponse handleCreateJob(APIGatewayV2HTTPEvent event) {
    String idempotencyKey = getHeader(event, "Idempotency-Key");
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      return json(400, "{\"message\":\"Missing Idempotency-Key header\"}");
    }

    String body = event.getBody() == null ? "" : event.getBody();
    String now = Instant.now()
        .toString();

    // 1) Try to create idempotency mapping item (conditional)
    // If it already exists, return the previously mapped jobId and DO NOT enqueue again.
    String mappingId = idemPk(idempotencyKey);

    String newJobId = UUID.randomUUID()
        .toString();

    Map<String, AttributeValue> mappingItem = Map.of(
        "jobId", AttributeValue.fromS(mappingId),
        "mappedJobId", AttributeValue.fromS(newJobId),
        "createdAt", AttributeValue.fromS(now),
        "updatedAt", AttributeValue.fromS(now)
    );

    try {
      DDB.putItem(PutItemRequest.builder()
          .tableName(TABLE_NAME)
          .item(mappingItem)
          .conditionExpression("attribute_not_exists(jobId)")
          .build());
    } catch (software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException alreadyExists) {
      // mapping exists -> read and return mapped jobId
      var existing = DDB.getItem(GetItemRequest.builder()
          .tableName(TABLE_NAME)
          .key(Map.of("jobId", AttributeValue.fromS(mappingId)))
          .consistentRead(true)
          .build());

      String mapped = existing.item() == null ? null : s(existing.item(), "mappedJobId");
      if (mapped == null) {
        // Very rare (corrupt mapping). Fail loudly.
        return json(500, "{\"message\":\"Idempotency mapping exists but is invalid\"}");
      }
      return json(202, "{\"jobId\":\"" + mapped + "\"}");
    }

    // 2) Create the real job item (PENDING)
    Map<String, AttributeValue> jobItem = Map.of(
        "jobId", AttributeValue.fromS(newJobId),
        "status", AttributeValue.fromS("PENDING"),
        "createdAt", AttributeValue.fromS(now),
        "updatedAt", AttributeValue.fromS(now),
        "idempotencyKey", AttributeValue.fromS(idempotencyKey)
    );

    DDB.putItem(PutItemRequest.builder()
        .tableName(TABLE_NAME)
        .item(jobItem)
        .build());

    // 3) Enqueue exactly once
    String msg = "{\"jobId\":\"" + newJobId + "\",\"payload\":" + safeJson(body) + "}";
    SQS.sendMessage(SendMessageRequest.builder()
        .queueUrl(QUEUE_URL)
        .messageBody(msg)
        .build());

    return json(202, "{\"jobId\":\"" + newJobId + "\"}");
  }

  private APIGatewayV2HTTPResponse handleGetJob(String jobId) {
    var resp = DDB.getItem(GetItemRequest.builder()
        .tableName(TABLE_NAME)
        .key(Map.of("jobId", AttributeValue.fromS(jobId)))
        .consistentRead(true)
        .build());

    if (resp.item() == null || resp.item()
        .isEmpty()) {
      return json(404, "{\"message\":\"Job not found\"}");
    }

    var item = resp.item();
    String status = s(item, "status");
    String createdAt = s(item, "createdAt");
    String updatedAt = s(item, "updatedAt");
    String startedAt = s(item, "startedAt");
    String finishedAt = s(item, "finishedAt");
    String errorMessage = s(item, "errorMessage");

    String out = "{"
        + "\"jobId\":\"" + jobId + "\","
        + "\"status\":\"" + nullSafe(status) + "\","
        + "\"createdAt\":\"" + nullSafe(createdAt) + "\","
        + "\"updatedAt\":\"" + nullSafe(updatedAt) + "\","
        + "\"startedAt\":" + jsonOrNull(startedAt) + ","
        + "\"finishedAt\":" + jsonOrNull(finishedAt) + ","
        + "\"errorMessage\":" + jsonOrNull(errorMessage)
        + "}";

    return json(200, out);
  }

  private static void loadConfigIfNeeded() {
    if (TABLE_NAME != null && QUEUE_URL != null) {
      return;
    }

    synchronized (Handler.class) {
      if (TABLE_NAME == null) {
        TABLE_NAME = getParam("/" + APP_PREFIX + "/config/tableName");
      }
      if (QUEUE_URL == null) {
        QUEUE_URL = getParam("/" + APP_PREFIX + "/config/queueUrl");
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

  private static APIGatewayV2HTTPResponse text(int code, String body) {
    return APIGatewayV2HTTPResponse.builder()
        .withStatusCode(code)
        .withHeaders(Map.of("content-type", "text/plain; charset=utf-8"))
        .withBody(body)
        .build();
  }

  private static APIGatewayV2HTTPResponse json(int code, String body) {
    return APIGatewayV2HTTPResponse.builder()
        .withStatusCode(code)
        .withHeaders(Map.of("content-type", "application/json; charset=utf-8"))
        .withBody(body)
        .build();
  }

  // If body is empty, treat payload as null; if body is already JSON, pass through.
  private static String safeJson(String body) {
    String b = body == null ? "" : body.trim();
    if (b.isEmpty()) {
      return "null";
    }
    // assume it's valid JSON; your client should send JSON
    return b;
  }

  private static String s(Map<String, AttributeValue> item, String key) {
    var v = item.get(key);
    return v == null ? null : v.s();
  }

  private static String jsonOrNull(String s) {
    return s == null ? "null" : ("\"" + escape(s) + "\"");
  }

  private static String nullSafe(String s) {
    return s == null ? "" : escape(s);
  }

  private static String escape(String s) {
    return s.replace("\\", "\\\\")
        .replace("\"", "\\\"");
  }

  private static String env(String name, String def) {
    String v = System.getenv(name);
    return (v == null || v.isBlank()) ? def : v;
  }

  private static String getHeader(APIGatewayV2HTTPEvent event, String name) {
    if (event.getHeaders() == null) {
      return null;
    }
    // headers can come in different casing
    String v = event.getHeaders()
        .get(name);
    if (v != null) {
      return v;
    }
    v = event.getHeaders()
        .get(name.toLowerCase());
    if (v != null) {
      return v;
    }
    return event.getHeaders()
        .get(name.toUpperCase());
  }

  private static String idemPk(String idempotencyKey) {
    return "IDEMP#" + idempotencyKey;
  }

}
