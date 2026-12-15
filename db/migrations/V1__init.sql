-- Invoxa / Agentic Document Intelligence - initial schema (PostgreSQL 13+)
-- Applied by docagent.persist.Migrator inside one transaction and recorded in schema_version.
-- Lists (escalations, evidence lines, ...) are stored as JSON arrays in TEXT columns.

CREATE TABLE documents (
    doc_id          VARCHAR(120) PRIMARY KEY,
    source          VARCHAR(500) NOT NULL,
    content_hash    CHAR(64),
    first_seen_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_documents_hash ON documents (content_hash);

CREATE TABLE document_metadata (
    doc_id   VARCHAR(120) NOT NULL REFERENCES documents (doc_id) ON DELETE CASCADE,
    meta_key VARCHAR(80)  NOT NULL,
    value    TEXT         NOT NULL,
    PRIMARY KEY (doc_id, meta_key)
);

CREATE TABLE processing_results (
    doc_id         VARCHAR(120) PRIMARY KEY REFERENCES documents (doc_id) ON DELETE CASCADE,
    doc_type       VARCHAR(40)  NOT NULL,
    policy         VARCHAR(120) NOT NULL,
    status         VARCHAR(20)  NOT NULL CHECK (status IN ('APPROVED', 'NEEDS_REVIEW', 'REJECTED')),
    rejection      TEXT,
    escalations    TEXT         NOT NULL,
    flags          TEXT         NOT NULL,
    notes          TEXT         NOT NULL,
    worker         VARCHAR(60)  NOT NULL,
    cost_millis    BIGINT       NOT NULL,
    elapsed_millis BIGINT       NOT NULL,
    processed_at   TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_results_status ON processing_results (status);
CREATE INDEX idx_results_processed_at ON processing_results (processed_at DESC);

CREATE TABLE extracted_fields (
    field_id    BIGSERIAL PRIMARY KEY,
    doc_id      VARCHAR(120) NOT NULL REFERENCES documents (doc_id) ON DELETE CASCADE,
    name        VARCHAR(80)  NOT NULL,
    field_type  VARCHAR(20)  NOT NULL,
    raw_text    TEXT         NOT NULL,
    value_text  TEXT         NOT NULL,
    confidence  NUMERIC(5,4) NOT NULL CHECK (confidence >= 0 AND confidence <= 1),
    tool        VARCHAR(40)  NOT NULL,
    UNIQUE (doc_id, name)
);
CREATE INDEX idx_fields_name_value ON extracted_fields (name, value_text);

CREATE TABLE evidence (
    field_id BIGINT  PRIMARY KEY REFERENCES extracted_fields (field_id) ON DELETE CASCADE,
    page     INTEGER NOT NULL CHECK (page >= 1),
    line     INTEGER NOT NULL CHECK (line >= 1),
    snippet  TEXT    NOT NULL
);

CREATE TABLE events (
    event_id       VARCHAR(80) PRIMARY KEY,
    event_type     VARCHAR(40) NOT NULL,
    status         VARCHAR(20) NOT NULL,
    detail         TEXT        NOT NULL,
    correlation_id VARCHAR(200),
    updated_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_events_updated ON events (updated_at DESC);

CREATE TABLE anomalies (
    anomaly_id            VARCHAR(200) PRIMARY KEY,
    doc_id                VARCHAR(120) NOT NULL,
    anomaly_type          VARCHAR(40)  NOT NULL,
    severity              VARCHAR(10)  NOT NULL CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
    description           TEXT         NOT NULL,
    evidence              TEXT         NOT NULL,
    related_docs          TEXT         NOT NULL,
    detection_source      VARCHAR(80)  NOT NULL,
    investigation_status  VARCHAR(30)  NOT NULL,
    investigation_summary TEXT,
    detected_at           TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_anomalies_doc ON anomalies (doc_id);
CREATE INDEX idx_anomalies_severity ON anomalies (severity);

CREATE TABLE review_tasks (
    task_id    BIGSERIAL PRIMARY KEY,
    doc_id     VARCHAR(120) NOT NULL,
    source     VARCHAR(500) NOT NULL,
    reasons    TEXT         NOT NULL,
    status     VARCHAR(30)  NOT NULL CHECK (status IN ('OPEN', 'APPROVED', 'REJECTED', 'CLARIFICATION_REQUESTED')),
    created_at TIMESTAMPTZ  NOT NULL,
    decided_at TIMESTAMPTZ,
    reviewer   VARCHAR(120),
    comment    TEXT
);
-- at most one open task per document (makes "open a task" idempotent across restarts)
CREATE UNIQUE INDEX uq_review_open_per_doc ON review_tasks (doc_id) WHERE status = 'OPEN';
CREATE INDEX idx_review_status ON review_tasks (status, created_at);

CREATE TABLE audit_records (
    record_id  BIGSERIAL PRIMARY KEY,
    session_id VARCHAR(40)  NOT NULL,
    seq        BIGINT       NOT NULL,
    at         TIMESTAMPTZ  NOT NULL,
    doc_id     VARCHAR(120) NOT NULL,
    actor      VARCHAR(80)  NOT NULL,
    kind       VARCHAR(60)  NOT NULL,
    detail     TEXT         NOT NULL,
    UNIQUE (session_id, seq)
);
CREATE INDEX idx_audit_doc ON audit_records (doc_id);
CREATE INDEX idx_audit_at ON audit_records (at DESC);

CREATE TABLE notification_history (
    notification_id BIGSERIAL PRIMARY KEY,
    doc_id          VARCHAR(120) NOT NULL,
    kind            VARCHAR(30)  NOT NULL,
    priority        VARCHAR(10)  NOT NULL,
    channel         VARCHAR(30)  NOT NULL,
    outcome         VARCHAR(20)  NOT NULL,
    subject         TEXT         NOT NULL,
    dedup_key       VARCHAR(300) NOT NULL,
    at              TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_notifications_at ON notification_history (at DESC);

CREATE TABLE contract_records (
    doc_id            VARCHAR(120) PRIMARY KEY,
    contract_id       VARCHAR(120),
    source            VARCHAR(500) NOT NULL,
    party_a           TEXT,
    party_b           TEXT,
    start_date        DATE,
    end_date          DATE,
    notice_days       INTEGER,
    contract_value    NUMERIC(18,2),
    renewal_clause    TEXT,
    last_warning_days INTEGER,
    updated_at        TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_contracts_end ON contract_records (end_date);
