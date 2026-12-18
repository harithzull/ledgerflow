package com.harithzull.ledgerflow;

import com.harithzull.ledgerflow.domain.enums.AccountType;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.service.LedgerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Full PostgreSQL 16 + Flyway integration test via Testcontainers.
 * Automatically executes in CI/Docker environments and skips gracefully when no local Docker daemon is running.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
        "ledgerflow.outbox.relay-enabled=false",
        "ledgerflow.seed.enabled=false"
})
class PostgresTestcontainersIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private LedgerService ledgerService;

    @Test
    void flywayMigrationAndDoubleEntryTransferWorkOnRealPostgres16() {
        AccountResponse bank = ledgerService.createAccount(new CreateAccountRequest(
                "PG-BANK", "Postgres Bank", AccountType.ASSET, "MYR", false));
        AccountResponse wallet = ledgerService.createAccount(new CreateAccountRequest(
                "PG-WALLET", "Postgres Wallet", AccountType.LIABILITY, "MYR", false));

        ledgerService.postJournalEntry(new PostJournalEntryRequest(
                "PG-SEED-001",
                "Postgres seed",
                EntryType.SEED,
                "MYR",
                List.of(
                        new JournalLineInput(bank.id(), EntryDirection.DEBIT, 100_000L),
                        new JournalLineInput(wallet.id(), EntryDirection.CREDIT, 100_000L)
                )
        ), "pg-idem-001");

        TrialBalanceAuditResponse audit = ledgerService.auditTrialBalance();
        assertThat(audit.balanced()).isTrue();
        assertThat(audit.totalDebitsMinor()).isEqualTo(100_000L);
        assertThat(audit.totalCreditsMinor()).isEqualTo(100_000L);
    }
}
