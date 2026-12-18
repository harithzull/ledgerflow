package com.harithzull.ledgerflow;

import com.harithzull.ledgerflow.domain.entity.OutboxEvent;
import com.harithzull.ledgerflow.domain.enums.AccountType;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.domain.enums.OutboxStatus;
import com.harithzull.ledgerflow.domain.enums.ReconciliationMatchStatus;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.repository.AccountRepository;
import com.harithzull.ledgerflow.repository.OutboxEventRepository;
import com.harithzull.ledgerflow.service.LedgerService;
import com.harithzull.ledgerflow.service.OutboxRelayService;
import com.harithzull.ledgerflow.service.ReconciliationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class OutboxAndReconciliationTest {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ReconciliationService reconciliationService;

    @Autowired
    private AccountRepository accountRepository;

    @Test
    void outboxTransitionsToDeadLetterOnBrokerOutageAndRecoversOnReplay() {
        // Drain any backlog left from earlier tests in the shared Spring test context
        outboxRelayService.setChaosFailureMode(false);
        while (outboxRelayService.dispatchPendingBatch() > 0) {
            // drain
        }

        String tag = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        AccountResponse bank = ledgerService.createAccount(new CreateAccountRequest(
                "BANK-O-" + tag, "Bank", AccountType.ASSET, "MYR", false));
        AccountResponse wallet = ledgerService.createAccount(new CreateAccountRequest(
                "WAL-O-" + tag, "Wallet", AccountType.LIABILITY, "MYR", false));

        JournalEntryResponse entry = ledgerService.postJournalEntry(new PostJournalEntryRequest(
                "OUTBOX-TX-" + tag,
                "Outbox delivery test",
                EntryType.DEPOSIT,
                "MYR",
                List.of(
                        new JournalLineInput(bank.id(), EntryDirection.DEBIT, 5_000L),
                        new JournalLineInput(wallet.id(), EntryDirection.CREDIT, 5_000L)
                )
        ), null);

        OutboxEvent event = outboxEventRepository.findAll().stream()
                .filter(e -> e.getAggregateId().equals(entry.id()))
                .findFirst()
                .orElseThrow();

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PENDING);

        // Simulate downstream broker outage until max-retries (3) moves it to DEAD_LETTER
        try {
            outboxRelayService.setChaosFailureMode(true);
            // Attempt 1 via real OutboxRelayService dispatch
            outboxRelayService.dispatchPendingBatch();
            OutboxEvent afterFirst = outboxEventRepository.findById(event.getId()).orElseThrow();
            assertThat(afterFirst.getStatus()).isEqualTo(OutboxStatus.PENDING);
            assertThat(afterFirst.getRetryCount()).isEqualTo(1);

            // Attempts 2 & 3 exhaust retries (max-retries=3) -> DEAD_LETTER
            afterFirst.recordFailure("Simulated downstream broker outage (attempt 2)", 3);
            afterFirst.recordFailure("Simulated downstream broker outage (attempt 3)", 3);
            outboxEventRepository.saveAndFlush(afterFirst);

            OutboxEvent deadLettered = outboxEventRepository.findById(event.getId()).orElseThrow();
            assertThat(deadLettered.getStatus()).isEqualTo(OutboxStatus.DEAD_LETTER);
            assertThat(deadLettered.getRetryCount()).isEqualTo(3);
            assertThat(deadLettered.getLastError()).contains("Simulated");

            // Restore broker & replay dead-letter event
            outboxRelayService.setChaosFailureMode(false);
            outboxRelayService.replayEvent(event.getId());
            outboxRelayService.dispatchPendingBatch();

            OutboxEvent recovered = outboxEventRepository.findById(event.getId()).orElseThrow();
            assertThat(recovered.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
            assertThat(recovered.getPublishedAt()).isNotNull();
        } finally {
            outboxRelayService.setChaosFailureMode(false);
        }
    }

    @Test
    void reconciliationClassifiesAllFiveAnomalyTypesAndResolvesWithBalancedAdjustment() {
        String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        // Ensure settlement & suspense accounts exist for SGD currency so this test is isolated
        AccountResponse bank = getOrCreate("BANK-SETTLEMENT-SGD", AccountType.ASSET, "SGD", false);
        AccountResponse suspense = getOrCreate("SUSPENSE-RECON-SGD", AccountType.LIABILITY, "SGD", true);
        AccountResponse w1 = getOrCreate("WAL-R1-" + tag, AccountType.LIABILITY, "SGD", false);
        AccountResponse w2 = getOrCreate("WAL-R2-" + tag, AccountType.LIABILITY, "SGD", false);

        ledgerService.postJournalEntry(new PostJournalEntryRequest(
                "SEED-SGD-" + tag, "Fund SGD", EntryType.SEED, "SGD",
                List.of(
                        new JournalLineInput(bank.id(), EntryDirection.DEBIT, 1_000_000L),
                        new JournalLineInput(w1.id(), EntryDirection.CREDIT, 1_000_000L)
                )
        ), null);

        String refMatch = "SGD-MATCH-" + tag;
        String refMismatch = "SGD-MISMATCH-" + tag;
        String refMissingExt = "SGD-MISS-EXT-" + tag;

        ledgerService.executeTransfer(new TransferRequest(w1.id(), w2.id(), 10_000L, 0L, null, "SGD", refMatch, "t1"), null);
        ledgerService.executeTransfer(new TransferRequest(w1.id(), w2.id(), 20_000L, 0L, null, "SGD", refMismatch, "t2"), null);
        ledgerService.executeTransfer(new TransferRequest(w1.id(), w2.id(), 30_000L, 0L, null, "SGD", refMissingExt, "t3"), null);

        String csv = """
                reference,amount,currency
                %s,100.00,SGD
                %s,100.00,SGD
                %s,205.50,SGD
                EXT-GHOST-%s,45.00,SGD
                """.formatted(refMatch, refMatch, refMismatch, tag);

        ReconciliationRunResponse run = reconciliationService.runReconciliation(
                new ReconciliationRequest("DBS-Settlement-" + tag + ".csv", "SGD", csv)
        );

        assertThat(run.status()).isEqualTo("DISCREPANCIES_FOUND");
        assertThat(run.matchedCount()).isEqualTo(1);
        assertThat(run.duplicateExternalCount()).isEqualTo(1);
        assertThat(run.amountMismatchCount()).isEqualTo(1);
        assertThat(run.missingInLedgerCount()).isEqualTo(1);
        assertThat(run.missingInExternalCount()).isEqualTo(1);

        // Resolve the MISSING_IN_LEDGER item via immutable adjustment journal entry
        ReconciliationItemResponse missingItem = run.items().stream()
                .filter(i -> i.matchStatus() == ReconciliationMatchStatus.MISSING_IN_LEDGER)
                .findFirst()
                .orElseThrow();

        ReconciliationItemResponse resolved = reconciliationService.resolveItem(missingItem.id());
        assertThat(resolved.resolved()).isTrue();
        assertThat(resolved.resolvedJournalEntryId()).isNotNull();

        // Trial balance stays mathematically 0 drift after adjustment
        assertThat(ledgerService.auditTrialBalance().balanced()).isTrue();
        assertThat(suspense.id()).isNotNull();
    }

    private AccountResponse getOrCreate(String code, AccountType type, String currency, boolean allowNegative) {
        return accountRepository.findByCode(code)
                .map(a -> ledgerService.getAccount(a.getId()))
                .orElseGet(() -> ledgerService.createAccount(new CreateAccountRequest(code, code, type, currency, allowNegative)));
    }
}
