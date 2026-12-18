package com.harithzull.ledgerflow.domain.enums;

public enum ReconciliationMatchStatus {
    MATCHED,
    AMOUNT_MISMATCH,
    MISSING_IN_LEDGER,
    MISSING_IN_EXTERNAL,
    DUPLICATE_EXTERNAL
}
