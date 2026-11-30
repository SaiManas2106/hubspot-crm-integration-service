package dev.saimanas.crm;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.*;

@Component
class HubSpot {
  private final RestClient rest;
  private final String base, tokenUrl, id, secret, redirect;

  HubSpot(
      RestClient.Builder builder,
      @Value("${hubspot.api-base}") String base,
      @Value("${hubspot.token-url}") String tokenUrl,
      @Value("${hubspot.client-id}") String id,
      @Value("${hubspot.client-secret}") String secret,
      @Value("${hubspot.redirect-uri}") String redirect) {
    var f =
        new JdkClientHttpRequestFactory(
            java.net.http.HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .build());
    f.setReadTimeout(java.time.Duration.ofSeconds(10));
    this.rest = builder.requestFactory(f).build();
    this.base = base;
    this.tokenUrl = tokenUrl;
    this.id = id;
    this.secret = secret;
    this.redirect = redirect;
  }

  JsonNode exchange(String code) {
    return token("authorization_code", "code", code);
  }

  JsonNode refresh(String refresh) {
    return token("refresh_token", "refresh_token", refresh);
  }

  private JsonNode token(String grant, String key, String value) {
    var body = new LinkedMultiValueMap<String, String>();
    body.add("grant_type", grant);
    body.add("client_id", id);
    body.add("client_secret", secret);
    body.add(key, value);
    if (grant.equals("authorization_code")) body.add("redirect_uri", redirect);
    return rest.post()
        .uri(tokenUrl)
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .body(body)
        .retrieve()
        .body(JsonNode.class);
  }

  JsonNode list(String token, String after) {
    return rest.get()
        .uri(
            java.net.URI.create(
                base
                    + "/crm/v3/objects/contacts?limit=100&properties=firstname,lastname,email,phone,mobilephone"
                    + (after == null
                        ? ""
                        : "&after="
                            + java.net.URLEncoder.encode(
                                after, java.nio.charset.StandardCharsets.UTF_8))))
        .headers(h -> h.setBearerAuth(token))
        .retrieve()
        .body(JsonNode.class);
  }

  JsonNode get(String token, String contactId) {
    return rest.get()
        .uri(
            base
                + "/crm/v3/objects/contacts/{id}?properties=firstname,lastname,email,phone,mobilephone",
            contactId)
        .headers(h -> h.setBearerAuth(token))
        .retrieve()
        .body(JsonNode.class);
  }

  JsonNode update(String token, String contactId, Map<String, String> values) {
    return rest.patch()
        .uri(base + "/crm/v3/objects/contacts/{id}", contactId)
        .headers(h -> h.setBearerAuth(token))
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("properties", values))
        .retrieve()
        .body(JsonNode.class);
  }
}
