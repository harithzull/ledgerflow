package com.harithzull.ledgerflow.domain.entity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "reconciliation_runs")
public class ReconciliationRun {

    @Id
    private UUID id;

    @Column(name = "source_name", nullable = false, length = 150)
    private String sourceName;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "total_external_rows", nullable = false)
    private int totalExternalRows;

    @Column(name = "matched_count", nullable = false)
    private int matchedCount;

    @Column(name = "amount_mismatch_count", nullable = false)
    private int amountMismatchCount;

    @Column(name = "missing_in_ledger_count", nullable = false)
    private int missingInLedgerCount;

    @Column(name = "missing_in_external_count", nullable = false)
    private int missingInExternalCount;

    @Column(name = "duplicate_external_count", nullable = false)
    private int duplicateExternalCount;

    @Column(name = "total_discrepancy_minor", nullable = false)
    private long totalDiscrepancyMinor;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "run", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private List<ReconciliationItem> items = new ArrayList<>();

    protected ReconciliationRun() {
    }

    public ReconciliationRun(String sourceName, String currency) {
        this.id = UUID.randomUUID();
        this.sourceName = sourceName;
        this.currency = currency;
        this.status = "CLEAN";
        this.createdAt = Instant.now();
    }

    public void addItem(ReconciliationItem item) {
        this.items.add(item);
    }

    public void finalizeSummary(
            int totalExternalRows,
            int matchedCount,
            int amountMismatchCount,
            int missingInLedgerCount,
            int missingInExternalCount,
            int duplicateExternalCount,
            long totalDiscrepancyMinor
    ) {
        this.totalExternalRows = totalExternalRows;
        this.matchedCount = matchedCount;
        this.amountMismatchCount = amountMismatchCount;
        this.missingInLedgerCount = missingInLedgerCount;
        this.missingInExternalCount = missingInExternalCount;
        this.duplicateExternalCount = duplicateExternalCount;
        this.totalDiscrepancyMinor = totalDiscrepancyMinor;
        boolean hasBreaks = (amountMismatchCount + missingInLedgerCount + missingInExternalCount + duplicateExternalCount) > 0;
        this.status = hasBreaks ? "DISCREPANCIES_FOUND" : "CLEAN";
    }

    public UUID getId() { return id; }
    public String getSourceName() { return sourceName; }
    public String getCurrency() { return currency; }
    public int getTotalExternalRows() { return totalExternalRows; }
    public int getMatchedCount() { return matchedCount; }
    public int getAmountMismatchCount() { return amountMismatchCount; }
    public int getMissingInLedgerCount() { return missingInLedgerCount; }
    public int getMissingInExternalCount() { return missingInExternalCount; }
    public int getDuplicateExternalCount() { return duplicateExternalCount; }
    public long getTotalDiscrepancyMinor() { return totalDiscrepancyMinor; }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public List<ReconciliationItem> getItems() { return Collections.unmodifiableList(items); }
}
