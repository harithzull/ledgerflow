-- LedgerFlow V1: Core Double-Entry Accounting, Idempotency, Transactional Outbox & Reconciliation Schema
-- Compatible with PostgreSQL 16+ and H2 (PostgreSQL compatibility mode)

CREATE TABLE accounts (
    id              UUID PRIMARY KEY,
    code            VARCHAR(64)  NOT NULL UNIQUE,
    name            VARCHAR(150) NOT NULL,
    account_type    VARCHAR(20)  NOT NULL CHECK (account_type IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    currency        VARCHAR(3)   NOT NULL DEFAULT 'MYR',
    allow_negative  BOOLEAN      NOT NULL DEFAULT FALSE,
    balance_minor   BIGINT       NOT NULL DEFAULT 0,
    version         BIGINT       NOT NULL DEFAULT 0,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at      TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_accounts_type_currency ON accounts (account_type, currency);

CREATE TABLE journal_entries (
    id                 UUID PRIMARY KEY,
    reference          VARCHAR(120) NOT NULL UNIQUE,
    description        VARCHAR(500),
    status             VARCHAR(20)  NOT NULL CHECK (status IN ('POSTED', 'REVERSED')),
    entry_type         VARCHAR(30)  NOT NULL CHECK (entry_type IN ('TRANSFER', 'DEPOSIT', 'ADJUSTMENT', 'REVERSAL', 'SEED')),
    currency           VARCHAR(3)   NOT NULL,
    amount_minor       BIGINT       NOT NULL CHECK (amount_minor > 0),
    reversed_entry_id  UUID         NULL REFERENCES journal_entries (id),
    idempotency_key    VARCHAR(128) NULL UNIQUE,
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_journal_entries_created_at ON journal_entries (created_at DESC);
CREATE INDEX idx_journal_entries_status ON journal_entries (status);

CREATE TABLE ledger_lines (
    id                 UUID PRIMARY KEY,
    journal_entry_id   UUID        NOT NULL REFERENCES journal_entries (id),
    account_id         UUID        NOT NULL REFERENCES accounts (id),
    direction          VARCHAR(10) NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor       BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency           VARCHAR(3)  NOT NULL,
    signed_delta_minor BIGINT      NOT NULL,
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_ledger_lines_entry ON ledger_lines (journal_entry_id);
CREATE INDEX idx_ledger_lines_account ON ledger_lines (account_id);

CREATE TABLE idempotency_records (
    idempotency_key  VARCHAR(128) PRIMARY KEY,
    request_hash     VARCHAR(64)  NOT NULL,
    response_status  INT          NOT NULL,
    response_body    TEXT         NOT NULL,
    journal_entry_id UUID         NULL REFERENCES journal_entries (id),
    created_at       TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE outbox_events (
    id              UUID PRIMARY KEY,
    aggregate_type  VARCHAR(64)  NOT NULL,
    aggregate_id    UUID         NOT NULL,
    event_type      VARCHAR(80)  NOT NULL,
    payload         TEXT         NOT NULL,
    status          VARCHAR(20)  NOT NULL CHECK (status IN ('PENDING', 'PUBLISHED', 'DEAD_LETTER')),
    retry_count     INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL,
    last_error      VARCHAR(500),
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at    TIMESTAMP WITH TIME ZONE NULL
);

CREATE INDEX idx_outbox_pending ON outbox_events (status, next_attempt_at);

CREATE TABLE reconciliation_runs (
    id                         UUID PRIMARY KEY,
    source_name                VARCHAR(150) NOT NULL,
    currency                   VARCHAR(3)   NOT NULL,
    total_external_rows        INT          NOT NULL DEFAULT 0,
    matched_count              INT          NOT NULL DEFAULT 0,
    amount_mismatch_count      INT          NOT NULL DEFAULT 0,
    missing_in_ledger_count    INT          NOT NULL DEFAULT 0,
    missing_in_external_count  INT          NOT NULL DEFAULT 0,
    duplicate_external_count   INT          NOT NULL DEFAULT 0,
    total_discrepancy_minor    BIGINT       NOT NULL DEFAULT 0,
    status                     VARCHAR(20)  NOT NULL CHECK (status IN ('CLEAN', 'DISCREPANCIES_FOUND')),
    created_at                 TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE reconciliation_items (
    id                        UUID PRIMARY KEY,
    run_id                    UUID         NOT NULL REFERENCES reconciliation_runs (id),
    external_reference        VARCHAR(120) NOT NULL,
    external_amount_minor     BIGINT       NULL,
    ledger_amount_minor       BIGINT       NULL,
    discrepancy_minor         BIGINT       NOT NULL DEFAULT 0,
    match_status              VARCHAR(30)  NOT NULL CHECK (match_status IN (
                                'MATCHED',
                                'AMOUNT_MISMATCH',
                                'MISSING_IN_LEDGER',
                                'MISSING_IN_EXTERNAL',
                                'DUPLICATE_EXTERNAL'
                              )),
    journal_entry_id          UUID         NULL REFERENCES journal_entries (id),
    notes                     VARCHAR(500),
    resolved                  BOOLEAN      NOT NULL DEFAULT FALSE,
    resolved_journal_entry_id UUID         NULL REFERENCES journal_entries (id),
    created_at                TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_recon_items_run ON reconciliation_items (run_id);
CREATE INDEX idx_recon_items_status ON reconciliation_items (match_status);
