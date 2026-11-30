package dev.saimanas.crm;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.*;

@SpringBootTest
@AutoConfigureMockMvc
class IntegrationTest {
  static final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
  static final List<Request> requests = new CopyOnWriteArrayList<>();

  record Reply(int status, String body) {}

  record Request(String method, String path, String body, String authorization) {}

  static final HttpServer server;

  static {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/",
          e -> {
            requests.add(
                new Request(
                    e.getRequestMethod(),
                    e.getRequestURI().toString(),
                    new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                    e.getRequestHeaders().getFirst("Authorization")));
            Reply r = replies.poll();
            if (r == null) r = new Reply(500, "{\"error\":\"Unexpected mock request\"}");
            byte[] bytes = r.body().getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "application/json");
            e.sendResponseHeaders(r.status(), bytes.length);
            e.getResponseBody().write(bytes);
            e.close();
          });
      server.start();
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    r.add("hubspot.api-base", () -> base);
    r.add("hubspot.token-url", () -> base + "/oauth/v3/token");
    r.add("hubspot.authorize-url", () -> base + "/authorize");
    r.add("hubspot.client-id", () -> "test-client");
    r.add("hubspot.client-secret", () -> "test-secret");
    r.add("app.tenant-a-password", () -> "test-only-password-a");
    r.add("app.tenant-b-password", () -> "test-only-password-b");
    r.add("app.encryption-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
    r.add("app.worker-delay", () -> "3600000");
    r.add(
        "spring.datasource.url",
        () ->
            System.getenv()
                .getOrDefault(
                    "TEST_DB_URL",
                    "jdbc:h2:mem:crm;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE"));
    r.add("spring.datasource.username", () -> System.getenv().getOrDefault("TEST_DB_USER", "sa"));
    r.add("spring.datasource.password", () -> System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
  }

  @Autowired MockMvc mvc;
  @Autowired Store store;
  @Autowired ObjectMapper mapper;
  @Autowired CrmService service;
  @Autowired Webhooks hooks;
  @Autowired Vault vault;

  @BeforeEach
  void reset() {
    replies.clear();
    requests.clear();
    store.db().update("DELETE FROM webhook_inbox");
    store.db().update("DELETE FROM contacts");
    store.db().update("DELETE FROM installations");
  }

  @AfterAll
  static void close() {
    server.stop(0);
  }

  JsonNode json(String text) throws Exception {
    return mapper.readTree(text);
  }

  String tokens(long portal, String access, String refresh, long expires) {
    return "{\"hub_id\":"
        + portal
        + ",\"access_token\":\""
        + access
        + "\",\"refresh_token\":\""
        + refresh
        + "\",\"expires_in\":"
        + expires
        + "}";
  }

  void install(String tenant, long portal) throws Exception {
    store.saveTokens(
        tenant, json(tokens(portal, "access-" + tenant, "refresh-" + tenant, 3600)), null);
  }

  void reply(int status, String body) {
    replies.add(new Reply(status, body));
  }

  String contact(String id, String first, String phone) {
    return "{\"id\":\""
        + id
        + "\",\"properties\":{\"firstname\":\""
        + first
        + "\",\"phone\":\""
        + phone
        + "\"}}";
  }

  String event(long portal, int event, int object) {
    return "{\"portalId\":"
        + portal
        + ",\"eventId\":"
        + event
        + ",\"subscriptionId\":9,\"occurredAt\":1700000000000,\"objectId\":"
        + object
        + ",\"subscriptionType\":\"contact.propertyChange\",\"propertyName\":\"firstname\",\"propertyValue\":\"Example\"}";
  }

  ResultActions webhook(String body) throws Exception {
    String t = Long.toString(System.currentTimeMillis());
    return mvc.perform(
        post("/webhooks/hubspot")
            .contentType("application/json")
            .header("X-HubSpot-Request-Timestamp", t)
            .header(
                "X-HubSpot-Signature-v3",
                Webhooks.sign("test-secret", "http://localhost:8080/webhooks/hubspot", body, t))
            .content(body));
  }

  @Test
  void unauthenticatedCannotReadContacts() throws Exception {
    mvc.perform(get("/api/contacts")).andExpect(status().isUnauthorized());
  }

  @Test
  void basicAuthenticationAcceptsOnlyConfiguredPasswords() throws Exception {
    mvc.perform(get("/api/status").with(httpBasic("tenant-a", "test-only-password-a")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.tenant").value("tenant-a"));
    mvc.perform(get("/api/status").with(httpBasic("tenant-a", "wrong")))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void mutationsRequireCsrf() throws Exception {
    mvc.perform(post("/api/sync").with(user("tenant-a"))).andExpect(status().isForbidden());
  }

  @Test
  void encryptedTokensCannotBeReadOrMovedBetweenTenants() throws Exception {
    install("tenant-a", 1);
    var row =
        store
            .db()
            .queryForMap(
                "SELECT access_token,refresh_token FROM installations WHERE tenant='tenant-a'");
    assertThat(row.toString()).doesNotContain("access-tenant-a", "refresh-tenant-a");
    assertThat(store.installation("tenant-a").access()).isEqualTo("access-tenant-a");
    assertThatThrownBy(() -> vault.decrypt("tenant-b", row.get("access_token").toString()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void portalCannotBeAttachedToTwoTenants() throws Exception {
    install("tenant-a", 1);
    assertThatThrownBy(() -> install("tenant-b", 1)).isInstanceOf(Api.Problem.class);
  }

  @Test
  void reconnectCannotSilentlySwitchPortal() throws Exception {
    install("tenant-a", 1);
    assertThatThrownBy(() -> install("tenant-a", 2)).isInstanceOf(Api.Problem.class);
    assertThat(store.installation("tenant-a").portal()).isEqualTo(1);
  }

  @Test
  void syncFollowsPaginationAndDoesNotExposeTokens() throws Exception {
    install("tenant-a", 1);
    reply(
        200,
        "{\"results\":["
            + contact("10", "Ada", "+46 70 123 45 67")
            + "],\"paging\":{\"next\":{\"after\":\"cursor/+\"}}}");
    reply(200, "{\"results\":[" + contact("11", "Lin", "+46701234568") + "]}");
    mvc.perform(post("/api/sync").with(user("tenant-a")).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.synchronized").value(2));
    assertThat(requests).hasSize(2);
    assertThat(requests.get(1).path()).contains("after=cursor%2F%2B");
    assertThat(requests.get(0).authorization()).isEqualTo("Bearer access-tenant-a");
    mvc.perform(get("/api/contacts").with(user("tenant-a")))
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("access-tenant"))));
  }

  @Test
  void repeatedPaginationCursorFailsInsteadOfLooping() throws Exception {
    install("tenant-a", 1);
    String page = "{\"results\":[],\"paging\":{\"next\":{\"after\":\"same\"}}}";
    reply(200, page);
    reply(200, page);
    assertThatThrownBy(() -> service.sync("tenant-a")).isInstanceOf(Api.Problem.class);
    assertThat(requests).hasSize(2);
  }

  @Test
  void callerMatchIsTenantScopedAndDoesNotGuessAmbiguousMatches() throws Exception {
    store.upsert("tenant-a", json(contact("1", "Ada", "+46 (70) 123-45-67")));
    store.upsert("tenant-b", json(contact("1", "Other", "+46701234567")));
    mvc.perform(
            post("/api/calls/simulate")
                .with(user("tenant-a"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"phone\":\"+46701234567\"}"))
        .andExpect(jsonPath("$.outcome").value("MATCH"))
        .andExpect(jsonPath("$.matches[0].first_name").value("Ada"));
    store.upsert("tenant-a", json(contact("2", "Also", "+46701234567")));
    mvc.perform(
            post("/api/calls/simulate")
                .with(user("tenant-a"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"phone\":\"+46701234567\"}"))
        .andExpect(jsonPath("$.outcome").value("AMBIGUOUS"));
    mvc.perform(get("/api/contacts").with(user("tenant-b")))
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].first_name").value("Other"));
  }

  @Test
  void invalidCallerNumberRejected() throws Exception {
    mvc.perform(
            post("/api/calls/simulate")
                .with(user("tenant-a"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"phone\":\"0701234567\"}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void patchUsesRealHttpPatchAndCachesUpdatedContact() throws Exception {
    install("tenant-a", 1);
    reply(200, contact("10", "Updated", "+46701234567"));
    mvc.perform(
            patch("/api/contacts/10")
                .with(user("tenant-a"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"properties\":{\"firstname\":\"Updated\"}}"))
        .andExpect(status().isOk());
    assertThat(requests.get(0).method()).isEqualTo("PATCH");
    assertThat(json(requests.get(0).body()).path("properties").path("firstname").asText())
        .isEqualTo("Updated");
    assertThat(store.contacts("tenant-a").get(0).get("first_name")).isEqualTo("Updated");
  }

  @Test
  void updateRejectsUnexpectedPropertiesBeforeCallingCrm() throws Exception {
    mvc.perform(
            patch("/api/contacts/10")
                .with(user("tenant-a"))
                .with(csrf())
                .contentType("application/json")
                .content("{\"properties\":{\"admin\":\"true\"}}"))
        .andExpect(status().isBadRequest());
    assertThat(requests).isEmpty();
  }

  @Test
  void expiredTokenIsRefreshedAndRotationPersisted() throws Exception {
    install("tenant-a", 1);
    store.db().update("UPDATE installations SET expires_at=0");
    reply(200, tokens(1, "new-access", "rotated-refresh", 3600));
    reply(200, "{\"results\":[]}");
    assertThat(service.sync("tenant-a")).isZero();
    assertThat(requests.get(0).body())
        .contains("grant_type=refresh_token", "refresh_token=refresh-tenant-a");
    assertThat(requests.get(1).authorization()).isEqualTo("Bearer new-access");
    assertThat(store.installation("tenant-a").refresh()).isEqualTo("rotated-refresh");
  }

  @Test
  void unauthorizedRequestRefreshesOnceThenRetries() throws Exception {
    install("tenant-a", 1);
    reply(401, "{}");
    reply(200, tokens(1, "renewed", "new-refresh", 3600));
    reply(200, "{\"results\":[]}");
    service.sync("tenant-a");
    assertThat(requests).hasSize(3);
    assertThat(requests.get(2).authorization()).isEqualTo("Bearer renewed");
  }

  @Test
  void upstreamRateLimitReturnsSafeErrorWithoutRetryStorm() throws Exception {
    install("tenant-a", 1);
    reply(429, "{\"message\":\"secret-token-must-not-leak\"}");
    mvc.perform(post("/api/sync").with(user("tenant-a")).with(csrf()))
        .andExpect(status().isBadGateway())
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("secret-token"))));
    assertThat(requests).hasSize(1);
  }

  @Test
  void oauthExchangeRequiresSessionBoundSingleUseState() throws Exception {
    MockHttpSession session = new MockHttpSession();
    var r =
        mvc.perform(get("/oauth/start").with(user("tenant-a")).session(session))
            .andExpect(status().isOk())
            .andReturn();
    String url = json(r.getResponse().getContentAsString()).path("authorizationUrl").asText();
    String state = ((OAuth.Pending) session.getAttribute("oauth")).state();
    assertThat(url).contains("crm.objects.contacts.read", "state=");
    reply(200, tokens(1, "new-access", "refresh", 3600));
    mvc.perform(
            get("/oauth/callback")
                .with(user("tenant-a"))
                .session(session)
                .param("state", state)
                .param("code", "example-code"))
        .andExpect(status().isOk());
    assertThat(requests.get(0).body())
        .contains("grant_type=authorization_code", "code=example-code");
    mvc.perform(
            get("/oauth/callback")
                .with(user("tenant-a"))
                .session(session)
                .param("state", state)
                .param("code", "again"))
        .andExpect(status().isBadRequest());
    assertThat(requests).hasSize(1);
  }

  @Test
  void oauthRejectsCrossTenantState() throws Exception {
    MockHttpSession session = new MockHttpSession();
    mvc.perform(get("/oauth/start").with(user("tenant-a")).session(session));
    String state = ((OAuth.Pending) session.getAttribute("oauth")).state();
    mvc.perform(
            get("/oauth/callback")
                .with(user("tenant-b"))
                .session(session)
                .param("state", state)
                .param("code", "x"))
        .andExpect(status().isBadRequest());
    assertThat(requests).isEmpty();
  }

  @Test
  void oauthRejectsExpiredAndForgedState() throws Exception {
    MockHttpSession session = new MockHttpSession();
    session.setAttribute("oauth", new OAuth.Pending("good", "tenant-a", 0));
    mvc.perform(
            get("/oauth/callback")
                .with(user("tenant-a"))
                .session(session)
                .param("state", "good")
                .param("code", "x"))
        .andExpect(status().isBadRequest());
    session.setAttribute(
        "oauth", new OAuth.Pending("good", "tenant-a", System.currentTimeMillis() + 10000));
    mvc.perform(
            get("/oauth/callback")
                .with(user("tenant-a"))
                .session(session)
                .param("state", "forged")
                .param("code", "x"))
        .andExpect(status().isBadRequest());
    assertThat(requests).isEmpty();
  }

  @Test
  void webhookRejectsTamperedBodyAndOldOrFutureTimestamps() throws Exception {
    String body = "[]",
        time = Long.toString(System.currentTimeMillis()),
        sig = Webhooks.sign("test-secret", "http://localhost:8080/webhooks/hubspot", body, time);
    mvc.perform(
            post("/webhooks/hubspot")
                .contentType("application/json")
                .header("X-HubSpot-Request-Timestamp", time)
                .header("X-HubSpot-Signature-v3", sig)
                .content("[{}]"))
        .andExpect(status().isUnauthorized());
    assertThat(Webhooks.validV3("s", "https://x", "[]", "0", "bad", System.currentTimeMillis()))
        .isFalse();
    assertThat(
            Webhooks.validV3(
                "s",
                "https://x",
                "[]",
                Long.toString(System.currentTimeMillis() + 600000),
                "bad",
                System.currentTimeMillis()))
        .isFalse();
    mvc.perform(post("/webhooks/hubspot").contentType("application/json").content(body))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void webhookDeduplicatesRetriesButNotDistinctObjects() throws Exception {
    install("tenant-a", 1);
    String one = event(1, 7, 10);
    webhook("[" + one + "]").andExpect(jsonPath("$.accepted").value(1));
    webhook("[" + one.substring(0, one.length() - 1) + ",\"attemptNumber\":2}]")
        .andExpect(jsonPath("$.accepted").value(0));
    webhook("[" + event(1, 7, 11) + "]").andExpect(jsonPath("$.accepted").value(1));
    assertThat(store.db().queryForObject("SELECT COUNT(*) FROM webhook_inbox", Integer.class))
        .isEqualTo(2);
  }

  @Test
  void webhookBatchIsAtomicAndUnknownPortalIsIgnored() throws Exception {
    install("tenant-a", 1);
    webhook("[" + event(1, 7, 10) + ",{}]").andExpect(status().isBadRequest());
    assertThat(store.db().queryForObject("SELECT COUNT(*) FROM webhook_inbox", Integer.class))
        .isZero();
    webhook("[" + event(99, 7, 10) + "]").andExpect(jsonPath("$.accepted").value(0));
  }

  @Test
  void eventWorkerFetchesCurrentContactInsteadOfApplyingOldPayload() throws Exception {
    install("tenant-a", 1);
    webhook("[" + event(1, 7, 10) + "]").andExpect(status().isOk());
    reply(200, contact("10", "Latest", "+46701234567"));
    hooks.process();
    assertThat(store.contacts("tenant-a").get(0).get("first_name")).isEqualTo("Latest");
    assertThat(store.db().queryForObject("SELECT status FROM webhook_inbox", String.class))
        .isEqualTo("DONE");
  }

  @Test
  void missingRemoteContactRemovesOnlyTenantScopedCache() throws Exception {
    install("tenant-a", 1);
    store.upsert("tenant-a", json(contact("10", "A", "+46701234567")));
    store.upsert("tenant-b", json(contact("10", "B", "+46701234567")));
    webhook("[" + event(1, 7, 10) + "]");
    reply(404, "{}");
    hooks.process();
    assertThat(store.contacts("tenant-a")).isEmpty();
    assertThat(store.contacts("tenant-b")).hasSize(1);
  }

  @Test
  void failedEventsBackOffAndCanBeRequeuedOnlyByOwningTenant() throws Exception {
    install("tenant-a", 1);
    webhook("[" + event(1, 7, 10) + "]");
    for (int i = 0; i < 5; i++) {
      store.db().update("UPDATE webhook_inbox SET next_attempt=0");
      reply(503, "{}");
      hooks.process();
    }
    assertThat(store.db().queryForObject("SELECT status FROM webhook_inbox", String.class))
        .isEqualTo("FAILED");
    mvc.perform(post("/api/events/retry").with(user("tenant-b")).with(csrf()))
        .andExpect(status().isNoContent());
    assertThat(store.db().queryForObject("SELECT status FROM webhook_inbox", String.class))
        .isEqualTo("FAILED");
    mvc.perform(post("/api/events/retry").with(user("tenant-a")).with(csrf()))
        .andExpect(status().isNoContent());
    assertThat(store.db().queryForObject("SELECT status FROM webhook_inbox", String.class))
        .isEqualTo("PENDING");
  }
}
