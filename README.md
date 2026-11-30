# CRM Call Bridge

[![verify](https://github.com/SaiManas2106/hubspot-crm-integration-service/actions/workflows/ci.yml/badge.svg)](https://github.com/SaiManas2106/hubspot-crm-integration-service/actions/workflows/ci.yml)

A personal Java/Spring Boot integration project connecting a communication-style workflow to HubSpot CRM. Synchronize contacts, update selected fields, receive signed CRM events and match a **simulated** incoming caller to a tenant's contacts.

**This is portfolio work, not professional CRM employment or a Telavox integration.** Calls and the local CRM fixture are synthetic. The HubSpot HTTP adapter is implemented and exercised against an HTTP fixture. A live HubSpot installation requires your own OAuth application, client credentials and developer test account; no live account validation is claimed.

## What works

| Area | Implementation |
| --- | --- |
| Java/backend | Java 17, Spring Boot 3.5.8, REST endpoints and input validation |
| HubSpot | OAuth authorization URL/callback, contact pagination, contact PATCH updates |
| Identity | Session-bound, expiring, single-use OAuth state; refresh on expiry and one refresh/retry on 401 |
| Token storage | AES-256-GCM encryption with tenant-bound additional authenticated data |
| Tenant boundaries | Server-side authenticated operator selects tenant; no caller-supplied tenant ID. Unique CRM portal ownership |
| Webhooks | Configured v3 HMAC/timestamp validation or explicit legacy v1 mode; durable deduplicated inbox |
| Failure handling | Background contact re-fetch, bounded retries/backoff and tenant-scoped failed-event requeue |
| Caller workflow | Exact normalized international-number matching; explicit no-match and ambiguous results |
| Data | Persistent H2 for local use; PostgreSQL Compose deployment and PostgreSQL CI |
| Interface | Small JavaScript console, labels, keyboard focus, loading/errors and safe text rendering |
| Quality | 24 integration tests, packaged-app HTTP smoke test, GitHub Actions and non-root Docker image |

## Try it without HubSpot credentials

Requirements: Java 17+, Maven 3.9+, Python 3.10+ and PowerShell on Windows.

```powershell
mvn verify
.\scripts\run-demo.ps1
```

Open **http://localhost:8080**. Click **Sign in to your tenant**, use `tenant-a` and `local-demo-password-a`, then return to the console.

1. Click **Connect HubSpot**. In this demo it visits the local synthetic CRM fixture and returns through the real application callback.
2. Return to the console, click **Synchronize contacts**, then **Show contacts**.
3. Simulate a call from `+46701234567` to find Ada Example.
4. Update contact `101` and confirm the changed first name appears in the contacts list.

The demo has one synthetic CRM portal. `tenant-b` can sign in using `local-demo-password-b` but cannot install that same portal or see tenant-a's contacts. Demo passwords and the all-zero demo encryption key are deliberately public fixtures; do not use them with real accounts. Local demo data persists under ignored `data/demo*`. Stop the application with Ctrl+C.

Run the independent smoke test after packaging, with port 8080 free:

```powershell
python scripts/smoke.py
```

It starts the packaged JAR and local CRM fixture, runs OAuth callback, synchronization, PATCH, caller matching, signed duplicate events, background processing and tenant-isolation checks over loopback HTTP, then stops both processes.

## Connect a real HubSpot developer test account

1. Create a HubSpot OAuth app and a developer test account. Request `oauth`, `crm.objects.contacts.read` and `crm.objects.contacts.write`.
2. Configure the exact redirect URI `http://localhost:8080/oauth/callback` for local development, or your HTTPS deployment's callback URL.
3. Set the environment variables listed in `.env.example`. The application does not load `.env` directly when launched with Java; export variables in your shell. Docker Compose loads the file for you.
4. Generate a random 32-byte encryption key and separate operator passwords. Keep the key stable across restarts or existing tokens cannot be decrypted. Never put actual secrets into Git.
5. Start the service, sign in as the intended tenant and choose **Connect HubSpot**. The browser visits HubSpot's consent screen. After callback, synchronize contacts.
6. To test webhooks, configure a public HTTPS receiver URL ending exactly in `/webhooks/hubspot`, subscribe to contact creation, deletion and relevant property-change events, and set `HUBSPOT_WEBHOOK_URL` to that exact URL. Configure `HUBSPOT_SIGNATURE_VERSION` to match the delivery type: `v3` for HMAC/timestamp validation, or explicit `v1` for legacy CRM subscriptions. There is no unsigned fallback or auto-downgrade.
7. Change a test contact in HubSpot and inspect `/api/events` and `/api/contacts`. The worker fetches current CRM state rather than applying possibly stale event property values.

Sample random key generation in PowerShell:

```powershell
$bytes = New-Object byte[] 32
[System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
$env:TOKEN_ENCRYPTION_KEY = [Convert]::ToBase64String($bytes)
```

For Docker, copy `.env.example` to `.env`, replace every placeholder and fill in the HubSpot credentials, then:

```sh
docker compose up --build
```

The app is exposed on loopback only. PostgreSQL is not exposed to the host. A reverse proxy with HTTPS and secure cookies is required for a real deployment; never transmit Basic credentials over plain HTTP outside localhost. This lab uses two configured operator accounts, not an enterprise identity service.

## Architecture

```mermaid
flowchart LR
  Operator[Authenticated tenant operator] --> UI[JavaScript console]
  UI --> API[Spring Boot API]
  API --> OAuth[OAuth state and token refresh]
  OAuth --> Vault[AES-GCM token vault]
  API --> Adapter[HubSpot HTTP adapter]
  Adapter --> CRM[HubSpot or synthetic local fixture]
  CRM --> Receiver[Signature-checked webhook receiver]
  Receiver --> Inbox[(Durable inbox)]
  Inbox --> Worker[Single-instance retry worker]
  Worker --> Adapter
  Adapter --> Cache[(Tenant-scoped contacts)]
  API --> Cache
```

The database contains installations, contact snapshots and webhook processing metadata. Tokens never appear in application responses. Tenant ownership comes from the authenticated principal, not the request body. Each HubSpot portal can belong to only one tenant, and reconnecting a tenant to a different portal is rejected instead of silently mixing datasets.

## API

All `/api/*` and `/oauth/*` routes require Basic authentication. For mutations, first fetch `/api/csrf`, retain its session cookie and send the returned header/token. The browser console does this automatically.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/health` | Database connectivity probe |
| GET | `/api/status` | Current tenant/installation status |
| GET | `/api/csrf` | CSRF token for current browser session |
| GET | `/oauth/start` | Return authorization URL and bind random state to session and tenant |
| GET | `/oauth/callback` | Validate/consume state, exchange code, encrypt tokens |
| POST | `/api/sync` | Fetch all paginated contacts into this tenant's cache |
| GET | `/api/contacts` | This tenant's cached contact summaries |
| PATCH | `/api/contacts/{id}` | Write allowed contact fields to HubSpot and refresh cache |
| POST | `/api/calls/simulate` | Match an international caller number against this tenant's cache |
| GET | `/api/events` | This tenant's processing totals by status |
| POST | `/api/events/retry` | Requeue this tenant's failed events |
| POST | `/webhooks/hubspot` | Public receiver requiring configured signature verification |

Update body:

```json
{"properties":{"firstname":"Ada","phone":"+46701234567"}}
```

Simulation body:

```json
{"phone":"+46 70 123 45 67"}
```

Multiple contacts with the same number produce `AMBIGUOUS`, never an arbitrary first match. National numbers without a country prefix are rejected rather than guessed. Synchronization is an upsert, not an authoritative snapshot replacement; removals are handled by event-driven re-fetch returning 404.

## Reliability and scope

- The webhook inbox insertion is transactional. A malformed batch rolls back instead of half-acknowledging it.
- Deduplication uses portal, subscription, event, object, event time and property fields. HubSpot event IDs alone are not assumed globally unique. Delivery attempt number is excluded so retries remain duplicates.
- Valid requests are acknowledged after durable insertion, before fetching CRM data. Worker failures back off and stop after five attempts. Operators can requeue their own failed events.
- Every event re-fetches current CRM state, including deletion notifications. An old event cannot restore an old payload. A 404 removes only that tenant's cached record.
- Pagination cursor encoding and real HTTP PATCH are covered by HTTP-fixture tests. Upstream calls have connect/read timeouts. Manual requests return redacted upstream errors without an automatic retry storm on 429.
- Designed for **one application instance**, with synchronized contact/refresh operations. Horizontal scaling requires distributed job claiming, refresh locking and database-safe concurrent upserts. There is no claim of high-throughput production readiness.
- Basic operator authentication is a local integration boundary. OIDC, SCIM, Entra, Okta, BankID, Salesforce and Dynamics are not implemented. No real telephony, customer traffic or live CRM deployment is claimed.
- Add request-size limits at the reverse proxy, secret rotation, retention/deletion policies, production telemetry and uninstall/revocation lifecycle handling before real deployment. Event history currently has no retention task. There is no automated disconnect endpoint.

## Verification

`mvn verify` runs 24 tests through Spring Security, MockMvc, the real HubSpot HTTP client and a loopback HTTP provider fixture. The same suite uses H2 locally and PostgreSQL when `TEST_DB_URL`, `TEST_DB_USER` and `TEST_DB_PASSWORD` are set. GitHub Actions supplies PostgreSQL, packages the app, runs the HTTP smoke test and builds the Docker image.

Tests cover OAuth state replay/expiry/tenant binding, authentication, CSRF, tenant isolation, portal ownership, encrypted tokens, pagination, PATCH validation, token expiry/rotation, 401 recovery, safe rate-limit errors, signed/tampered webhooks, duplicate identities, atomic batch insertion, current-state refresh, scoped deletion and failed-event recovery.

See [AI-assisted development and review](docs/AI_DEVELOPMENT.md) and [operating guide](docs/RUNBOOK.md).

## References

- [HubSpot OAuth v3 token management](https://developers.hubspot.com/docs/api-reference/legacy/authentication/manage-oauth-tokens)
- [HubSpot contacts API](https://developers.hubspot.com/docs/api-reference/legacy/crm/objects/contacts/guide)
- [HubSpot request signatures](https://developers.hubspot.com/docs/apps/developer-platform/build-apps/authentication/request-validation)
- [Legacy CRM webhook signature selection](https://developers.hubspot.com/docs/apps/legacy-apps/authentication/validating-requests)

MIT licensed. Built with AI assistance, with implementation boundaries and verification recorded in this repository.
