export type AccountType = 'ASSET' | 'LIABILITY' | 'EQUITY' | 'REVENUE' | 'EXPENSE';
export type EntryDirection = 'DEBIT' | 'CREDIT';
export type EntryStatus = 'POSTED' | 'REVERSED';
export type EntryType = 'TRANSFER' | 'DEPOSIT' | 'ADJUSTMENT' | 'REVERSAL' | 'SEED';
export type OutboxStatus = 'PENDING' | 'PUBLISHED' | 'DEAD_LETTER';
export type ReconciliationMatchStatus =
  | 'MATCHED'
  | 'AMOUNT_MISMATCH'
  | 'MISSING_IN_LEDGER'
  | 'MISSING_IN_EXTERNAL'
  | 'DUPLICATE_EXTERNAL';

export interface Account {
  id: string;
  code: string;
  name: string;
  accountType: AccountType;
  currency: string;
  allowNegative: boolean;
  balanceMinor: number;
  balanceFormatted: string;
  version: number;
  createdAt: string;
  updatedAt: string;
}

export interface LedgerLine {
  id: string;
  accountId: string;
  accountCode: string;
  accountName: string;
  direction: EntryDirection;
  amountMinor: number;
  signedDeltaMinor: number;
  currency: string;
}

export interface JournalEntry {
  id: string;
  reference: string;
  description: string;
  status: EntryStatus;
  entryType: EntryType;
  currency: string;
  amountMinor: number;
  reversedEntryId: string | null;
  idempotencyKey: string | null;
  createdAt: string;
  lines: LedgerLine[];
  idempotentReplay: boolean;
}

export interface AccountDriftDetail {
  accountId: string;
  accountCode: string;
  cachedBalanceMinor: number;
  computedBalanceMinor: number;
  driftMinor: number;
}

export interface TrialBalanceAudit {
  balanced: boolean;
  totalDebitsMinor: number;
  totalCreditsMinor: number;
  trialBalanceDriftMinor: number;
  assetsPlusExpensesMinor: number;
  liabilitiesPlusEquityPlusRevenueMinor: number;
  accountingEquationDriftMinor: number;
  accountsChecked: number;
  accountDrifts: AccountDriftDetail[];
  totalsByAccountType: Record<string, number>;
  auditedAt: string;
}

export interface OutboxEvent {
  id: string;
  aggregateType: string;
  aggregateId: string;
  eventType: string;
  status: OutboxStatus;
  retryCount: number;
  nextAttemptAt: string;
  lastError: string | null;
  createdAt: string;
  publishedAt: string | null;
  payload: string;
}

export interface OutboxSummary {
  pendingCount: number;
  publishedCount: number;
  deadLetterCount: number;
  transportMode: string;
  chaosFailureMode: boolean;
  recentEvents: OutboxEvent[];
}

export interface ReconciliationItem {
  id: string;
  externalReference: string;
  externalAmountMinor: number | null;
  ledgerAmountMinor: number | null;
  discrepancyMinor: number;
  matchStatus: ReconciliationMatchStatus;
  journalEntryId: string | null;
  notes: string;
  resolved: boolean;
  resolvedJournalEntryId: string | null;
}

export interface ReconciliationRun {
  id: string;
  sourceName: string;
  currency: string;
  totalExternalRows: number;
  matchedCount: number;
  amountMismatchCount: number;
  missingInLedgerCount: number;
  missingInExternalCount: number;
  duplicateExternalCount: number;
  totalDiscrepancyMinor: number;
  status: 'CLEAN' | 'DISCREPANCIES_FOUND';
  createdAt: string;
  items: ReconciliationItem[];
}

export interface ChaosSimulationResponse {
  concurrentTransfersRequested: number;
  concurrentTransfersSucceeded: number;
  duplicateRetriesSent: number;
  duplicateRetriesSafelyReplayed: number;
  overdraftAttemptsSent: number;
  overdraftAttemptsBlocked: number;
  deadlockErrors: number;
  durationMs: number;
  trialBalanceInvariantPassed: boolean;
  trialBalanceDriftMinor: number;
  reconciliationResult: ReconciliationRun | null;
}
