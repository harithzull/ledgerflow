package com.harithzull.ledgerflow.domain.entity;

import com.harithzull.ledgerflow.domain.enums.EntryStatus;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "journal_entries")
public class JournalEntry {

    @Id
    private UUID id;

    @Column(nullable = false, unique = true, length = 120)
    private String reference;

    @Column(length = 500)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private EntryStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, length = 30)
    private EntryType entryType;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "amount_minor", nullable = false)
    private long amountMinor;

    @Column(name = "reversed_entry_id")
    private UUID reversedEntryId;

    @Column(name = "idempotency_key", unique = true, length = 128)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "journalEntry", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    @OrderBy("direction ASC, createdAt ASC")
    private List<LedgerLine> lines = new ArrayList<>();

    protected JournalEntry() {
    }

    public JournalEntry(
            String reference,
            String description,
            EntryType entryType,
            String currency,
            long amountMinor,
            UUID reversedEntryId,
            String idempotencyKey
    ) {
        this.id = UUID.randomUUID();
        this.reference = reference;
        this.description = description;
        this.status = EntryStatus.POSTED;
        this.entryType = entryType;
        this.currency = currency;
        this.amountMinor = amountMinor;
        this.reversedEntryId = reversedEntryId;
        this.idempotencyKey = idempotencyKey;
        this.createdAt = Instant.now();
    }

    public void addLine(LedgerLine line) {
        this.lines.add(line);
    }

    public void markReversed() {
        this.status = EntryStatus.REVERSED;
    }

    public UUID getId() { return id; }
    public String getReference() { return reference; }
    public String getDescription() { return description; }
    public EntryStatus getStatus() { return status; }
    public EntryType getEntryType() { return entryType; }
    public String getCurrency() { return currency; }
    public long getAmountMinor() { return amountMinor; }
    public UUID getReversedEntryId() { return reversedEntryId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public Instant getCreatedAt() { return createdAt; }
    public List<LedgerLine> getLines() { return Collections.unmodifiableList(lines); }
}
