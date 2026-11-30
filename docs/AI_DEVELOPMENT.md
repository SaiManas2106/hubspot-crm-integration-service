# AI-assisted development and review

This personal project was developed with Codex assistance. It is not evidence of prior employment administering CRM products. The service and tests were written for this repository, then compiled and exercised before publication.

## Concrete issues found during verification

1. The first HTTP client implementation used `HttpURLConnection`, which is unsuitable for PATCH. It was replaced with Spring's JDK HTTP client request factory. A test now sends a real PATCH to the local HTTP fixture and checks the updated cached contact.
2. The first pagination implementation pre-encoded a cursor and passed it to a URI-template API that encoded it again. The test received `%252F` instead of `%2F`. Constructing the encoded `URI` once fixes the issue, with a cursor containing both `/` and `+` as regression coverage.
3. The first webhook receiver read headers through a case-sensitive map. Canonical and lowercase header spellings did not agree. It now uses `HttpHeaders`, and the tests send standard mixed-case HubSpot headers.
4. Database access through a Spring repository proxy exposed an uninitialized proxy field when another bean accessed it directly. Calls now go through the repository's accessor method.
5. H2's PostgreSQL mode did not accept the original targeted conflict syntax. The inbox uses the portable `ON CONFLICT DO NOTHING` form, while contact/token upserts use the explicitly documented single-instance update/insert approach.
6. During image review, the non-root runtime user needed a writable directory for the default H2 database. The image now explicitly creates and assigns that directory. CI starts the image, checks database-backed health and authenticated status, and verifies its configured non-root UID.

## Checks before accepting generated code

- Match OAuth token parameters, scopes, contact endpoints and signature handling to the provider documentation linked in the README.
- Inspect identity boundaries. OAuth state is bound to the browser session and authenticated tenant. CRM portal ownership is unique, and no contact endpoint accepts a tenant selector.
- Check failure behaviour, not just successful requests. Expired tokens, duplicate delivery, invalid signatures, malformed batches, 404s, ambiguous caller matches and failed jobs have explicit tests.
- Run the packaged app separately over HTTP against a synthetic provider, in addition to the Spring integration suite.
- Keep credentials and databases out of Git. Public demo values are explicitly synthetic and must not be used with real accounts.
- Read the remaining limitations. Passing fixture tests is not equivalent to a live HubSpot OAuth installation or production operations experience.
