import { useEffect, useMemo, useState } from 'react';
import { api, formatMinor } from './api';
import type {
  Account,
  ChaosSimulationResponse,
  EntryType,
  JournalEntry,
  OutboxSummary,
  ReconciliationRun,
  TrialBalanceAudit,
} from './types';

type TabKey = 'ledger' | 'chaos' | 'reconciliation' | 'outbox';
type ThemeMode = 'light' | 'dark';

function makeIdempotencyKey(): string {
  return `idem-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
}

function getInitialTheme(): ThemeMode {
  try {
    const saved = localStorage.getItem('ledgerflow-theme');
    if (saved === 'dark' || saved === 'light') return saved;
  } catch {
    // ignore storage restriction
  }
  return 'light';
}

export default function App() {
  const [theme, setTheme] = useState<ThemeMode>(getInitialTheme);
  const [tab, setTab] = useState<TabKey>('ledger');

  const [accounts, setAccounts] = useState<Account[]>([]);
  const [entries, setEntries] = useState<JournalEntry[]>([]);
  const [audit, setAudit] = useState<TrialBalanceAudit | null>(null);
  const [outbox, setOutbox] = useState<OutboxSummary | null>(null);
  const [reconRuns, setReconRuns] = useState<ReconciliationRun[]>([]);

  const [initialLoading, setInitialLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<{ kind: 'success' | 'error' | 'info'; text: string } | null>(null);

  // Journal filter state (real functional filter, not placebo)
  const [journalQuery, setJournalQuery] = useState('');
  const [journalTypeFilter, setJournalTypeFilter] = useState<'ALL' | EntryType>('ALL');

  // Transfer ticket state
  const [sourceId, setSourceId] = useState('');
  const [destId, setDestId] = useState('');
  const [feeAccountId, setFeeAccountId] = useState('');
  const [amountMajor, setAmountMajor] = useState('250.00');
  const [feeMajor, setFeeMajor] = useState('2.50');
  const [description, setDescription] = useState('Dealer parts settlement invoice');
  const [idempotencyKey, setIdempotencyKey] = useState(makeIdempotencyKey);
  const [lastSubmittedKey, setLastSubmittedKey] = useState<string | null>(null);

  // Chaos harness state
  const [chaosTransfers, setChaosTransfers] = useState(40);
  const [chaosDuplicates, setChaosDuplicates] = useState(12);
  const [chaosOverdrafts, setChaosOverdrafts] = useState(8);
  const [chaosWithRecon, setChaosWithRecon] = useState(true);
  const [chaosResult, setChaosResult] = useState<ChaosSimulationResponse | null>(null);

  // Reconciliation state
  const [csvSourceName, setCsvSourceName] = useState('Maybank-Corporate-Settlement.csv');
  const [csvContent, setCsvContent] = useState('');
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', theme);
    try {
      localStorage.setItem('ledgerflow-theme', theme);
    } catch {
      // ignore
    }
  }, [theme]);

  const liabilityWallets = useMemo(
    () => accounts.filter((a) => a.accountType === 'LIABILITY' && !a.allowNegative),
    [accounts]
  );
  const revenueAccounts = useMemo(
    () => accounts.filter((a) => a.accountType === 'REVENUE'),
    [accounts]
  );

  const filteredEntries = useMemo(() => {
    const q = journalQuery.trim().toLowerCase();
    return entries.filter((entry) => {
      if (journalTypeFilter !== 'ALL' && entry.entryType !== journalTypeFilter) return false;
      if (!q) return true;
      return (
        entry.reference.toLowerCase().includes(q) ||
        (entry.description ?? '').toLowerCase().includes(q) ||
        entry.lines.some((l) => l.accountCode.toLowerCase().includes(q))
      );
    });
  }, [entries, journalQuery, journalTypeFilter]);

  async function refreshAll(isInitial = false) {
    if (isInitial) setInitialLoading(true);
    try {
      const [accs, jEntries, tb, ob, runs] = await Promise.all([
        api.getAccounts(),
        api.getJournalEntries(80),
        api.getTrialBalance(),
        api.getOutbox(),
        api.getReconciliations(),
      ]);
      setAccounts(accs);
      setEntries(jEntries);
      setAudit(tb);
      setOutbox(ob);
      setReconRuns(runs);
      setLoadError(null);

      const wallets = accs.filter((a) => a.accountType === 'LIABILITY' && !a.allowNegative);
      const rev = accs.find((a) => a.accountType === 'REVENUE');
      if (!sourceId && wallets.length >= 2) {
        setSourceId(wallets[0].id);
        setDestId(wallets[1].id);
      }
      if (!feeAccountId && rev) {
        setFeeAccountId(rev.id);
      }
      if (!selectedRunId && runs.length > 0) {
        setSelectedRunId(runs[0].id);
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Unable to connect to LedgerFlow API at /api/v1';
      setLoadError(msg);
    } finally {
      if (isInitial) setInitialLoading(false);
    }
  }

  useEffect(() => {
    refreshAll(true);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  async function handleTransfer(e: React.FormEvent, reuseKey?: string) {
    e.preventDefault();
    setBusy(true);
    setNotice(null);
    const keyToUse = reuseKey ?? idempotencyKey;
    try {
      const amountMinor = Math.round(parseFloat(amountMajor) * 100);
      const feeMinor = Math.round(parseFloat(feeMajor || '0') * 100);
      const result = await api.executeTransfer(
        {
          sourceAccountId: sourceId,
          destinationAccountId: destId,
          amountMinor,
          feeMinor,
          feeAccountId: feeMinor > 0 ? feeAccountId : null,
          currency: 'MYR',
          description,
        },
        keyToUse
      );
      setLastSubmittedKey(keyToUse);
      if (result.idempotentReplay) {
        setNotice({
          kind: 'info',
          text: `Idempotent replay (X-Idempotency-Replayed: true): returned cached entry ${result.reference} without debiting again.`,
        });
      } else {
        setNotice({
          kind: 'success',
          text: `Posted balanced ${result.lines.length}-leg entry ${result.reference} for ${formatMinor(result.amountMinor)}. Outbox event queued atomically.`,
        });
      }
      await refreshAll();
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error ? err.message : 'Transfer could not be posted.' });
    } finally {
      setBusy(false);
    }
  }

  async function handleReverse(entry: JournalEntry) {
    setBusy(true);
    setNotice(null);
    try {
      const rev = await api.reverseEntry(entry.id, 'Operator audit reversal');
      setNotice({
        kind: 'success',
        text: `Posted reversal ${rev.reference}. Original entry ${entry.reference} remains immutable with status Reversed.`,
      });
      await refreshAll();
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error ? err.message : 'Reversal failed.' });
    } finally {
      setBusy(false);
    }
  }

  async function handleRunChaos(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setNotice(null);
    try {
      const res = await api.runChaosSimulation({
        concurrentTransfers: chaosTransfers,
        duplicateRetryBursts: chaosDuplicates,
        overdraftAttempts: chaosOverdrafts,
        includeCorruptedReconciliation: chaosWithRecon,
      });
      setChaosResult(res);
      if (res.reconciliationResult) {
        setSelectedRunId(res.reconciliationResult.id);
      }
      setNotice({
        kind: 'success',
        text: `Concurrency test finished in ${res.durationMs}ms: ${res.deadlockErrors} deadlocks, ${res.overdraftAttemptsBlocked}/${res.overdraftAttemptsSent} overdrafts blocked, trial balance drift ${formatMinor(res.trialBalanceDriftMinor)}.`,
      });
      await refreshAll();
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error ? err.message : 'Chaos test failed.' });
    } finally {
      setBusy(false);
    }
  }

  async function handleLoadSampleCsv() {
    setBusy(true);
    setNotice(null);
    try {
      const sample = await api.getSampleCsv('MYR');
      setCsvSourceName(sample.sourceName);
      setCsvContent(sample.csvContent);
      setNotice({
        kind: 'info',
        text: 'Loaded sample settlement CSV containing exact matches, one duplicate row, one RM 1.50 mismatch, one unrecorded external charge, and one omitted ledger transfer.',
      });
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error ? err.message : 'Failed to load sample CSV.' });
    } finally {
      setBusy(false);
    }
  }

  function handleCsvFileUpload(e: React.ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    if (!file) return;
    setCsvSourceName(file.name);
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === 'string') {
        setCsvContent(reader.result);
      }
    };
    reader.readAsText(file);
  }

  async function handleRunReconciliation(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setNotice(null);
    try {
      const run = await api.runReconciliation({
        sourceName: csvSourceName,
        currency: 'MYR',
        csvContent,
      });
      setSelectedRunId(run.id);
      const breakCount =
        run.amountMismatchCount +
        run.missingInLedgerCount +
        run.missingInExternalCount +
        run.duplicateExternalCount;
      setNotice({
        kind: breakCount === 0 ? 'success' : 'info',
        text: `Reconciliation complete for ${run.sourceName}: ${run.matchedCount} matched, ${breakCount} discrepancies flagged (${formatMinor(run.totalDiscrepancyMinor, run.currency)} exposure).`,
      });
      await refreshAll();
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error ? err.message : 'Reconciliation failed.' });
    } finally {
      setBusy(false);
    }
  }

  async function handleResolveItem(itemId: string) {
    setBusy(true);
    setNotice(null);
    try {
      const resolved = await api.resolveReconciliationItem(itemId);
      setNotice({ kind: 'success', text: resolved.notes });
      await refreshAll();
    } catch (err) {
      setNotice({ kind: 'error', text: err instanceof Error ? err.message : 'Could not resolve discrepancy.' });
    } finally {
      setBusy(false);
    }
  }

  async function handleToggleOutboxChaos() {
    if (!outbox) return;
    setBusy(true);
    try {
      const next = !outbox.chaosFailureMode;
      await api.setOutboxChaosMode(next);
      setNotice({
        kind: 'info',
        text: next
          ? 'Broker outage simulation enabled. Subsequent outbox deliveries will fail and back off until Dead-Letter.'
          : 'Broker restored. Pending or replayed outbox events can now be published.',
      });
      await refreshAll();
    } finally {
      setBusy(false);
    }
  }

  async function handleDispatchOutbox() {
    setBusy(true);
    try {
      const res = await api.dispatchOutbox();
      setNotice({ kind: 'info', text: `Dispatched ${res.publishedCount} outbox event(s) in this relay cycle.` });
      await refreshAll();
    } finally {
      setBusy(false);
    }
  }

  async function handleReplayOutbox(eventId: string) {
    setBusy(true);
    try {
      await api.replayOutboxEvent(eventId);
      await api.dispatchOutbox();
      setNotice({ kind: 'success', text: 'Requeued Dead-Letter event and dispatched batch.' });
      await refreshAll();
    } finally {
      setBusy(false);
    }
  }

  const activeRun = reconRuns.find((r) => r.id === selectedRunId) ?? reconRuns[0] ?? null;
  const openBreakCount = reconRuns[0]
    ? reconRuns[0].items.filter((i) => !i.resolved).length
    : 0;

  return (
    <div className="page-shell">
      <header className="masthead">
        <div>
          <h1 className="wordmark">LedgerFlow</h1>
          <p className="tagline">
            Double-entry general ledger, transactional outbox, and bank settlement reconciliation
          </p>
        </div>
        <div className="masthead-actions">
          <button
            type="button"
            className="btn btn-compact"
            onClick={() => setTheme((prev) => (prev === 'light' ? 'dark' : 'light'))}
            aria-label={`Switch to ${theme === 'light' ? 'dark' : 'light'} theme`}
          >
            {theme === 'light' ? 'Dark theme' : 'Light theme'}
          </button>
          <a href="/swagger-ui.html" target="_blank" rel="noreferrer" className="btn btn-compact">
            API reference
          </a>
          <button type="button" className="btn btn-compact" disabled={busy} onClick={() => refreshAll()}>
            Refresh ledger
          </button>
        </div>
      </header>

      {/* Primary Focal Point: Mathematical Trial Balance Proof */}
      {audit && (
        <section
          className={`proof-strip ${audit.balanced ? 'is-balanced' : 'is-drift'}`}
          aria-label="Trial balance invariant verification"
        >
          <div className="proof-status">
            <span className="proof-title">
              {audit.balanced ? 'Trial balance verified: zero drift' : 'Attention: trial balance drift detected'}
            </span>
            <span className="proof-formula num">
              Debits = Credits; Assets + Expenses = Liabilities + Equity + Revenue
            </span>
          </div>
          <div className="proof-figures">
            <div className="proof-figure">
              <span className="proof-label">Total debits</span>
              <span className="proof-value num">{formatMinor(audit.totalDebitsMinor)}</span>
            </div>
            <div className="proof-figure">
              <span className="proof-label">Total credits</span>
              <span className="proof-value num">{formatMinor(audit.totalCreditsMinor)}</span>
            </div>
            <div className="proof-figure">
              <span className="proof-label">Ledger drift</span>
              <span className="proof-value num">{formatMinor(audit.trialBalanceDriftMinor)}</span>
            </div>
            <div className="proof-figure">
              <span className="proof-label">Accounts audited</span>
              <span className="proof-value num">{audit.accountsChecked}</span>
            </div>
          </div>
        </section>
      )}

      {/* Navigation */}
      <nav className="nav-tabs" role="tablist" aria-label="Operations sections">
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'ledger'}
          className="nav-tab"
          onClick={() => setTab('ledger')}
        >
          General ledger
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'reconciliation'}
          className="nav-tab"
          onClick={() => setTab('reconciliation')}
        >
          Settlement reconciliation
          {openBreakCount > 0 && <span className="tab-count">{openBreakCount}</span>}
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'outbox'}
          className="nav-tab"
          onClick={() => setTab('outbox')}
        >
          Outbox relay
          {outbox && outbox.deadLetterCount > 0 && (
            <span className="tab-count">{outbox.deadLetterCount} DLQ</span>
          )}
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'chaos'}
          className="nav-tab"
          onClick={() => setTab('chaos')}
        >
          Concurrency test
        </button>
      </nav>

      <main>
        {notice && (
          <div className={`notice-bar ${notice.kind}`} role="status">
            <span>{notice.text}</span>
            <button
              type="button"
              className="btn btn-compact"
              onClick={() => setNotice(null)}
              aria-label="Dismiss notification"
            >
              Dismiss
            </button>
          </div>
        )}

        {/* Loading & Error states (R-27) */}
        {initialLoading ? (
          <section className="sheet">
            <div className="state-panel" role="status">
              <p>Loading chart of accounts and journal entries from the ledger service...</p>
            </div>
          </section>
        ) : loadError ? (
          <section className="sheet">
            <div className="state-panel" role="alert">
              <p>Could not load ledger data: {loadError}</p>
              <p>Confirm the Spring Boot backend is running on port 8080, then retry.</p>
              <button type="button" className="btn btn-primary" onClick={() => refreshAll(true)}>
                Retry connection
              </button>
            </div>
          </section>
        ) : (
          <>
            {/* TAB 1: GENERAL LEDGER */}
            {tab === 'ledger' && (
              <>
                <div className="split-ledger">
                  {/* Chart of Accounts Register */}
                  <section className="sheet" aria-labelledby="accounts-heading">
                    <div className="sheet-header">
                      <div>
                        <h2 id="accounts-heading" className="section-heading">
                          Chart of accounts
                        </h2>
                        <p className="section-note">
                          Materialized minor-unit balances guarded by ordered row locks and version counters
                        </p>
                      </div>
                      <span className="stamp num">{accounts.length} accounts</span>
                    </div>
                    {accounts.length === 0 ? (
                      <div className="state-panel">
                        <p>No accounts have been created in this ledger yet.</p>
                      </div>
                    ) : (
                      <div className="table-scroll">
                        <table>
                          <thead>
                            <tr>
                              <th>Account code</th>
                              <th>Type</th>
                              <th>Guard</th>
                              <th className="align-right">Lock</th>
                              <th className="align-right">Balance</th>
                            </tr>
                          </thead>
                          <tbody>
                            {accounts.map((acc) => (
                              <tr key={acc.id}>
                                <td>
                                  <div className="num" style={{ fontWeight: 600 }}>
                                    {acc.code}
                                  </div>
                                  <div style={{ fontSize: '0.8rem', color: 'var(--ink-secondary)' }}>
                                    {acc.name}
                                  </div>
                                </td>
                                <td>
                                  <span
                                    className={`stamp ${
                                      acc.accountType === 'ASSET' || acc.accountType === 'REVENUE'
                                        ? 'stamp-ok'
                                        : ''
                                    }`}
                                  >
                                    {acc.accountType}
                                  </span>
                                </td>
                                <td style={{ fontSize: '0.8rem', color: 'var(--ink-secondary)' }}>
                                  {acc.allowNegative ? 'Clearing' : 'No overdraft'}
                                </td>
                                <td className="num align-right" style={{ color: 'var(--ink-secondary)' }}>
                                  v{acc.version}
                                </td>
                                <td className="num align-right" style={{ fontWeight: 600 }}>
                                  {formatMinor(acc.balanceMinor, acc.currency)}
                                </td>
                              </tr>
                            ))}
                          </tbody>
                          {audit && (
                            <tfoot>
                              <tr>
                                <td colSpan={4}>Assets total (settled cash pool)</td>
                                <td className="num align-right">
                                  {formatMinor(audit.totalsByAccountType.ASSET ?? 0)}
                                </td>
                              </tr>
                            </tfoot>
                          )}
                        </table>
                      </div>
                    )}
                  </section>

                  {/* Transfer Entry Ticket */}
                  <section className="sheet" aria-labelledby="transfer-heading">
                    <div className="sheet-header">
                      <div>
                        <h2 id="transfer-heading" className="section-heading">
                          Post transfer entry
                        </h2>
                        <p className="section-note">
                          Splits optional platform fee into revenue and deduplicates retries by Idempotency-Key
                        </p>
                      </div>
                    </div>
                    <form onSubmit={(e) => handleTransfer(e)} className="form-stack">
                      <div className="field">
                        <label htmlFor="src-account">Source wallet (debit)</label>
                        <select
                          id="src-account"
                          value={sourceId}
                          onChange={(e) => setSourceId(e.target.value)}
                          required
                        >
                          {liabilityWallets.map((a) => (
                            <option key={a.id} value={a.id}>
                              {a.code} ({formatMinor(a.balanceMinor)})
                            </option>
                          ))}
                        </select>
                      </div>

                      <div className="field">
                        <label htmlFor="dst-account">Destination wallet (credit)</label>
                        <select
                          id="dst-account"
                          value={destId}
                          onChange={(e) => setDestId(e.target.value)}
                          required
                        >
                          {liabilityWallets.map((a) => (
                            <option key={a.id} value={a.id}>
                              {a.code} ({formatMinor(a.balanceMinor)})
                            </option>
                          ))}
                        </select>
                      </div>

                      <div className="form-row-2">
                        <div className="field">
                          <label htmlFor="gross-amount">Gross amount (MYR)</label>
                          <input
                            id="gross-amount"
                            type="number"
                            step="0.01"
                            min="0.01"
                            className="num"
                            value={amountMajor}
                            onChange={(e) => setAmountMajor(e.target.value)}
                            required
                          />
                        </div>
                        <div className="field">
                          <label htmlFor="fee-amount">Fee split (MYR)</label>
                          <input
                            id="fee-amount"
                            type="number"
                            step="0.01"
                            min="0"
                            className="num"
                            value={feeMajor}
                            onChange={(e) => setFeeMajor(e.target.value)}
                          />
                        </div>
                      </div>

                      <div className="field">
                        <label htmlFor="fee-account">Fee revenue account</label>
                        <select
                          id="fee-account"
                          value={feeAccountId}
                          onChange={(e) => setFeeAccountId(e.target.value)}
                        >
                          {revenueAccounts.map((a) => (
                            <option key={a.id} value={a.id}>
                              {a.code}
                            </option>
                          ))}
                        </select>
                      </div>

                      <div className="field">
                        <label htmlFor="idem-key">Idempotency-Key header</label>
                        <div className="inline-group">
                          <input
                            id="idem-key"
                            type="text"
                            className="num"
                            value={idempotencyKey}
                            onChange={(e) => setIdempotencyKey(e.target.value)}
                          />
                          <button
                            type="button"
                            className="btn"
                            onClick={() => setIdempotencyKey(makeIdempotencyKey())}
                          >
                            Rotate key
                          </button>
                        </div>
                      </div>

                      <div className="field">
                        <label htmlFor="tx-memo">Audit memo</label>
                        <input
                          id="tx-memo"
                          type="text"
                          value={description}
                          onChange={(e) => setDescription(e.target.value)}
                        />
                      </div>

                      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap', paddingTop: 4 }}>
                        <button type="submit" className="btn btn-primary" disabled={busy} style={{ flex: 1 }}>
                          {busy ? 'Posting entry...' : 'Post transfer entry'}
                        </button>
                        {lastSubmittedKey && (
                          <button
                            type="button"
                            className="btn"
                            disabled={busy}
                            onClick={(e) => handleTransfer(e, lastSubmittedKey)}
                          >
                            Replay last key
                          </button>
                        )}
                      </div>
                    </form>
                  </section>
                </div>

                {/* Full-Width Immutable Journal Register */}
                <section className="sheet" aria-labelledby="journal-heading">
                  <div className="sheet-header">
                    <div>
                      <h2 id="journal-heading" className="section-heading">
                        Immutable journal register
                      </h2>
                      <p className="section-note">
                        Append-only double-entry postings. Corrections create linked reversal entries rather than mutating rows.
                      </p>
                    </div>
                    <span className="stamp num">
                      {filteredEntries.length} of {entries.length} entries
                    </span>
                  </div>

                  <div className="filter-bar">
                    <label htmlFor="journal-search" className="field-hint">
                      Filter register:
                    </label>
                    <input
                      id="journal-search"
                      type="search"
                      placeholder="Search reference, memo, or account code"
                      value={journalQuery}
                      onChange={(e) => setJournalQuery(e.target.value)}
                    />
                    <select
                      aria-label="Filter by entry type"
                      value={journalTypeFilter}
                      onChange={(e) => setJournalTypeFilter(e.target.value as 'ALL' | EntryType)}
                    >
                      <option value="ALL">All entry types</option>
                      <option value="TRANSFER">Transfers</option>
                      <option value="REVERSAL">Reversals</option>
                      <option value="ADJUSTMENT">Adjustments</option>
                      <option value="SEED">Opening seed</option>
                    </select>
                  </div>

                  {filteredEntries.length === 0 ? (
                    <div className="state-panel">
                      <p>No journal entries match the current filter.</p>
                      {(journalQuery || journalTypeFilter !== 'ALL') && (
                        <button
                          type="button"
                          className="btn btn-compact"
                          onClick={() => {
                            setJournalQuery('');
                            setJournalTypeFilter('ALL');
                          }}
                        >
                          Clear filter
                        </button>
                      )}
                    </div>
                  ) : (
                    <div className="table-scroll">
                      <table>
                        <thead>
                          <tr>
                            <th>Reference</th>
                            <th>Status</th>
                            <th>Journal lines (debit and credit legs)</th>
                            <th className="align-right">Volume</th>
                            <th className="align-right">Action</th>
                          </tr>
                        </thead>
                        <tbody>
                          {filteredEntries.map((entry) => (
                            <tr key={entry.id}>
                              <td>
                                <div className="num" style={{ fontWeight: 600 }}>
                                  {entry.reference}
                                </div>
                                <div style={{ fontSize: '0.8rem', color: 'var(--ink-secondary)', marginTop: 2 }}>
                                  <span className="stamp" style={{ marginRight: 6 }}>
                                    {entry.entryType}
                                  </span>
                                  {entry.description}
                                </div>
                              </td>
                              <td>
                                <span
                                  className={`stamp ${
                                    entry.status === 'POSTED' ? 'stamp-ok' : 'stamp-warn'
                                  }`}
                                >
                                  {entry.status === 'POSTED' ? 'Posted' : 'Reversed'}
                                </span>
                              </td>
                              <td>
                                <div className="leg-list num">
                                  {entry.lines.map((line) => (
                                    <div key={line.id} className="leg-row">
                                      <span
                                        className={`leg-dir ${
                                          line.direction === 'DEBIT' ? 'debit' : 'credit'
                                        }`}
                                      >
                                        {line.direction === 'DEBIT' ? 'DR' : 'CR'}
                                      </span>
                                      <span>{line.accountCode}</span>
                                      <span style={{ color: 'var(--ink-secondary)' }}>
                                        {formatMinor(line.amountMinor, line.currency)}
                                      </span>
                                    </div>
                                  ))}
                                </div>
                              </td>
                              <td className="num align-right" style={{ fontWeight: 600 }}>
                                {formatMinor(entry.amountMinor, entry.currency)}
                              </td>
                              <td className="align-right">
                                {entry.status === 'POSTED' &&
                                entry.entryType !== 'REVERSAL' &&
                                entry.entryType !== 'SEED' ? (
                                  <button
                                    type="button"
                                    className="btn btn-compact btn-danger"
                                    disabled={busy}
                                    onClick={() => handleReverse(entry)}
                                  >
                                    Reverse entry
                                  </button>
                                ) : (
                                  <span style={{ fontSize: '0.8rem', color: 'var(--ink-secondary)' }}>
                                    Locked
                                  </span>
                                )}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </section>
              </>
            )}

            {/* TAB 2: SETTLEMENT RECONCILIATION */}
            {tab === 'reconciliation' && (
              <div className="form-stack" style={{ gap: 24 }}>
                <section className="sheet" aria-labelledby="recon-upload-heading">
                  <div className="sheet-header">
                    <div>
                      <h2 id="recon-upload-heading" className="section-heading">
                        Bank and ERP statement reconciliation
                      </h2>
                      <p className="section-note">
                        Matches external settlement CSV rows against posted ledger references and flags cent-level discrepancies
                      </p>
                    </div>
                    <button
                      type="button"
                      className="btn btn-compact"
                      disabled={busy}
                      onClick={handleLoadSampleCsv}
                    >
                      Load sample corrupted CSV
                    </button>
                  </div>

                  <form onSubmit={handleRunReconciliation} className="form-stack">
                    <div className="form-row-2">
                      <div className="field">
                        <label htmlFor="recon-source">Statement filename or batch label</label>
                        <input
                          id="recon-source"
                          type="text"
                          value={csvSourceName}
                          onChange={(e) => setCsvSourceName(e.target.value)}
                          required
                        />
                      </div>
                      <div className="field">
                        <label htmlFor="recon-file">Import local CSV file (optional)</label>
                        <input
                          id="recon-file"
                          type="file"
                          accept=".csv,.txt"
                          onChange={handleCsvFileUpload}
                        />
                      </div>
                    </div>

                    <div className="field">
                      <label htmlFor="recon-csv">CSV rows (reference,amount,currency)</label>
                      <textarea
                        id="recon-csv"
                        rows={6}
                        placeholder={'reference,amount,currency\nTXN-2026-1001,4500.00,MYR'}
                        value={csvContent}
                        onChange={(e) => setCsvContent(e.target.value)}
                        required
                      />
                    </div>

                    <div>
                      <button
                        type="submit"
                        className="btn btn-primary"
                        disabled={busy || !csvContent.trim()}
                      >
                        {busy ? 'Reconciling statement...' : 'Run 5-way reconciliation'}
                      </button>
                    </div>
                  </form>
                </section>

                <section className="sheet" aria-labelledby="recon-report-heading">
                  <div className="sheet-header">
                    <div>
                      <h2 id="recon-report-heading" className="section-heading">
                        Reconciliation audit report
                      </h2>
                      <p className="section-note">
                        Resolve open breaks by posting a balanced adjustment entry against SUSPENSE-RECON-MYR
                      </p>
                    </div>
                    {reconRuns.length > 0 && (
                      <select
                        aria-label="Select reconciliation run"
                        value={activeRun?.id ?? ''}
                        onChange={(e) => setSelectedRunId(e.target.value)}
                        style={{ maxWidth: 320 }}
                      >
                        {reconRuns.map((r) => (
                          <option key={r.id} value={r.id}>
                            {r.sourceName} ({r.status})
                          </option>
                        ))}
                      </select>
                    )}
                  </div>

                  {!activeRun ? (
                    <div className="state-panel">
                      <p>No reconciliation runs recorded yet. Load the sample CSV or import a bank statement above.</p>
                    </div>
                  ) : (
                    <>
                      <div className="summary-strip">
                        <div className="summary-cell">
                          <div className="summary-cell-label">Matched</div>
                          <div className="summary-cell-value num">{activeRun.matchedCount}</div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Amount mismatch</div>
                          <div className="summary-cell-value num">{activeRun.amountMismatchCount}</div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Duplicate external</div>
                          <div className="summary-cell-value num">{activeRun.duplicateExternalCount}</div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Missing in ledger</div>
                          <div className="summary-cell-value num">{activeRun.missingInLedgerCount}</div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Missing in external</div>
                          <div className="summary-cell-value num">{activeRun.missingInExternalCount}</div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Total exposure</div>
                          <div className="summary-cell-value num">
                            {formatMinor(activeRun.totalDiscrepancyMinor, activeRun.currency)}
                          </div>
                        </div>
                      </div>

                      <div className="table-scroll">
                        <table>
                          <thead>
                            <tr>
                              <th>Reference</th>
                              <th>Classification</th>
                              <th className="align-right">External</th>
                              <th className="align-right">Ledger</th>
                              <th className="align-right">Discrepancy</th>
                              <th>Notes</th>
                              <th className="align-right">Resolution</th>
                            </tr>
                          </thead>
                          <tbody>
                            {activeRun.items.map((item) => (
                              <tr key={item.id}>
                                <td className="num" style={{ fontWeight: 600 }}>
                                  {item.externalReference}
                                </td>
                                <td>
                                  <span
                                    className={`stamp ${
                                      item.matchStatus === 'MATCHED'
                                        ? 'stamp-ok'
                                        : item.matchStatus === 'DUPLICATE_EXTERNAL'
                                          ? 'stamp-danger'
                                          : 'stamp-warn'
                                    }`}
                                  >
                                    {item.matchStatus}
                                  </span>
                                </td>
                                <td className="num align-right">
                                  {formatMinor(item.externalAmountMinor, activeRun.currency)}
                                </td>
                                <td className="num align-right">
                                  {formatMinor(item.ledgerAmountMinor, activeRun.currency)}
                                </td>
                                <td className="num align-right" style={{ fontWeight: 600 }}>
                                  {formatMinor(item.discrepancyMinor, activeRun.currency)}
                                </td>
                                <td style={{ fontSize: '0.82rem', color: 'var(--ink-secondary)' }}>
                                  {item.notes}
                                </td>
                                <td className="align-right">
                                  {item.resolved ? (
                                    <span className="stamp stamp-ok">Resolved</span>
                                  ) : (
                                    <button
                                      type="button"
                                      className="btn btn-compact"
                                      disabled={busy}
                                      onClick={() => handleResolveItem(item.id)}
                                    >
                                      Resolve break
                                    </button>
                                  )}
                                </td>
                              </tr>
                            ))}
                          </tbody>
                        </table>
                      </div>
                    </>
                  )}
                </section>
              </div>
            )}

            {/* TAB 3: TRANSACTIONAL OUTBOX */}
            {tab === 'outbox' && outbox && (
              <section className="sheet" aria-labelledby="outbox-heading">
                <div className="sheet-header">
                  <div>
                    <h2 id="outbox-heading" className="section-heading">
                      Transactional outbox relay
                    </h2>
                    <p className="section-note">
                      Events are written in the same database transaction as ledger lines. Active transport:{' '}
                      <strong className="num">{outbox.transportMode.toUpperCase()}</strong>
                    </p>
                  </div>
                  <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                    <button
                      type="button"
                      className={`btn btn-compact ${outbox.chaosFailureMode ? 'btn-danger' : ''}`}
                      disabled={busy}
                      onClick={handleToggleOutboxChaos}
                    >
                      {outbox.chaosFailureMode
                        ? 'Restore broker delivery'
                        : 'Simulate broker outage'}
                    </button>
                    <button
                      type="button"
                      className="btn btn-compact btn-primary"
                      disabled={busy}
                      onClick={handleDispatchOutbox}
                    >
                      Dispatch batch now
                    </button>
                  </div>
                </div>

                <div className="summary-strip">
                  <div className="summary-cell">
                    <div className="summary-cell-label">Pending delivery</div>
                    <div className="summary-cell-value num">{outbox.pendingCount}</div>
                  </div>
                  <div className="summary-cell">
                    <div className="summary-cell-label">Published</div>
                    <div className="summary-cell-value num">{outbox.publishedCount}</div>
                  </div>
                  <div className="summary-cell">
                    <div className="summary-cell-label">Dead-letter queue</div>
                    <div className="summary-cell-value num">{outbox.deadLetterCount}</div>
                  </div>
                  <div className="summary-cell">
                    <div className="summary-cell-label">Broker status</div>
                    <div className="summary-cell-value">
                      {outbox.chaosFailureMode ? 'Outage active' : 'Healthy'}
                    </div>
                  </div>
                </div>

                {outbox.recentEvents.length === 0 ? (
                  <div className="state-panel">
                    <p>No outbox events recorded yet. Post a transfer or reconciliation to emit an event.</p>
                  </div>
                ) : (
                  <div className="table-scroll">
                    <table>
                      <thead>
                        <tr>
                          <th>Event</th>
                          <th>Status</th>
                          <th className="align-right">Retries</th>
                          <th>Payload</th>
                          <th className="align-right">Action</th>
                        </tr>
                      </thead>
                      <tbody>
                        {outbox.recentEvents.map((ev) => (
                          <tr key={ev.id}>
                            <td>
                              <div className="num" style={{ fontWeight: 600 }}>
                                {ev.eventType}
                              </div>
                              <div className="num" style={{ fontSize: '0.76rem', color: 'var(--ink-secondary)' }}>
                                {ev.aggregateType} {ev.aggregateId.slice(0, 8)}
                              </div>
                            </td>
                            <td>
                              <span
                                className={`stamp ${
                                  ev.status === 'PUBLISHED'
                                    ? 'stamp-ok'
                                    : ev.status === 'DEAD_LETTER'
                                      ? 'stamp-danger'
                                      : 'stamp-warn'
                                }`}
                              >
                                {ev.status}
                              </span>
                              {ev.lastError && (
                                <div style={{ fontSize: '0.76rem', color: 'var(--danger-ink)', marginTop: 4 }}>
                                  {ev.lastError}
                                </div>
                              )}
                            </td>
                            <td className="num align-right">{ev.retryCount}</td>
                            <td
                              className="num"
                              style={{ fontSize: '0.76rem', color: 'var(--ink-secondary)', maxWidth: 420 }}
                            >
                              {ev.payload}
                            </td>
                            <td className="align-right">
                              {ev.status === 'DEAD_LETTER' ? (
                                <button
                                  type="button"
                                  className="btn btn-compact"
                                  disabled={busy}
                                  onClick={() => handleReplayOutbox(ev.id)}
                                >
                                  Replay event
                                </button>
                              ) : (
                                <span style={{ color: 'var(--ink-secondary)', fontSize: '0.8rem' }}>
                                  None
                                </span>
                              )}
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                )}
              </section>
            )}

            {/* TAB 4: CONCURRENCY & CHAOS TEST */}
            {tab === 'chaos' && (
              <div className="split-even">
                <section className="sheet" aria-labelledby="chaos-form-heading">
                  <div className="sheet-header">
                    <div>
                      <h2 id="chaos-form-heading" className="section-heading">
                        Concurrency and chaos test harness
                      </h2>
                      <p className="section-note">
                        Runs parallel bidirectional transfers (A to B and B to A), duplicate retry storms, and overdraft probes against the live database
                      </p>
                    </div>
                  </div>
                  <form onSubmit={handleRunChaos} className="form-stack">
                    <div className="form-row-2">
                      <div className="field">
                        <label htmlFor="chaos-tx">Concurrent bidirectional transfers</label>
                        <input
                          id="chaos-tx"
                          type="number"
                          min={5}
                          max={200}
                          className="num"
                          value={chaosTransfers}
                          onChange={(e) => setChaosTransfers(Number(e.target.value))}
                        />
                      </div>
                      <div className="field">
                        <label htmlFor="chaos-dup">Duplicate retries (1 shared key)</label>
                        <input
                          id="chaos-dup"
                          type="number"
                          min={1}
                          max={50}
                          className="num"
                          value={chaosDuplicates}
                          onChange={(e) => setChaosDuplicates(Number(e.target.value))}
                        />
                      </div>
                    </div>

                    <div className="field">
                      <label htmlFor="chaos-od">Intentional overdraft attempts (MYR 999M each)</label>
                      <input
                        id="chaos-od"
                        type="number"
                        min={1}
                        max={30}
                        className="num"
                        value={chaosOverdrafts}
                        onChange={(e) => setChaosOverdrafts(Number(e.target.value))}
                      />
                    </div>

                    <label className="checkbox-row" htmlFor="chaos-recon">
                      <input
                        id="chaos-recon"
                        type="checkbox"
                        checked={chaosWithRecon}
                        onChange={(e) => setChaosWithRecon(e.target.checked)}
                      />
                      <span>Follow stress run with corrupted bank CSV reconciliation</span>
                    </label>

                    <div>
                      <button type="submit" className="btn btn-primary" disabled={busy}>
                        {busy ? 'Running concurrent workload...' : 'Run concurrency test'}
                      </button>
                    </div>
                  </form>
                </section>

                <section className="sheet" aria-labelledby="chaos-result-heading">
                  <div className="sheet-header">
                    <div>
                      <h2 id="chaos-result-heading" className="section-heading">
                        Verification output
                      </h2>
                      <p className="section-note">
                        Measured directly after thread pool completion and trial balance audit
                      </p>
                    </div>
                  </div>

                  {!chaosResult ? (
                    <div className="state-panel">
                      <p>
                        No stress run executed in this session yet. Configure the thread counts on the left and run the test to record live deadlock, replay, and drift metrics.
                      </p>
                    </div>
                  ) : (
                    <>
                      <div className="summary-strip">
                        <div className="summary-cell">
                          <div className="summary-cell-label">Deadlocks</div>
                          <div className="summary-cell-value num">{chaosResult.deadlockErrors}</div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Transfers committed</div>
                          <div className="summary-cell-value num">
                            {chaosResult.concurrentTransfersSucceeded}/{chaosResult.concurrentTransfersRequested}
                          </div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Idempotent replays</div>
                          <div className="summary-cell-value num">
                            {chaosResult.duplicateRetriesSafelyReplayed}/{chaosResult.duplicateRetriesSent}
                          </div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Overdrafts blocked</div>
                          <div className="summary-cell-value num">
                            {chaosResult.overdraftAttemptsBlocked}/{chaosResult.overdraftAttemptsSent}
                          </div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Post-test drift</div>
                          <div className="summary-cell-value num">
                            {formatMinor(chaosResult.trialBalanceDriftMinor)}
                          </div>
                        </div>
                        <div className="summary-cell">
                          <div className="summary-cell-label">Elapsed time</div>
                          <div className="summary-cell-value num">{chaosResult.durationMs}ms</div>
                        </div>
                      </div>

                      {chaosResult.reconciliationResult && (
                        <div className="notice-bar info" style={{ marginBottom: 0 }}>
                          <span>
                            Reconciled {chaosResult.reconciliationResult.sourceName}:{' '}
                            {chaosResult.reconciliationResult.amountMismatchCount +
                              chaosResult.reconciliationResult.duplicateExternalCount +
                              chaosResult.reconciliationResult.missingInLedgerCount +
                              chaosResult.reconciliationResult.missingInExternalCount}{' '}
                            discrepancies flagged.
                          </span>
                          <button
                            type="button"
                            className="btn btn-compact"
                            onClick={() => setTab('reconciliation')}
                          >
                            Open audit report
                          </button>
                        </div>
                      )}
                    </>
                  )}
                </section>
              </div>
            )}
          </>
        )}
      </main>

      <footer className="page-footer">
        <span>LedgerFlow General Ledger and Settlement Reconciliation Engine</span>
        <span className="num">Java 21 / Spring Boot 3 / PostgreSQL / Flyway / RabbitMQ</span>
      </footer>
    </div>
  );
}
