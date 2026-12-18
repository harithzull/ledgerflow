package com.harithzull.ledgerflow.domain.enums;

/**
 * Standard double-entry accounting classification.
 * ASSET and EXPENSE are debit-normal; LIABILITY, EQUITY, and REVENUE are credit-normal.
 */
public enum AccountType {
    ASSET(true),
    EXPENSE(true),
    LIABILITY(false),
    EQUITY(false),
    REVENUE(false);

    private final boolean debitNormal;

    AccountType(boolean debitNormal) {
        this.debitNormal = debitNormal;
    }

    public boolean isDebitNormal() {
        return debitNormal;
    }

    /**
     * Computes signed balance delta in minor units for a posting direction.
     * Debit-normal accounts increase on DEBIT and decrease on CREDIT.
     * Credit-normal accounts increase on CREDIT and decrease on DEBIT.
     */
    public long signedDelta(EntryDirection direction, long amountMinor) {
        boolean increases = (debitNormal && direction == EntryDirection.DEBIT)
                || (!debitNormal && direction == EntryDirection.CREDIT);
        return increases ? amountMinor : -amountMinor;
    }
}
