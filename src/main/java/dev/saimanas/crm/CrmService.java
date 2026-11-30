package dev.saimanas.crm;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

@Service
class CrmService {
  final Store store;
  final HubSpot hub;

  CrmService(Store store, HubSpot hub) {
    this.store = store;
    this.hub = hub;
  }

  synchronized JsonNode request(String tenant, Function<String, JsonNode> action) {
    var i = store.installation(tenant);
    if (i.expires() < System.currentTimeMillis() + 30000) {
      store.saveTokens(tenant, hub.refresh(i.refresh()), i.refresh());
      i = store.installation(tenant);
    }
    try {
      return action.apply(i.access());
    } catch (HttpClientErrorException.Unauthorized ex) {
      store.saveTokens(tenant, hub.refresh(i.refresh()), i.refresh());
      return action.apply(store.installation(tenant).access());
    }
  }

  synchronized int sync(String tenant) {
    int count = 0;
    String after = null;
    Set<String> seen = new HashSet<>();
    do {
      String cursor = after;
      JsonNode page = request(tenant, t -> hub.list(t, cursor));
      if (!page.path("results").isArray()) throw new Api.Problem(502, "Malformed CRM response");
      for (JsonNode row : page.path("results")) {
        store.upsert(tenant, row);
        count++;
      }
      after = page.path("paging").path("next").path("after").asText(null);
      if (after != null && (!seen.add(after) || seen.size() > 1000))
        throw new Api.Problem(502, "Invalid or excessive CRM pagination");
    } while (after != null);
    return count;
  }

  synchronized JsonNode update(String tenant, String id, Map<String, String> values) {
    JsonNode row = request(tenant, t -> hub.update(t, id, values));
    store.upsert(tenant, row);
    return row;
  }

  synchronized void refreshContact(String tenant, String id) {
    try {
      store.upsert(tenant, request(tenant, t -> hub.get(t, id)));
    } catch (HttpClientErrorException.NotFound ex) {
      store.db().update("DELETE FROM contacts WHERE tenant=? AND contact_id=?", tenant, id);
    }
  }
}
