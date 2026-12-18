package com.harithzull.ledgerflow;

import com.harithzull.ledgerflow.domain.enums.AccountType;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryStatus;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.exception.IdempotencyConflictException;
import com.harithzull.ledgerflow.exception.InsufficientFundsException;
import com.harithzull.ledgerflow.exception.LedgerInvariantViolationException;
import com.harithzull.ledgerflow.service.LedgerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class LedgerEngineIntegrationTest {

    @Autowired
    private LedgerService ledgerService;

    @Test
    void multiLegTransferWithFeeSplitAndImmutableReversalMaintainsZeroDrift() {
        String tag = shortTag();
        AccountResponse bank = create("BANK-" + tag, AccountType.ASSET, false);
        AccountResponse alice = create("ALICE-" + tag, AccountType.LIABILITY, false);
        AccountResponse bob = create("BOB-" + tag, AccountType.LIABILITY, false);
        AccountResponse fees = create("FEES-" + tag, AccountType.REVENUE, false);

        // Fund Alice with RM 1,000.00 (100,000 minor units)
        fundWallet(bank.id(), alice.id(), 100_000L, "FUND-" + tag);

        // Transfer RM 250.00 from Alice to Bob with RM 2.50 platform fee
        JournalEntryResponse tx = ledgerService.executeTransfer(
                new TransferRequest(alice.id(), bob.id(), 25_000L, 250L, fees.id(), "MYR", "TX-" + tag, "Invoice payment"),
                "idem-tx-" + tag
        );

        assertThat(tx.idempotentReplay()).isFalse();
        assertThat(tx.lines()).hasSize(3);
        assertThat(ledgerService.getAccount(alice.id()).balanceMinor()).isEqualTo(75_000L);
        assertThat(ledgerService.getAccount(bob.id()).balanceMinor()).isEqualTo(24_750L);
        assertThat(ledgerService.getAccount(fees.id()).balanceMinor()).isEqualTo(250L);

        // Immutable reversal restores exact original balances without deleting history
        JournalEntryResponse reversal = ledgerService.reverseJournalEntry(tx.id(), "Customer refund");
        assertThat(reversal.entryType()).isEqualTo(EntryType.REVERSAL);
        assertThat(reversal.reversedEntryId()).isEqualTo(tx.id());
        assertThat(ledgerService.getJournalEntry(tx.id()).status()).isEqualTo(EntryStatus.REVERSED);

        assertThat(ledgerService.getAccount(alice.id()).balanceMinor()).isEqualTo(100_000L);
        assertThat(ledgerService.getAccount(bob.id()).balanceMinor()).isEqualTo(0L);
        assertThat(ledgerService.getAccount(fees.id()).balanceMinor()).isEqualTo(0L);

        TrialBalanceAuditResponse audit = ledgerService.auditTrialBalance();
        assertThat(audit.balanced()).isTrue();
        assertThat(audit.trialBalanceDriftMinor()).isZero();
        assertThat(audit.accountingEquationDriftMinor()).isZero();
        assertThat(audit.accountDrifts()).isEmpty();
    }

    @Test
    void unbalancedJournalEntryIsRejected() {
        String tag = shortTag();
        AccountResponse bank = create("BANK-U-" + tag, AccountType.ASSET, false);
        AccountResponse wallet = create("WAL-U-" + tag, AccountType.LIABILITY, false);

        PostJournalEntryRequest unbalanced = new PostJournalEntryRequest(
                "UNBAL-" + tag,
                "Intentional unbalanced entry",
                EntryType.DEPOSIT,
                "MYR",
                List.of(
                        new JournalLineInput(bank.id(), EntryDirection.DEBIT, 10_000L),
                        new JournalLineInput(wallet.id(), EntryDirection.CREDIT, 9_999L)
                )
        );

        assertThatThrownBy(() -> ledgerService.postJournalEntry(unbalanced, null))
                .isInstanceOf(LedgerInvariantViolationException.class)
                .hasMessageContaining("Unbalanced journal entry");
    }

    @Test
    void idempotencyKeyReplaysSamePayloadAndRejectsMutatedPayload() {
        String tag = shortTag();
        AccountResponse bank = create("BANK-I-" + tag, AccountType.ASSET, false);
        AccountResponse alice = create("ALICE-I-" + tag, AccountType.LIABILITY, false);
        AccountResponse bob = create("BOB-I-" + tag, AccountType.LIABILITY, false);
        fundWallet(bank.id(), alice.id(), 50_000L, "FUND-I-" + tag);

        String key = "idem-guard-" + tag;
        TransferRequest req = new TransferRequest(
                alice.id(), bob.id(), 10_000L, 0L, null, "MYR", "TX-I-" + tag, "Order #88"
        );

        JournalEntryResponse first = ledgerService.executeTransfer(req, key);
        JournalEntryResponse second = ledgerService.executeTransfer(req, key);

        assertThat(first.idempotentReplay()).isFalse();
        assertThat(second.idempotentReplay()).isTrue();
        assertThat(second.id()).isEqualTo(first.id());
        // Charged strictly ONCE
        assertThat(ledgerService.getAccount(alice.id()).balanceMinor()).isEqualTo(40_000L);
        assertThat(ledgerService.getAccount(bob.id()).balanceMinor()).isEqualTo(10_000L);

        // Mutated payload with SAME key -> 409 Conflict
        TransferRequest mutated = new TransferRequest(
                alice.id(), bob.id(), 20_000L, 0L, null, "MYR", "TX-I-" + tag, "Order #88"
        );
        assertThatThrownBy(() -> ledgerService.executeTransfer(mutated, key))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("different request payload");
    }

    @Test
    void concurrentBidirectionalTransfersAndOverdraftStormHaveZeroDeadlocksAndZeroDrift() throws Exception {
        String tag = shortTag();
        AccountResponse bank = create("BANK-C-" + tag, AccountType.ASSET, false);
        AccountResponse a = create("WAL-A-" + tag, AccountType.LIABILITY, false);
        AccountResponse b = create("WAL-B-" + tag, AccountType.LIABILITY, false);
        fundWallet(bank.id(), a.id(), 50_000L, "FUND-CA-" + tag);
        fundWallet(bank.id(), b.id(), 50_000L, "FUND-CB-" + tag);

        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger overdraftBlocked = new AtomicInteger();
        List<Callable<Void>> tasks = new ArrayList<>();

        // 40 bidirectional transfers racing A <-> B simultaneously (classic deadlock scenario without ordered locks)
        for (int i = 0; i < 40; i++) {
            final int idx = i;
            UUID src = (idx % 2 == 0) ? a.id() : b.id();
            UUID dst = (idx % 2 == 0) ? b.id() : a.id();
            tasks.add(() -> {
                startGate.await();
                ledgerService.executeTransfer(
                        new TransferRequest(src, dst, 1_000L, 0L, null, "MYR", "CONC-" + tag + "-" + idx, "Stress"),
                        "conc-key-" + tag + "-" + idx
                );
                succeeded.incrementAndGet();
                return null;
            });
        }

        // 10 simultaneous overdraft attempts trying to steal RM 800 from a RM 500 balance
        for (int i = 0; i < 10; i++) {
            final int idx = i;
            tasks.add(() -> {
                startGate.await();
                try {
                    ledgerService.executeTransfer(
                            new TransferRequest(a.id(), b.id(), 80_000L, 0L, null, "MYR", "OD-" + tag + "-" + idx, "Overdraft"),
                            "od-key-" + tag + "-" + idx
                    );
                } catch (InsufficientFundsException ex) {
                    overdraftBlocked.incrementAndGet();
                }
                return null;
            });
        }

        List<Future<Void>> futures = new ArrayList<>();
        for (Callable<Void> task : tasks) {
            futures.add(pool.submit(task));
        }
        startGate.countDown();

        for (Future<Void> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertThat(succeeded.get()).isEqualTo(40);
        assertThat(overdraftBlocked.get()).isEqualTo(10);

        // Exact conservation of money: A + B must STILL equal 100,000 minor units
        long balA = ledgerService.getAccount(a.id()).balanceMinor();
        long balB = ledgerService.getAccount(b.id()).balanceMinor();
        assertThat(balA).isGreaterThanOrEqualTo(0L);
        assertThat(balB).isGreaterThanOrEqualTo(0L);
        assertThat(balA + balB).isEqualTo(100_000L);

        TrialBalanceAuditResponse audit = ledgerService.auditTrialBalance();
        assertThat(audit.balanced()).isTrue();
        assertThat(audit.trialBalanceDriftMinor()).isZero();
        assertThat(audit.accountDrifts()).isEmpty();
    }

    private AccountResponse create(String code, AccountType type, boolean allowNegative) {
        return ledgerService.createAccount(new CreateAccountRequest(code, code, type, "MYR", allowNegative));
    }

    private void fundWallet(UUID bankAssetId, UUID walletLiabilityId, long amountMinor, String ref) {
        ledgerService.postJournalEntry(new PostJournalEntryRequest(
                ref,
                "Test funding",
                EntryType.SEED,
                "MYR",
                List.of(
                        new JournalLineInput(bankAssetId, EntryDirection.DEBIT, amountMinor),
                        new JournalLineInput(walletLiabilityId, EntryDirection.CREDIT, amountMinor)
                )
        ), null);
    }

    private static String shortTag() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
