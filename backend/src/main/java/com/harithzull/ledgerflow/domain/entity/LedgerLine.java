package com.harithzull.ledgerflow.domain.entity;

import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ledger_lines")
public class LedgerLine {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "journal_entry_id", nullable = false)
    private JournalEntry journalEntry;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private EntryDirection direction;

    @Column(name = "amount_minor", nullable = false)
    private long amountMinor;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "signed_delta_minor", nullable = false)
    private long signedDeltaMinor;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected LedgerLine() {
    }

    public LedgerLine(
            JournalEntry journalEntry,
            Account account,
            EntryDirection direction,
            long amountMinor,
            String currency,
            long signedDeltaMinor
    ) {
        this.id = UUID.randomUUID();
        this.journalEntry = journalEntry;
        this.account = account;
        this.direction = direction;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.signedDeltaMinor = signedDeltaMinor;
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public JournalEntry getJournalEntry() { return journalEntry; }
    public Account getAccount() { return account; }
    public EntryDirection getDirection() { return direction; }
    public long getAmountMinor() { return amountMinor; }
    public String getCurrency() { return currency; }
    public long getSignedDeltaMinor() { return signedDeltaMinor; }
    public Instant getCreatedAt() { return createdAt; }
}
