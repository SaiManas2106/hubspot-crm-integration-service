# Operating guide

## A caller has no match

Check that the intended tenant is connected and that `/api/sync` completed. Use an international number with `+` and country code. The service only removes formatting characters; it does not guess countries. Inspect whether the source uses phone or mobilephone. If several records match, resolve the duplicate in the CRM rather than presenting a random contact.

## Synchronization fails

Check the installation status and the app's contact-read scope. A 401 triggers one refresh and retry. A persistent authorization failure needs review of consent/revocation and credentials. A 429 should be retried later, respecting provider limits. Do not retry repeatedly or paste tokens into a ticket. Synchronization is paginated and may leave already fetched records current if a later page fails. Rerunning safely upserts them.

## Webhook rejected

Verify the configured signature mode against the app's delivery type. Confirm that the public URL and `HUBSPOT_WEBHOOK_URL` are identical, including scheme, path and trailing slash. This lab disallows query strings or percent encoding in the receiver URL. Confirm server time is correct for v3 timestamps. Changing or reserializing the body invalidates the signature. Never turn verification off as a workaround.

## Event stays pending or becomes failed

Use `/api/events` while authenticated to the owning tenant. The worker retries with backoff and stops after five attempts. Check HubSpot availability, scopes, installation and the contact identifier. After correcting the cause, POST `/api/events/retry` with CSRF protection. This requeues only the authenticated tenant's failed events. Do not manually mark an event done to silence it.

## Restart and recovery

Keep the database volume and encryption key. Restarting with a different key makes existing tokens unreadable. A pending inbox survives an application restart. The worker may reprocess an event if the process stops after refreshing the contact but before marking it done; refreshing current state is intentionally idempotent. Do not run multiple app replicas with the current worker.

## Access and personal data

Use synthetic contacts in demonstrations. Restrict PostgreSQL and back it up with encryption. Rotate operator credentials and replace the demo key before connecting a real account. Passwords and refresh tokens must not enter logs, screenshots or Git. Local fixture data and operator authentication are for development, not customer identity management. Add explicit data retention and unlink/revocation procedures before production use.
