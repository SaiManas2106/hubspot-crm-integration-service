package dev.saimanas.crm;

import jakarta.servlet.http.HttpSession;
import java.security.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
class OAuth {
  private final HubSpot hub;
  private final Store store;
  private final String id, secret, authorize, redirect;

  record Pending(String state, String tenant, long expiry) implements java.io.Serializable {}

  OAuth(
      HubSpot hub,
      Store store,
      @Value("${hubspot.client-id}") String id,
      @Value("${hubspot.client-secret}") String secret,
      @Value("${hubspot.authorize-url}") String authorize,
      @Value("${hubspot.redirect-uri}") String redirect) {
    this.hub = hub;
    this.store = store;
    this.id = id;
    this.secret = secret;
    this.authorize = authorize;
    this.redirect = redirect;
  }

  @GetMapping("/oauth/start")
  Map<String, String> start(Principal user, HttpSession session) {
    if (id.isBlank() || secret.isBlank())
      throw new Api.Problem(409, "Configure your HubSpot OAuth app first");
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    session.setAttribute(
        "oauth", new Pending(state, user.getName(), System.currentTimeMillis() + 300000));
    String url =
        UriComponentsBuilder.fromUriString(authorize)
            .queryParam("client_id", id)
            .queryParam("redirect_uri", redirect)
            .queryParam("scope", "oauth crm.objects.contacts.read crm.objects.contacts.write")
            .queryParam("state", state)
            .build()
            .encode()
            .toUriString();
    return Map.of("authorizationUrl", url);
  }

  @GetMapping("/oauth/callback")
  Map<String, String> callback(
      @RequestParam String state, @RequestParam String code, Principal user, HttpSession session) {
    Pending p;
    synchronized (session) {
      p = (Pending) session.getAttribute("oauth");
      session.removeAttribute("oauth");
    }
    if (p == null
        || p.expiry() < System.currentTimeMillis()
        || !p.tenant().equals(user.getName())
        || !MessageDigest.isEqual(
            p.state().getBytes(java.nio.charset.StandardCharsets.UTF_8),
            state.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
      throw new Api.Problem(400, "Invalid or expired OAuth state");
    store.saveTokens(user.getName(), hub.exchange(code), null);
    return Map.of("status", "connected", "next", "Return to / and synchronize contacts");
  }
}
