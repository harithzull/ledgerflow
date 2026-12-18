import type {
  Account,
  ChaosSimulationResponse,
  JournalEntry,
  OutboxSummary,
  ReconciliationItem,
  ReconciliationRun,
  TrialBalanceAudit,
} from './types';

const API_BASE = import.meta.env.VITE_API_BASE ?? '';

async function requestJson<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await fetch(`${API_BASE}${path}`, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(init?.headers ?? {}),
    },
  });

  if (!res.ok) {
    let message = `HTTP ${res.status}`;
    try {
      const err = await res.json();
      message = err.detail || err.title || message;
    } catch {
      // ignore
    }
    throw new Error(message);
  }
  return res.json() as Promise<T>;
}

export function formatMinor(minor: number | null | undefined, currency = 'MYR'): string {
  if (minor === null || minor === undefined) return '-';
  const sign = minor < 0 ? '-' : '';
  const abs = Math.abs(minor);
  const major = (abs / 100).toLocaleString('en-MY', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  });
  return `${sign}${currency} ${major}`;
}

export const api = {
  getAccounts: () => requestJson<Account[]>('/api/v1/accounts'),
  getJournalEntries: (limit = 60) => requestJson<JournalEntry[]>(`/api/v1/journal-entries?limit=${limit}`),
  getTrialBalance: () => requestJson<TrialBalanceAudit>('/api/v1/audit/trial-balance'),
  getOutbox: () => requestJson<OutboxSummary>('/api/v1/outbox'),
  getReconciliations: () => requestJson<ReconciliationRun[]>('/api/v1/reconciliations'),

  executeTransfer: (
    payload: {
      sourceAccountId: string;
      destinationAccountId: string;
      amountMinor: number;
      feeMinor: number;
      feeAccountId: string | null;
      currency: string;
      reference?: string;
      description?: string;
    },
    idempotencyKey: string
  ) =>
    requestJson<JournalEntry>('/api/v1/transfers', {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify(payload),
    }),

  reverseEntry: (entryId: string, reason: string) =>
    requestJson<JournalEntry>(`/api/v1/journal-entries/${entryId}/reverse`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),

  dispatchOutbox: () =>
    requestJson<{ publishedCount: number }>('/api/v1/outbox/dispatch', { method: 'POST' }),

  replayOutboxEvent: (eventId: string) =>
    requestJson('/api/v1/outbox/' + eventId + '/replay', { method: 'POST' }),

  setOutboxChaosMode: (enabled: boolean) =>
    requestJson<{ chaosFailureMode: boolean }>(`/api/v1/outbox/chaos-mode?enabled=${enabled}`, {
      method: 'POST',
    }),

  getSampleCsv: (currency = 'MYR') =>
    requestJson<{ sourceName: string; currency: string; csvContent: string }>(
      `/api/v1/reconciliations/sample-csv?currency=${currency}`
    ),

  runReconciliation: (payload: { sourceName: string; currency: string; csvContent: string }) =>
    requestJson<ReconciliationRun>('/api/v1/reconciliations', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  resolveReconciliationItem: (itemId: string) =>
    requestJson<ReconciliationItem>(`/api/v1/reconciliations/items/${itemId}/resolve`, {
      method: 'POST',
    }),

  runChaosSimulation: (payload: {
    concurrentTransfers: number;
    duplicateRetryBursts: number;
    overdraftAttempts: number;
    includeCorruptedReconciliation: boolean;
  }) =>
    requestJson<ChaosSimulationResponse>('/api/v1/chaos/simulate', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
};
