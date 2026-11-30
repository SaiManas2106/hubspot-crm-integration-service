package dev.saimanas.crm;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;

@RestController
class Api {
  final Store store;
  final CrmService service;

  Api(Store s, CrmService c) {
    store = s;
    service = c;
  }

  @GetMapping("/health")
  Map<String, String> health() {
    store.db().queryForObject("SELECT 1", Integer.class);
    return Map.of("status", "UP");
  }

  @GetMapping("/api/csrf")
  Map<String, String> csrf(CsrfToken token) {
    return Map.of("header", token.getHeaderName(), "token", token.getToken());
  }

  @GetMapping("/api/status")
  Map<String, Object> status(Principal p) {
    var rows =
        store.db().queryForList("SELECT portal_id FROM installations WHERE tenant=?", p.getName());
    return Map.of(
        "tenant",
        p.getName(),
        "connected",
        !rows.isEmpty(),
        "portal",
        rows.isEmpty() ? 0 : rows.get(0).get("portal_id"));
  }

  @GetMapping("/api/contacts")
  Object contacts(Principal p) {
    return store.contacts(p.getName());
  }

  @PostMapping("/api/sync")
  Object sync(Principal p) {
    return Map.of("synchronized", service.sync(p.getName()));
  }

  record Update(
      @NotEmpty @Size(max = 5)
          Map<
                  @Pattern(regexp = "firstname|lastname|email|phone|mobilephone") String,
                  @NotNull @Size(max = 320) String>
              properties) {}

  @PatchMapping("/api/contacts/{id}")
  Object update(Principal p, @PathVariable String id, @Valid @RequestBody Update input) {
    if (!id.matches("[0-9]{1,30}")) throw new Problem(400, "Invalid contact identifier");
    return service.update(p.getName(), id, input.properties());
  }

  record Call(@NotBlank @Pattern(regexp = "[+0-9 ().-]{8,40}") String phone) {}

  @PostMapping("/api/calls/simulate")
  Object call(Principal p, @Valid @RequestBody Call input) {
    var matches = store.match(p.getName(), input.phone());
    return Map.of(
        "simulated",
        true,
        "outcome",
        matches.size() == 1 ? "MATCH" : matches.isEmpty() ? "NOT_FOUND" : "AMBIGUOUS",
        "matches",
        matches);
  }

  @GetMapping("/api/events")
  Object events(Principal p) {
    return store
        .db()
        .queryForList(
            "SELECT status,COUNT(*) AS total FROM webhook_inbox WHERE tenant=? GROUP BY status",
            p.getName());
  }

  @ResponseStatus(HttpStatus.NO_CONTENT)
  @PostMapping("/api/events/retry")
  void retry(Principal p) {
    store
        .db()
        .update(
            "UPDATE webhook_inbox SET status='PENDING',attempts=0,next_attempt=0 WHERE tenant=? AND status='FAILED'",
            p.getName());
  }

  static class Problem extends RuntimeException {
    final int status;

    Problem(int status, String message) {
      super(message);
      this.status = status;
    }
  }
}

@RestControllerAdvice
class Errors {
  @ExceptionHandler(Api.Problem.class)
  ResponseEntity<?> problem(Api.Problem e) {
    return ResponseEntity.status(e.status).body(Map.of("error", e.getMessage()));
  }

  @ExceptionHandler(RestClientException.class)
  ResponseEntity<?> upstream(RestClientException e) {
    return ResponseEntity.status(502)
        .body(
            Map.of(
                "error", "CRM request failed. Check configuration, permissions or retry later."));
  }

  @ExceptionHandler(org.springframework.dao.DataAccessException.class)
  ResponseEntity<?> database(Exception e) {
    return ResponseEntity.status(409)
        .body(Map.of("error", "Storage conflict. Check the installation or retry."));
  }

  @ExceptionHandler(com.fasterxml.jackson.core.JsonProcessingException.class)
  ResponseEntity<?> json(Exception e) {
    return ResponseEntity.badRequest().body(Map.of("error", "Invalid JSON"));
  }
}
