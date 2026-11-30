package dev.saimanas.crm;

import com.fasterxml.jackson.databind.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
class Webhooks {
  final Store store;
  final ObjectMapper mapper;
  final String secret, url, version;
  final TransactionTemplate tx;
  final CrmService service;

  Webhooks(
      Store s,
      ObjectMapper m,
      CrmService service,
      PlatformTransactionManager tm,
      @Value("${hubspot.client-secret}") String secret,
      @Value("${hubspot.webhook-url}") String url,
      @Value("${hubspot.signature-version}") String version) {
    store = s;
    mapper = m;
    this.service = service;
    this.secret = secret;
    this.url = url;
    this.version = version;
    tx = new TransactionTemplate(tm);
    if (!Set.of("v1", "v3").contains(version))
      throw new IllegalArgumentException("Choose webhook signature version v1 or v3");
  }

  static String sha(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static String sign(String secret, String url, String body, String stamp) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return Base64.getEncoder()
          .encodeToString(
              mac.doFinal(("POST" + url + body + stamp).getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static boolean validV3(
      String secret, String url, String body, String stamp, String signature, long now) {
    try {
      long t = Long.parseLong(stamp);
      if (t < now - 300000 || t > now + 300000) return false;
      return equal(sign(secret, url, body, stamp), signature);
    } catch (Exception e) {
      return false;
    }
  }

  static boolean equal(String a, String b) {
    return b != null
        && MessageDigest.isEqual(
            a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
  }

  @PostMapping("/webhooks/hubspot")
  Map<String, Integer> receive(
      @RequestBody String body, @RequestHeader org.springframework.http.HttpHeaders headers)
      throws Exception {
    if (secret.isBlank()) throw new Api.Problem(503, "Webhook credentials are not configured");
    // Fixed configured URL avoids trusting attacker-controlled Host/Forwarded headers. No query
    // strings allowed.
    if (url.contains("?") || url.contains("%"))
      throw new Api.Problem(503, "Configure a canonical webhook URL without query/encoding");
    boolean valid =
        version.equals("v3")
            ? validV3(
                secret,
                url,
                body,
                headers.getFirst("x-hubspot-request-timestamp"),
                headers.getFirst("x-hubspot-signature-v3"),
                System.currentTimeMillis())
            : equal(sha(secret + body), headers.getFirst("x-hubspot-signature"));
    if (!valid) throw new Api.Problem(401, "Invalid webhook signature");
    if (body.length() > 1000000) throw new Api.Problem(413, "Webhook batch too large");
    JsonNode events = mapper.readTree(body);
    if (!events.isArray() || events.size() > 100)
      throw new Api.Problem(400, "Expected a webhook array of at most 100 events");
    Integer accepted =
        tx.execute(
            status -> {
              int n = 0;
              for (JsonNode e : events) {
                long portal = e.path("portalId").asLong();
                String object = e.path("objectId").asText();
                String type = e.path("subscriptionType").asText();
                if (portal <= 0
                    || !object.matches("[0-9]+")
                    || !e.has("eventId")
                    || !e.has("occurredAt")) throw new Api.Problem(400, "Incomplete webhook event");
                if (!Set.of("contact.creation", "contact.propertyChange", "contact.deletion")
                    .contains(type)) continue;
                var tenants =
                    store
                        .db()
                        .queryForList(
                            "SELECT tenant FROM installations WHERE portal_id=?",
                            String.class,
                            portal);
                if (tenants.isEmpty()) continue;
                String key =
                    sha(
                        portal
                            + "|"
                            + e.path("subscriptionId").asText()
                            + "|"
                            + e.path("eventId").asText()
                            + "|"
                            + object
                            + "|"
                            + type
                            + "|"
                            + e.path("occurredAt").asText()
                            + "|"
                            + e.path("propertyName").asText()
                            + "|"
                            + e.path("propertyValue").asText());
                n +=
                    store
                        .db()
                        .update(
                            "INSERT INTO webhook_inbox(event_key,tenant,object_id,event_type,status,attempts,next_attempt) VALUES(?,?,?,?,'PENDING',0,0) ON CONFLICT DO NOTHING",
                            key,
                            tenants.get(0),
                            object,
                            type);
              }
              return n;
            });
    return Map.of("accepted", accepted, "duplicatesOrIgnored", events.size() - accepted);
  }

  @Scheduled(fixedDelayString = "${app.worker-delay:5000}")
  synchronized void process() {
    var rows =
        store
            .db()
            .queryForList(
                "SELECT * FROM webhook_inbox WHERE status='PENDING' AND next_attempt<=? ORDER BY next_attempt,event_key LIMIT 20",
                System.currentTimeMillis());
    for (var r : rows) {
      String key = r.get("event_key").toString();
      int tries = ((Number) r.get("attempts")).intValue() + 1;
      try {
        // Re-fetch current state for every event, including deletion: old/reordered events cannot
        // restore stale payloads.
        service.refreshContact(r.get("tenant").toString(), r.get("object_id").toString());
        store
            .db()
            .update(
                "UPDATE webhook_inbox SET status='DONE',attempts=? WHERE event_key=?", tries, key);
      } catch (Exception ex) {
        store
            .db()
            .update(
                "UPDATE webhook_inbox SET status=?,attempts=?,next_attempt=? WHERE event_key=?",
                tries >= 5 ? "FAILED" : "PENDING",
                tries,
                System.currentTimeMillis() + Math.min(300000, 1000L * (1L << tries)),
                key);
      }
    }
  }
}
