package com.harithzull.ledgerflow.config;

import com.harithzull.ledgerflow.domain.enums.AccountType;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.repository.AccountRepository;
import com.harithzull.ledgerflow.service.LedgerService;
import com.harithzull.ledgerflow.service.OutboxRelayService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class SeedDataInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedDataInitializer.class);

    private final AccountRepository accountRepository;
    private final LedgerService ledgerService;
    private final OutboxRelayService outboxRelayService;
    private final boolean seedEnabled;

    public SeedDataInitializer(
            AccountRepository accountRepository,
            LedgerService ledgerService,
            OutboxRelayService outboxRelayService,
            @Value("${ledgerflow.seed.enabled:true}") boolean seedEnabled
    ) {
        this.accountRepository = accountRepository;
        this.ledgerService = ledgerService;
        this.outboxRelayService = outboxRelayService;
        this.seedEnabled = seedEnabled;
    }

    @Override
    public void run(String... args) {
        if (!seedEnabled || accountRepository.count() > 0) {
            return;
        }

        log.info("Seeding initial LedgerFlow Chart of Accounts and balanced opening entries...");

        AccountResponse bank = ledgerService.createAccount(new CreateAccountRequest(
                "BANK-SETTLEMENT-MYR", "Maybank Corporate Settlement Pool", AccountType.ASSET, "MYR", false));
        AccountResponse dealerA = ledgerService.createAccount(new CreateAccountRequest(
                "MERCHANT-PERODUA-DEALER", "Perodua Rawang Dealer Wallet", AccountType.LIABILITY, "MYR", false));
        AccountResponse merchantB = ledgerService.createAccount(new CreateAccountRequest(
                "MERCHANT-KL-RETAIL", "KL Central Retail Settlement", AccountType.LIABILITY, "MYR", false));
        AccountResponse supplierC = ledgerService.createAccount(new CreateAccountRequest(
                "MERCHANT-PENANG-PARTS", "Penang Auto Parts Supplier", AccountType.LIABILITY, "MYR", false));
        AccountResponse feeRevenue = ledgerService.createAccount(new CreateAccountRequest(
                "FEE-REVENUE-MYR", "Platform Processing Fee Revenue", AccountType.REVENUE, "MYR", false));
        ledgerService.createAccount(new CreateAccountRequest(
                "SUSPENSE-RECON-MYR", "Reconciliation Suspense Clearing", AccountType.LIABILITY, "MYR", true));

        // Balanced opening deposits: DEBIT Bank Settlement (Asset), CREDIT Dealer/Merchant Wallets (Liability)
        ledgerService.postJournalEntry(new PostJournalEntryRequest(
                "SEED-OPENING-001",
                "Initial bank settlement funding across dealer and merchant wallets",
                EntryType.SEED,
                "MYR",
                List.of(
                        new JournalLineInput(bank.id(), EntryDirection.DEBIT, 50_000_000L), // RM 500,000.00
                        new JournalLineInput(dealerA.id(), EntryDirection.CREDIT, 25_000_000L), // RM 250,000.00
                        new JournalLineInput(merchantB.id(), EntryDirection.CREDIT, 15_000_000L), // RM 150,000.00
                        new JournalLineInput(supplierC.id(), EntryDirection.CREDIT, 10_000_000L)  // RM 100,000.00
                )
        ), "seed-opening-001");

        // Sample real-world multi-leg transfers (with platform fee split)
        ledgerService.executeTransfer(new TransferRequest(
                dealerA.id(), supplierC.id(), 450_000L, 2_500L, feeRevenue.id(),
                "MYR", "TXN-2026-1001", "Parts procurement settlement - Batch #41"
        ), "seed-txn-1001");

        ledgerService.executeTransfer(new TransferRequest(
                merchantB.id(), dealerA.id(), 185_000L, 1_500L, feeRevenue.id(),
                "MYR", "TXN-2026-1002", "Vehicle accessory invoice settlement"
        ), "seed-txn-1002");

        ledgerService.executeTransfer(new TransferRequest(
                dealerA.id(), merchantB.id(), 92_500L, 1_000L, feeRevenue.id(),
                "MYR", "TXN-2026-1003", "Warranty credit reimbursement"
        ), "seed-txn-1003");

        ledgerService.executeTransfer(new TransferRequest(
                supplierC.id(), merchantB.id(), 310_000L, 2_000L, feeRevenue.id(),
                "MYR", "TXN-2026-1004", "Quarterly rebate distribution"
        ), "seed-txn-1004");

        outboxRelayService.dispatchPendingBatch();
        log.info("LedgerFlow seed data initialized cleanly.");
    }
}
