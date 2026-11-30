package dev.saimanas.crm;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class Store {
  final JdbcTemplate db;
  final Vault vault;

  Store(JdbcTemplate db, Vault vault) {
    this.db = db;
    this.vault = vault;
  }

  JdbcTemplate db() {
    return db;
  }

  record Installation(String tenant, long portal, String access, String refresh, long expires) {}

  Installation installation(String tenant) {
    return db
        .query(
            "SELECT * FROM installations WHERE tenant=?",
            (r, n) ->
                new Installation(
                    tenant,
                    r.getLong("portal_id"),
                    vault.decrypt(tenant, r.getString("access_token")),
                    vault.decrypt(tenant, r.getString("refresh_token")),
                    r.getLong("expires_at")),
            tenant)
        .stream()
        .findFirst()
        .orElseThrow(() -> new Api.Problem(409, "Connect HubSpot first"));
  }

  @Transactional
  synchronized void saveTokens(String tenant, JsonNode json, String oldRefresh) {
    long portal = json.path("hub_id").asLong(0);
    String access = json.path("access_token").asText("");
    String refresh = json.path("refresh_token").asText(oldRefresh);
    if (portal <= 0
        || access.isBlank()
        || refresh == null
        || refresh.isBlank()
        || json.path("expires_in").asLong() <= 0)
      throw new Api.Problem(502, "Incomplete OAuth response");
    var owners =
        db.queryForList("SELECT tenant FROM installations WHERE portal_id=?", String.class, portal);
    if (!owners.isEmpty() && !owners.get(0).equals(tenant))
      throw new Api.Problem(409, "CRM account already belongs to another tenant");
    var existing =
        db.queryForList("SELECT portal_id FROM installations WHERE tenant=?", Long.class, tenant);
    if (!existing.isEmpty() && existing.get(0) != portal)
      throw new Api.Problem(409, "Disconnect before changing CRM accounts");
    long expiry = System.currentTimeMillis() + json.path("expires_in").asLong() * 1000;
    String accessEncrypted = vault.encrypt(tenant, access),
        refreshEncrypted = vault.encrypt(tenant, refresh);
    int changed =
        db.update(
            "UPDATE installations SET access_token=?,refresh_token=?,expires_at=? WHERE tenant=?",
            accessEncrypted,
            refreshEncrypted,
            expiry,
            tenant);
    if (changed == 0)
      db.update(
          "INSERT INTO installations(tenant,portal_id,access_token,refresh_token,expires_at) VALUES(?,?,?,?,?)",
          tenant,
          portal,
          accessEncrypted,
          refreshEncrypted,
          expiry);
  }

  synchronized void upsert(String tenant, JsonNode row) {
    String id = row.path("id").asText();
    if (!id.matches("[0-9]+")) throw new Api.Problem(502, "Invalid CRM contact identifier");
    var p = row.path("properties");
    Object[] values = {
      p.path("firstname").asText(""),
      p.path("lastname").asText(""),
      p.path("email").asText(""),
      normalize(p.path("phone").asText("")),
      normalize(p.path("mobilephone").asText("")),
      System.currentTimeMillis(),
      tenant,
      id
    };
    int changed =
        db.update(
            "UPDATE contacts SET first_name=?,last_name=?,email=?,phone=?,mobile=?,updated_at=? WHERE tenant=? AND contact_id=?",
            values);
    if (changed == 0)
      db.update(
          "INSERT INTO contacts(first_name,last_name,email,phone,mobile,updated_at,tenant,contact_id) VALUES(?,?,?,?,?,?,?,?)",
          values);
  }

  List<Map<String, Object>> contacts(String tenant) {
    return db.queryForList(
        "SELECT contact_id,first_name,last_name,email,phone,mobile FROM contacts WHERE tenant=? ORDER BY contact_id",
        tenant);
  }

  List<Map<String, Object>> match(String tenant, String phone) {
    String normalized = normalize(phone);
    if (!normalized.matches("[+][1-9][0-9]{7,14}"))
      throw new Api.Problem(400, "Use an international phone number beginning with +");
    return db.queryForList(
        "SELECT contact_id,first_name,last_name,email FROM contacts WHERE tenant=? AND (phone=? OR mobile=?) ORDER BY contact_id",
        tenant,
        normalized,
        normalized);
  }

  static String normalize(String s) {
    return s.replaceAll("[\\s().-]", "");
  }
}
