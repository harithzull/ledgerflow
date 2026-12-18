package com.harithzull.ledgerflow.domain.entity;

import com.harithzull.ledgerflow.domain.enums.ReconciliationMatchStatus;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "reconciliation_items")
public class ReconciliationItem {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private ReconciliationRun run;

    @Column(name = "external_reference", nullable = false, length = 120)
    private String externalReference;

    @Column(name = "external_amount_minor")
    private Long externalAmountMinor;

    @Column(name = "ledger_amount_minor")
    private Long ledgerAmountMinor;

    @Column(name = "discrepancy_minor", nullable = false)
    private long discrepancyMinor;

    @Enumerated(EnumType.STRING)
    @Column(name = "match_status", nullable = false, length = 30)
    private ReconciliationMatchStatus matchStatus;

    @Column(name = "journal_entry_id")
    private UUID journalEntryId;

    @Column(length = 500)
    private String notes;

    @Column(nullable = false)
    private boolean resolved;

    @Column(name = "resolved_journal_entry_id")
    private UUID resolvedJournalEntryId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ReconciliationItem() {
    }

    public ReconciliationItem(
            ReconciliationRun run,
            String externalReference,
            Long externalAmountMinor,
            Long ledgerAmountMinor,
            long discrepancyMinor,
            ReconciliationMatchStatus matchStatus,
            UUID journalEntryId,
            String notes
    ) {
        this.id = UUID.randomUUID();
        this.run = run;
        this.externalReference = externalReference;
        this.externalAmountMinor = externalAmountMinor;
        this.ledgerAmountMinor = ledgerAmountMinor;
        this.discrepancyMinor = discrepancyMinor;
        this.matchStatus = matchStatus;
        this.journalEntryId = journalEntryId;
        this.notes = notes;
        this.resolved = matchStatus == ReconciliationMatchStatus.MATCHED;
        this.createdAt = Instant.now();
    }

    public void markResolved(UUID adjustmentJournalEntryId, String resolutionNote) {
        this.resolved = true;
        this.resolvedJournalEntryId = adjustmentJournalEntryId;
        this.notes = resolutionNote;
    }

    public UUID getId() { return id; }
    public ReconciliationRun getRun() { return run; }
    public String getExternalReference() { return externalReference; }
    public Long getExternalAmountMinor() { return externalAmountMinor; }
    public Long getLedgerAmountMinor() { return ledgerAmountMinor; }
    public long getDiscrepancyMinor() { return discrepancyMinor; }
    public ReconciliationMatchStatus getMatchStatus() { return matchStatus; }
    public UUID getJournalEntryId() { return journalEntryId; }
    public String getNotes() { return notes; }
    public boolean isResolved() { return resolved; }
    public UUID getResolvedJournalEntryId() { return resolvedJournalEntryId; }
    public Instant getCreatedAt() { return createdAt; }
}
