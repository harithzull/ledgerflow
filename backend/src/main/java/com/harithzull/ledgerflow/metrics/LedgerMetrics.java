package com.harithzull.ledgerflow.metrics;

import com.harithzull.ledgerflow.domain.enums.OutboxStatus;
import com.harithzull.ledgerflow.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

@Component
public class LedgerMetrics {

    private final Counter journalEntriesPosted;
    private final Counter reversalsPosted;
    private final Counter idempotencyHits;
    private final Counter idempotencyConflicts;
    private final Counter insufficientFundsBlocked;
    private final Counter outboxPublished;
    private final Counter outboxDeadLettered;
    private final Counter reconciliationRuns;
    private final Counter reconciliationBreaks;
    private final Timer transferTimer;

    public LedgerMetrics(MeterRegistry registry, OutboxEventRepository outboxRepo) {
        this.journalEntriesPosted = Counter.builder("ledger_journal_entries_posted_total")
                .description("Total immutable journal entries posted")
                .register(registry);
        this.reversalsPosted = Counter.builder("ledger_reversals_total")
                .description("Total immutable reversal entries posted")
                .register(registry);
        this.idempotencyHits = Counter.builder("ledger_idempotency_replays_total")
                .description("Total duplicate requests safely replayed via Idempotency-Key")
                .register(registry);
        this.idempotencyConflicts = Counter.builder("ledger_idempotency_conflicts_total")
                .description("Total Idempotency-Key payload mismatch conflicts rejected")
                .register(registry);
        this.insufficientFundsBlocked = Counter.builder("ledger_insufficient_funds_blocked_total")
                .description("Total overdraft attempts prevented by pessimistic locking")
                .register(registry);
        this.outboxPublished = Counter.builder("ledger_outbox_published_total")
                .description("Total outbox events published to downstream transport")
                .register(registry);
        this.outboxDeadLettered = Counter.builder("ledger_outbox_dead_letter_total")
                .description("Total outbox events moved to DEAD_LETTER after exhausting retries")
                .register(registry);
        this.reconciliationRuns = Counter.builder("ledger_reconciliation_runs_total")
                .description("Total automated reconciliation runs executed")
                .register(registry);
        this.reconciliationBreaks = Counter.builder("ledger_reconciliation_breaks_total")
                .description("Total reconciliation discrepancies detected across external statements")
                .register(registry);
        this.transferTimer = Timer.builder("ledger_transfer_duration_seconds")
                .description("Latency distribution for double-entry transfer execution")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);

        Gauge.builder("ledger_outbox_pending_count", outboxRepo, r -> r.countByStatus(OutboxStatus.PENDING))
                .description("Current backlog of pending outbox events awaiting relay")
                .register(registry);
        Gauge.builder("ledger_outbox_dead_letter_count", outboxRepo, r -> r.countByStatus(OutboxStatus.DEAD_LETTER))
                .description("Current count of dead-lettered outbox events requiring operator replay")
                .register(registry);
    }

    public void recordEntryPosted() { journalEntriesPosted.increment(); }
    public void recordReversal() { reversalsPosted.increment(); }
    public void recordIdempotencyHit() { idempotencyHits.increment(); }
    public void recordIdempotencyConflict() { idempotencyConflicts.increment(); }
    public void recordInsufficientFunds() { insufficientFundsBlocked.increment(); }
    public void recordOutboxPublished() { outboxPublished.increment(); }
    public void recordOutboxDeadLetter() { outboxDeadLettered.increment(); }
    public void recordReconciliationRun(int breakCount) {
        reconciliationRuns.increment();
        if (breakCount > 0) {
            reconciliationBreaks.increment(breakCount);
        }
    }
    public Timer getTransferTimer() { return transferTimer; }
}
