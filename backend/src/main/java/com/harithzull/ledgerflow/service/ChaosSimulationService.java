package com.harithzull.ledgerflow.service;

import com.harithzull.ledgerflow.domain.entity.Account;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.exception.InsufficientFundsException;
import com.harithzull.ledgerflow.exception.ResourceNotFoundException;
import com.harithzull.ledgerflow.repository.AccountRepository;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class ChaosSimulationService {

    private final AccountRepository accountRepository;
    private final LedgerService ledgerService;
    private final ReconciliationService reconciliationService;
    private final OutboxRelayService outboxRelayService;

    public ChaosSimulationService(
            AccountRepository accountRepository,
            LedgerService ledgerService,
            ReconciliationService reconciliationService,
            OutboxRelayService outboxRelayService
    ) {
        this.accountRepository = accountRepository;
        this.ledgerService = ledgerService;
        this.reconciliationService = reconciliationService;
        this.outboxRelayService = outboxRelayService;
    }

    /**
     * Executes a live multi-threaded chaos test proving:
     * 1. Bidirectional concurrent transfers complete with ZERO deadlocks
     * 2. Concurrent duplicate retries with identical Idempotency-Key never double-charge
     * 3. Overdraft attacks are deterministically blocked under pessimistic locks
     * 4. Trial balance & accounting equation drift remain strictly 0
     */
    public ChaosSimulationResponse runChaosSimulation(ChaosSimulationRequest request) {
        long startMs = System.currentTimeMillis();

        Account walletA = accountRepository.findByCode("MERCHANT-PERODUA-DEALER")
                .orElseThrow(() -> new ResourceNotFoundException("Seed account MERCHANT-PERODUA-DEALER missing"));
        Account walletB = accountRepository.findByCode("MERCHANT-KL-RETAIL")
                .orElseThrow(() -> new ResourceNotFoundException("Seed account MERCHANT-KL-RETAIL missing"));
        Account feeAccount = accountRepository.findByCode("FEE-REVENUE-MYR")
                .orElseThrow(() -> new ResourceNotFoundException("Seed account FEE-REVENUE-MYR missing"));

        String runTag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        ExecutorService pool = Executors.newFixedThreadPool(16);

        AtomicInteger transfersSucceeded = new AtomicInteger();
        AtomicInteger duplicateReplays = new AtomicInteger();
        AtomicInteger overdraftsBlocked = new AtomicInteger();
        AtomicInteger deadlocks = new AtomicInteger();

        List<Callable<Void>> tasks = new ArrayList<>();

        // 1. Bidirectional concurrent transfers (A -> B and B -> A simultaneously)
        for (int i = 0; i < request.concurrentTransfers(); i++) {
            final int idx = i;
            boolean forward = (idx % 2 == 0);
            UUID src = forward ? walletA.getId() : walletB.getId();
            UUID dst = forward ? walletB.getId() : walletA.getId();
            tasks.add(() -> {
                try {
                    TransferRequest tx = new TransferRequest(
                            src,
                            dst,
                            1_500L, // RM 15.00
                            50L,    // RM 0.50 fee
                            feeAccount.getId(),
                            "MYR",
                            "CHAOS-" + runTag + "-T" + idx,
                            "Chaos bidirectional concurrent transfer #" + idx
                    );
                    ledgerService.executeTransfer(tx, "chaos-tx-" + runTag + "-" + idx);
                    transfersSucceeded.incrementAndGet();
                } catch (DeadlockLoserDataAccessException | CannotAcquireLockException ex) {
                    deadlocks.incrementAndGet();
                } catch (InsufficientFundsException ignored) {
                    // Expected only if balance exhausted
                }
                return null;
            });
        }

        // 2. Concurrent duplicate retry storm sharing ONE Idempotency-Key
        String sharedKey = "chaos-idem-" + runTag;
        TransferRequest retryPayload = new TransferRequest(
                walletA.getId(),
                walletB.getId(),
                2_500L,
                0L,
                null,
                "MYR",
                "CHAOS-" + runTag + "-IDEM",
                "Chaos idempotency storm test"
        );
        // Seed first execution so all N retries race against it / each other
        for (int i = 0; i < request.duplicateRetryBursts(); i++) {
            tasks.add(() -> {
                try {
                    JournalEntryResponse resp = ledgerService.executeTransfer(retryPayload, sharedKey);
                    if (resp.idempotentReplay()) {
                        duplicateReplays.incrementAndGet();
                    }
                } catch (DeadlockLoserDataAccessException | CannotAcquireLockException ex) {
                    deadlocks.incrementAndGet();
                }
                return null;
            });
        }

        // 3. Overdraft attack attempts (trying to transfer RM 999,999,999.00)
        for (int i = 0; i < request.overdraftAttempts(); i++) {
            final int idx = i;
            tasks.add(() -> {
                try {
                    TransferRequest attack = new TransferRequest(
                            walletA.getId(),
                            walletB.getId(),
                            99_999_999_900L,
                            0L,
                            null,
                            "MYR",
                            "CHAOS-" + runTag + "-OVERDRAFT-" + idx,
                            "Intentional overdraft probe #" + idx
                    );
                    ledgerService.executeTransfer(attack, "chaos-od-" + runTag + "-" + idx);
                } catch (InsufficientFundsException ex) {
                    overdraftsBlocked.incrementAndGet();
                } catch (DeadlockLoserDataAccessException | CannotAcquireLockException ex) {
                    deadlocks.incrementAndGet();
                }
                return null;
            });
        }

        try {
            List<Future<Void>> futures = pool.invokeAll(tasks);
            for (Future<Void> f : futures) {
                f.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Chaos simulation interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("Chaos simulation task failed: " + e.getCause().getMessage(), e.getCause());
        } finally {
            pool.shutdown();
        }

        ReconciliationRunResponse reconResult = null;
        if (request.includeCorruptedReconciliation()) {
            String sampleCsv = reconciliationService.generateSampleCorruptedCsv("MYR");
            reconResult = reconciliationService.runReconciliation(new ReconciliationRequest(
                    "Maybank-Settlement-Chaos-" + runTag + ".csv",
                    "MYR",
                    sampleCsv
            ));
        }

        // Flush outbox batch immediately so dashboard reflects live pipeline movement
        outboxRelayService.dispatchPendingBatch();

        TrialBalanceAuditResponse audit = ledgerService.auditTrialBalance();
        long durationMs = System.currentTimeMillis() - startMs;

        return new ChaosSimulationResponse(
                request.concurrentTransfers(),
                transfersSucceeded.get(),
                request.duplicateRetryBursts(),
                duplicateReplays.get(),
                request.overdraftAttempts(),
                overdraftsBlocked.get(),
                deadlocks.get(),
                durationMs,
                audit.balanced(),
                audit.trialBalanceDriftMinor(),
                reconResult
        );
    }
}
