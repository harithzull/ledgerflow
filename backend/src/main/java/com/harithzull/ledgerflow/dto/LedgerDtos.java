package com.harithzull.ledgerflow.dto;

import com.harithzull.ledgerflow.domain.enums.AccountType;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryStatus;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.domain.enums.OutboxStatus;
import com.harithzull.ledgerflow.domain.enums.ReconciliationMatchStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class LedgerDtos {

    private LedgerDtos() {}

    public record CreateAccountRequest(
            @NotBlank @Size(max = 64) String code,
            @NotBlank @Size(max = 150) String name,
            @NotNull AccountType accountType,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO code") String currency,
            boolean allowNegative
    ) {}

    public record AccountResponse(
            UUID id,
            String code,
            String name,
            AccountType accountType,
            String currency,
            boolean allowNegative,
            long balanceMinor,
            String balanceFormatted,
            long version,
            Instant createdAt,
            Instant updatedAt
    ) {}

    public record TransferRequest(
            @NotNull UUID sourceAccountId,
            @NotNull UUID destinationAccountId,
            @Positive(message = "Amount must be > 0 minor units") long amountMinor,
            @PositiveOrZero(message = "Fee cannot be negative") long feeMinor,
            UUID feeAccountId,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
            @Size(max = 120) String reference,
            @Size(max = 500) String description
    ) {}

    public record JournalLineInput(
            @NotNull UUID accountId,
            @NotNull EntryDirection direction,
            @Positive long amountMinor
    ) {}

    public record PostJournalEntryRequest(
            @NotBlank @Size(max = 120) String reference,
            @Size(max = 500) String description,
            @NotNull EntryType entryType,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
            @NotEmpty @Size(min = 2) List<@Valid JournalLineInput> lines
    ) {}

    public record LedgerLineResponse(
            UUID id,
            UUID accountId,
            String accountCode,
            String accountName,
            EntryDirection direction,
            long amountMinor,
            long signedDeltaMinor,
            String currency
    ) {}

    public record JournalEntryResponse(
            UUID id,
            String reference,
            String description,
            EntryStatus status,
            EntryType entryType,
            String currency,
            long amountMinor,
            UUID reversedEntryId,
            String idempotencyKey,
            Instant createdAt,
            List<LedgerLineResponse> lines,
            boolean idempotentReplay
    ) {}

    public record ReversalRequest(
            @Size(max = 500) String reason
    ) {}

    public record AccountDriftDetail(
            UUID accountId,
            String accountCode,
            long cachedBalanceMinor,
            long computedBalanceMinor,
            long driftMinor
    ) {}

    public record TrialBalanceAuditResponse(
            boolean balanced,
            long totalDebitsMinor,
            long totalCreditsMinor,
            long trialBalanceDriftMinor,
            long assetsPlusExpensesMinor,
            long liabilitiesPlusEquityPlusRevenueMinor,
            long accountingEquationDriftMinor,
            int accountsChecked,
            List<AccountDriftDetail> accountDrifts,
            Map<String, Long> totalsByAccountType,
            Instant auditedAt
    ) {}

    public record OutboxEventResponse(
            UUID id,
            String aggregateType,
            UUID aggregateId,
            String eventType,
            OutboxStatus status,
            int retryCount,
            Instant nextAttemptAt,
            String lastError,
            Instant createdAt,
            Instant publishedAt,
            String payload
    ) {}

    public record OutboxSummaryResponse(
            long pendingCount,
            long publishedCount,
            long deadLetterCount,
            String transportMode,
            boolean chaosFailureMode,
            List<OutboxEventResponse> recentEvents
    ) {}

    public record ReconciliationRequest(
            @NotBlank @Size(max = 150) String sourceName,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
            @NotBlank String csvContent
    ) {}

    public record ReconciliationItemResponse(
            UUID id,
            String externalReference,
            Long externalAmountMinor,
            Long ledgerAmountMinor,
            long discrepancyMinor,
            ReconciliationMatchStatus matchStatus,
            UUID journalEntryId,
            String notes,
            boolean resolved,
            UUID resolvedJournalEntryId
    ) {}

    public record ReconciliationRunResponse(
            UUID id,
            String sourceName,
            String currency,
            int totalExternalRows,
            int matchedCount,
            int amountMismatchCount,
            int missingInLedgerCount,
            int missingInExternalCount,
            int duplicateExternalCount,
            long totalDiscrepancyMinor,
            String status,
            Instant createdAt,
            List<ReconciliationItemResponse> items
    ) {}

    public record ChaosSimulationRequest(
            @Min(5) @Max(200) int concurrentTransfers,
            @Min(1) @Max(50) int duplicateRetryBursts,
            @Min(1) @Max(30) int overdraftAttempts,
            boolean includeCorruptedReconciliation
    ) {}

    public record ChaosSimulationResponse(
            int concurrentTransfersRequested,
            int concurrentTransfersSucceeded,
            int duplicateRetriesSent,
            int duplicateRetriesSafelyReplayed,
            int overdraftAttemptsSent,
            int overdraftAttemptsBlocked,
            int deadlockErrors,
            long durationMs,
            boolean trialBalanceInvariantPassed,
            long trialBalanceDriftMinor,
            ReconciliationRunResponse reconciliationResult
    ) {}
}
