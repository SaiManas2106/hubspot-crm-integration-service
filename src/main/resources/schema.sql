CREATE TABLE IF NOT EXISTS installations (
 tenant VARCHAR(80) PRIMARY KEY, portal_id BIGINT NOT NULL UNIQUE,
 access_token TEXT NOT NULL, refresh_token TEXT NOT NULL, expires_at BIGINT NOT NULL);
CREATE TABLE IF NOT EXISTS contacts (
 tenant VARCHAR(80) NOT NULL, contact_id VARCHAR(80) NOT NULL,
 first_name VARCHAR(255), last_name VARCHAR(255), email VARCHAR(320),
 phone VARCHAR(80), mobile VARCHAR(80), updated_at BIGINT NOT NULL,
 PRIMARY KEY(tenant,contact_id));
CREATE TABLE IF NOT EXISTS webhook_inbox (
 event_key VARCHAR(64) PRIMARY KEY, tenant VARCHAR(80) NOT NULL,
 object_id VARCHAR(80) NOT NULL, event_type VARCHAR(120) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PENDING', attempts INT NOT NULL DEFAULT 0,
 next_attempt BIGINT NOT NULL DEFAULT 0);
CREATE INDEX IF NOT EXISTS inbox_status ON webhook_inbox(status,next_attempt);
