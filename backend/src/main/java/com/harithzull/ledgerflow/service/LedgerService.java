package com.harithzull.ledgerflow.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.harithzull.ledgerflow.domain.entity.Account;
import com.harithzull.ledgerflow.domain.entity.IdempotencyRecord;
import com.harithzull.ledgerflow.domain.entity.JournalEntry;
import com.harithzull.ledgerflow.domain.entity.LedgerLine;
import com.harithzull.ledgerflow.domain.entity.OutboxEvent;
import com.harithzull.ledgerflow.domain.enums.AccountType;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryStatus;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.exception.*;
import com.harithzull.ledgerflow.metrics.LedgerMetrics;
import com.harithzull.ledgerflow.repository.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class LedgerService {

    private final AccountRepository accountRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerLineRepository ledgerLineRepository;
    private final IdempotencyRecordRepository idempotencyRecordRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final RequestHasher requestHasher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final LedgerMetrics metrics;

    public LedgerService(
            AccountRepository accountRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerLineRepository ledgerLineRepository,
            IdempotencyRecordRepository idempotencyRecordRepository,
            OutboxEventRepository outboxEventRepository,
            RequestHasher requestHasher,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate,
            LedgerMetrics metrics
    ) {
        this.accountRepository = accountRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerLineRepository = ledgerLineRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.requestHasher = requestHasher;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    @Transactional
    public AccountResponse createAccount(CreateAccountRequest request) {
        String normalizedCode = request.code().trim().toUpperCase(Locale.ROOT);
        if (accountRepository.existsByCode(normalizedCode)) {
            throw new DuplicateResourceException("Account code already exists: " + normalizedCode);
        }
        Account account = new Account(
                normalizedCode,
                request.name().trim(),
                request.accountType(),
                request.currency().toUpperCase(Locale.ROOT),
                request.allowNegative()
        );
        return toAccountResponse(accountRepository.save(account));
    }

    @Transactional(readOnly = true)
    public List<AccountResponse> listAccounts() {
        return accountRepository.findAllByOrderByCodeAsc().stream()
                .map(this::toAccountResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccount(UUID accountId) {
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found: " + accountId));
        return toAccountResponse(account);
    }

    @Transactional(readOnly = true)
    public List<JournalEntryResponse> listJournalEntries(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return journalEntryRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, safeLimit)).stream()
                .map(entry -> toJournalEntryResponse(entry, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public JournalEntryResponse getJournalEntry(UUID entryId) {
        JournalEntry entry = journalEntryRepository.findWithLinesById(entryId)
                .orElseThrow(() -> new ResourceNotFoundException("Journal entry not found: " + entryId));
        return toJournalEntryResponse(entry, false);
    }

    /**
     * Executes a double-entry transfer with optional multi-leg fee split.
     * Protected by:
     * 1. SHA-256 Idempotency-Key deduplication (concurrent-safe)
     * 2. Deterministic UUID-ordered pessimistic write locks (deadlock-free)
     * 3. Atomic Transactional Outbox persistence
     */
    public JournalEntryResponse executeTransfer(TransferRequest request, String idempotencyKey) {
        return metrics.getTransferTimer().record(() -> {
            if (request.sourceAccountId().equals(request.destinationAccountId())) {
                throw new LedgerInvariantViolationException("Source and destination accounts must differ");
            }
            if (request.feeMinor() >= request.amountMinor()) {
                throw new LedgerInvariantViolationException("Fee must be strictly less than transfer amount");
            }
            if (request.feeMinor() > 0 && request.feeAccountId() == null) {
                throw new LedgerInvariantViolationException("feeAccountId is required when feeMinor > 0");
            }

            String requestHash = requestHasher.sha256(request);

            // Fast-path idempotency replay check
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                Optional<JournalEntryResponse> replayed = checkIdempotencyReplay(idempotencyKey, requestHash);
                if (replayed.isPresent()) {
                    return replayed.get();
                }
            }

            try {
                return transactionTemplate.execute(status -> {
                    // Re-check inside transaction in case of race
                    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                        Optional<JournalEntryResponse> replayed = checkIdempotencyReplay(idempotencyKey, requestHash);
                        if (replayed.isPresent()) {
                            return replayed.get();
                        }
                    }

                    // Acquire deterministic UUID-ordered pessimistic write locks FIRST so Hibernate's
                    // 1st-level cache never holds a stale unlocked snapshot of any account row.
                    List<UUID> idsToLock = new ArrayList<>();
                    idsToLock.add(request.sourceAccountId());
                    idsToLock.add(request.destinationAccountId());
                    if (request.feeMinor() > 0 && request.feeAccountId() != null) {
                        idsToLock.add(request.feeAccountId());
                    }
                    List<UUID> sortedIds = idsToLock.stream().distinct().sorted().toList();
                    List<Account> lockedAccounts = accountRepository.findAllByIdInForUpdateOrdered(sortedIds);

                    // Re-check idempotency AFTER acquiring the ordered account locks:
                    // any concurrent racing request with the same key & accounts has now committed.
                    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                        Optional<JournalEntryResponse> replayedAfterLock = checkIdempotencyReplay(idempotencyKey, requestHash);
                        if (replayedAfterLock.isPresent()) {
                            return replayedAfterLock.get();
                        }
                    }

                    Map<UUID, Account> lockedMap = lockedAccounts.stream()
                            .collect(Collectors.toMap(Account::getId, a -> a));

                    Account src = lockedMap.get(request.sourceAccountId());
                    if (src == null) {
                        throw new ResourceNotFoundException("Source account not found: " + request.sourceAccountId());
                    }
                    Account dst = lockedMap.get(request.destinationAccountId());
                    if (dst == null) {
                        throw new ResourceNotFoundException("Destination account not found: " + request.destinationAccountId());
                    }

                    if (src.getAccountType().isDebitNormal() != dst.getAccountType().isDebitNormal()) {
                        throw new LedgerInvariantViolationException(
                                "Direct transfer requires accounts with matching accounting normality (e.g. LIABILITY->LIABILITY or ASSET->ASSET). Use /api/v1/journal-entries for cross-type postings."
                        );
                    }

                    List<JournalLineInput> legs = new ArrayList<>();
                    if (src.getAccountType().isDebitNormal()) {
                        // ASSET -> ASSET transfer: CREDIT source (-), DEBIT destination (+)
                        if (request.feeMinor() > 0) {
                            throw new LedgerInvariantViolationException("Fee split transfers are supported for LIABILITY wallet transfers");
                        }
                        legs.add(new JournalLineInput(request.sourceAccountId(), EntryDirection.CREDIT, request.amountMinor()));
                        legs.add(new JournalLineInput(request.destinationAccountId(), EntryDirection.DEBIT, request.amountMinor()));
                    } else {
                        // LIABILITY -> LIABILITY transfer: DEBIT source (-), CREDIT destination (+net), CREDIT fee revenue (+fee)
                        long netToDestination = request.amountMinor() - request.feeMinor();
                        legs.add(new JournalLineInput(request.sourceAccountId(), EntryDirection.DEBIT, request.amountMinor()));
                        legs.add(new JournalLineInput(request.destinationAccountId(), EntryDirection.CREDIT, netToDestination));
                        if (request.feeMinor() > 0) {
                            legs.add(new JournalLineInput(request.feeAccountId(), EntryDirection.CREDIT, request.feeMinor()));
                        }
                    }

                    String reference = (request.reference() == null || request.reference().isBlank())
                            ? "TXN-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase(Locale.ROOT)
                            : request.reference().trim();

                    JournalEntry entry = executeCorePostingWithLockedAccounts(
                            reference,
                            request.description() != null ? request.description() : "Ledger transfer",
                            EntryType.TRANSFER,
                            request.currency().toUpperCase(Locale.ROOT),
                            legs,
                            lockedAccounts,
                            null,
                            idempotencyKey,
                            "LEDGER_ENTRY_POSTED"
                    );
                    JournalEntryResponse response = toJournalEntryResponse(entry, false);
                    if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                        persistIdempotencyRecord(idempotencyKey, requestHash, 201, response);
                    }
                    return response;
                });
            } catch (DataIntegrityViolationException ex) {
                // Concurrent duplicate retry raced with an in-flight commit on the exact same Idempotency-Key
                if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                    Optional<JournalEntryResponse> replayed = checkIdempotencyReplay(idempotencyKey, requestHash);
                    if (replayed.isPresent()) {
                        return replayed.get();
                    }
                }
                throw new DuplicateResourceException("Duplicate reference or idempotency collision: " + ex.getMostSpecificCause().getMessage());
            }
        });
    }

    /**
     * Posts an arbitrary balanced multi-leg journal entry (DEPOSITS, ADJUSTMENTS, SEED, multi-party splits).
     */
    public JournalEntryResponse postJournalEntry(PostJournalEntryRequest request, String idempotencyKey) {
        String requestHash = requestHasher.sha256(request);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<JournalEntryResponse> replayed = checkIdempotencyReplay(idempotencyKey, requestHash);
            if (replayed.isPresent()) {
                return replayed.get();
            }
        }

        try {
            return transactionTemplate.execute(status -> {
                List<UUID> sortedIds = request.lines().stream()
                        .map(JournalLineInput::accountId)
                        .distinct()
                        .sorted()
                        .toList();
                List<Account> lockedAccounts = accountRepository.findAllByIdInForUpdateOrdered(sortedIds);
                if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                    Optional<JournalEntryResponse> replayed = checkIdempotencyReplay(idempotencyKey, requestHash);
                    if (replayed.isPresent()) {
                        return replayed.get();
                    }
                }
                JournalEntry entry = executeCorePostingWithLockedAccounts(
                        request.reference().trim(),
                        request.description(),
                        request.entryType(),
                        request.currency().toUpperCase(Locale.ROOT),
                        request.lines(),
                        lockedAccounts,
                        null,
                        idempotencyKey,
                        "LEDGER_ENTRY_POSTED"
                );
                JournalEntryResponse response = toJournalEntryResponse(entry, false);
                if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                    persistIdempotencyRecord(idempotencyKey, requestHash, 201, response);
                }
                return response;
            });
        } catch (DataIntegrityViolationException ex) {
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                Optional<JournalEntryResponse> replayed = checkIdempotencyReplay(idempotencyKey, requestHash);
                if (replayed.isPresent()) {
                    return replayed.get();
                }
            }
            throw new DuplicateResourceException("Duplicate journal entry reference: " + request.reference());
        }
    }

    /**
     * Immutable accounting reversal: never mutates or deletes ledger lines.
     * Instead appends a mirror REVERSAL entry flipping every DEBIT <-> CREDIT leg.
     */
    @Transactional
    public JournalEntryResponse reverseJournalEntry(UUID originalEntryId, String reason) {
        JournalEntry original = journalEntryRepository.findWithLinesById(originalEntryId)
                .orElseThrow(() -> new ResourceNotFoundException("Journal entry not found: " + originalEntryId));

        if (original.getStatus() == EntryStatus.REVERSED) {
            throw new DuplicateResourceException("Journal entry is already reversed: " + original.getReference());
        }
        if (original.getEntryType() == EntryType.REVERSAL) {
            throw new LedgerInvariantViolationException("Cannot reverse a reversal entry directly");
        }

        List<JournalLineInput> oppositeLegs = original.getLines().stream()
                .map(l -> new JournalLineInput(l.getAccount().getId(), l.getDirection().opposite(), l.getAmountMinor()))
                .toList();

        String revRef = "REV-" + original.getReference();
        String revDesc = (reason == null || reason.isBlank())
                ? "Immutable reversal of " + original.getReference()
                : "Reversal of " + original.getReference() + ": " + reason;

        JournalEntry reversal = executeCorePosting(
                revRef,
                revDesc,
                EntryType.REVERSAL,
                original.getCurrency(),
                oppositeLegs,
                original.getId(),
                null,
                "LEDGER_ENTRY_REVERSED"
        );

        original.markReversed();
        journalEntryRepository.save(original);
        metrics.recordReversal();
        return toJournalEntryResponse(reversal, false);
    }

    /**
     * Full mathematical audit of the ledger:
     * 1. SUM(DEBIT lines) == SUM(CREDIT lines)
     * 2. Every account's cached balance == SUM(its immutable ledger_lines)
     * 3. Accounting equation: (Assets + Expenses) == (Liabilities + Equity + Revenue)
     */
    @Transactional(readOnly = true)
    public TrialBalanceAuditResponse auditTrialBalance() {
        long totalDebits = ledgerLineRepository.sumAmountByDirection(EntryDirection.DEBIT);
        long totalCredits = ledgerLineRepository.sumAmountByDirection(EntryDirection.CREDIT);
        long trialDrift = totalDebits - totalCredits;

        List<Account> accounts = accountRepository.findAllByOrderByCodeAsc();
        Map<UUID, Long> computedByAccount = new HashMap<>();
        for (Object[] row : ledgerLineRepository.sumSignedDeltaGroupedByAccount()) {
            computedByAccount.put((UUID) row[0], ((Number) row[1]).longValue());
        }

        List<AccountDriftDetail> drifts = new ArrayList<>();
        Map<String, Long> totalsByType = new LinkedHashMap<>();
        for (AccountType type : AccountType.values()) {
            totalsByType.put(type.name(), 0L);
        }

        for (Account account : accounts) {
            long computed = computedByAccount.getOrDefault(account.getId(), 0L);
            long diff = account.getBalanceMinor() - computed;
            if (diff != 0) {
                drifts.add(new AccountDriftDetail(
                        account.getId(),
                        account.getCode(),
                        account.getBalanceMinor(),
                        computed,
                        diff
                ));
            }
            totalsByType.merge(account.getAccountType().name(), account.getBalanceMinor(), Long::sum);
        }

        long leftSide = totalsByType.get(AccountType.ASSET.name()) + totalsByType.get(AccountType.EXPENSE.name());
        long rightSide = totalsByType.get(AccountType.LIABILITY.name())
                + totalsByType.get(AccountType.EQUITY.name())
                + totalsByType.get(AccountType.REVENUE.name());
        long eqDrift = leftSide - rightSide;

        boolean isBalanced = trialDrift == 0 && eqDrift == 0 && drifts.isEmpty();

        return new TrialBalanceAuditResponse(
                isBalanced,
                totalDebits,
                totalCredits,
                trialDrift,
                leftSide,
                rightSide,
                eqDrift,
                accounts.size(),
                drifts,
                totalsByType,
                Instant.now()
        );
    }

    private JournalEntryResponse postJournalEntryInternal(PostJournalEntryRequest request, String idempotencyKey) {
        JournalEntry entry = executeCorePosting(
                request.reference().trim(),
                request.description(),
                request.entryType(),
                request.currency().toUpperCase(Locale.ROOT),
                request.lines(),
                null,
                idempotencyKey,
                "LEDGER_ENTRY_POSTED"
        );
        return toJournalEntryResponse(entry, false);
    }

    private JournalEntry executeCorePosting(
            String reference,
            String description,
            EntryType entryType,
            String currency,
            List<JournalLineInput> lines,
            UUID reversedEntryId,
            String idempotencyKey,
            String outboxEventType
    ) {
        if (lines == null || lines.size() < 2) {
            throw new LedgerInvariantViolationException("A double-entry journal entry requires at least 2 legs");
        }
        // Acquire pessimistic locks in strict deterministic UUID order -> eliminates circular-wait deadlocks
        List<UUID> sortedIds = lines.stream()
                .map(JournalLineInput::accountId)
                .distinct()
                .sorted()
                .toList();
        List<Account> lockedAccounts = accountRepository.findAllByIdInForUpdateOrdered(sortedIds);
        return executeCorePostingWithLockedAccounts(
                reference, description, entryType, currency, lines, lockedAccounts,
                reversedEntryId, idempotencyKey, outboxEventType
        );
    }

    private JournalEntry executeCorePostingWithLockedAccounts(
            String reference,
            String description,
            EntryType entryType,
            String currency,
            List<JournalLineInput> lines,
            List<Account> lockedAccounts,
            UUID reversedEntryId,
            String idempotencyKey,
            String outboxEventType
    ) {
        if (lines == null || lines.size() < 2) {
            throw new LedgerInvariantViolationException("A double-entry journal entry requires at least 2 legs");
        }

        long debitSum = 0L;
        long creditSum = 0L;
        for (JournalLineInput leg : lines) {
            if (leg.amountMinor() <= 0) {
                throw new LedgerInvariantViolationException("Every ledger line amount must be > 0");
            }
            if (leg.direction() == EntryDirection.DEBIT) {
                debitSum = Math.addExact(debitSum, leg.amountMinor());
            } else {
                creditSum = Math.addExact(creditSum, leg.amountMinor());
            }
        }

        if (debitSum != creditSum) {
            throw new LedgerInvariantViolationException(
                    "Unbalanced journal entry: total DEBIT (" + debitSum + ") != total CREDIT (" + creditSum + ")"
            );
        }

        if (journalEntryRepository.existsByReference(reference)) {
            throw new DuplicateResourceException("Journal entry reference already exists: " + reference);
        }

        List<UUID> sortedIds = lines.stream()
                .map(JournalLineInput::accountId)
                .distinct()
                .sorted()
                .toList();

        if (lockedAccounts.size() != sortedIds.size()) {
            Set<UUID> foundIds = lockedAccounts.stream().map(Account::getId).collect(Collectors.toSet());
            UUID missing = sortedIds.stream().filter(id -> !foundIds.contains(id)).findFirst().orElseThrow();
            throw new ResourceNotFoundException("Account not found: " + missing);
        }

        Map<UUID, Account> accountMap = lockedAccounts.stream()
                .collect(Collectors.toMap(Account::getId, a -> a));

        // Aggregate net delta per account to validate currency & overdraft constraints atomically
        Map<UUID, Long> netDeltaByAccount = new HashMap<>();
        for (JournalLineInput leg : lines) {
            Account account = accountMap.get(leg.accountId());
            if (!account.getCurrency().equalsIgnoreCase(currency)) {
                throw new LedgerInvariantViolationException(
                        "Currency mismatch for account " + account.getCode() + ": expected " + currency + " but got " + account.getCurrency()
                );
            }
            long delta = account.getAccountType().signedDelta(leg.direction(), leg.amountMinor());
            netDeltaByAccount.merge(account.getId(), delta, Math::addExact);
        }

        // Overdraft guard under pessimistic lock
        for (Map.Entry<UUID, Long> deltaEntry : netDeltaByAccount.entrySet()) {
            Account account = accountMap.get(deltaEntry.getKey());
            long projectedBalance = Math.addExact(account.getBalanceMinor(), deltaEntry.getValue());
            if (!account.isAllowNegative() && projectedBalance < 0) {
                metrics.recordInsufficientFunds();
                throw new InsufficientFundsException(
                        "Insufficient funds in account " + account.getCode()
                                + ": available=" + formatMinor(account.getBalanceMinor(), account.getCurrency())
                                + ", delta=" + formatMinor(deltaEntry.getValue(), account.getCurrency())
                );
            }
        }

        JournalEntry entry = new JournalEntry(
                reference,
                description,
                entryType,
                currency,
                debitSum,
                reversedEntryId,
                idempotencyKey
        );

        for (JournalLineInput leg : lines) {
            Account account = accountMap.get(leg.accountId());
            long signedDelta = account.getAccountType().signedDelta(leg.direction(), leg.amountMinor());
            account.applyDelta(signedDelta);
            LedgerLine line = new LedgerLine(entry, account, leg.direction(), leg.amountMinor(), currency, signedDelta);
            entry.addLine(line);
        }

        accountRepository.saveAll(lockedAccounts);
        JournalEntry saved = journalEntryRepository.save(entry);

        // Transactional Outbox: persisted in the EXACT same ACID DB transaction as the ledger lines
        Map<String, Object> eventPayload = new LinkedHashMap<>();
        eventPayload.put("journalEntryId", saved.getId());
        eventPayload.put("reference", saved.getReference());
        eventPayload.put("entryType", saved.getEntryType().name());
        eventPayload.put("currency", saved.getCurrency());
        eventPayload.put("amountMinor", saved.getAmountMinor());
        eventPayload.put("lineCount", saved.getLines().size());
        eventPayload.put("occurredAt", saved.getCreatedAt().toString());

        outboxEventRepository.save(new OutboxEvent(
                "JOURNAL_ENTRY",
                saved.getId(),
                outboxEventType,
                toJson(eventPayload)
        ));

        metrics.recordEntryPosted();
        return saved;
    }

    private Optional<JournalEntryResponse> checkIdempotencyReplay(String key, String requestHash) {
        return idempotencyRecordRepository.findById(key).map(record -> {
            if (!record.getRequestHash().equals(requestHash)) {
                metrics.recordIdempotencyConflict();
                throw new IdempotencyConflictException(
                        "Idempotency-Key '" + key + "' was already used with a different request payload"
                );
            }
            metrics.recordIdempotencyHit();
            JournalEntryResponse cached = fromJson(record.getResponseBody(), JournalEntryResponse.class);
            return new JournalEntryResponse(
                    cached.id(),
                    cached.reference(),
                    cached.description(),
                    cached.status(),
                    cached.entryType(),
                    cached.currency(),
                    cached.amountMinor(),
                    cached.reversedEntryId(),
                    cached.idempotencyKey(),
                    cached.createdAt(),
                    cached.lines(),
                    true
            );
        });
    }

    private void persistIdempotencyRecord(String key, String requestHash, int status, JournalEntryResponse response) {
        IdempotencyRecord record = new IdempotencyRecord(
                key,
                requestHash,
                status,
                toJson(response),
                response.id()
        );
        idempotencyRecordRepository.saveAndFlush(record);
    }

    private AccountResponse toAccountResponse(Account a) {
        return new AccountResponse(
                a.getId(),
                a.getCode(),
                a.getName(),
                a.getAccountType(),
                a.getCurrency(),
                a.isAllowNegative(),
                a.getBalanceMinor(),
                formatMinor(a.getBalanceMinor(), a.getCurrency()),
                a.getVersion(),
                a.getCreatedAt(),
                a.getUpdatedAt()
        );
    }

    private JournalEntryResponse toJournalEntryResponse(JournalEntry e, boolean replayed) {
        List<LedgerLineResponse> lineResponses = e.getLines().stream()
                .map(l -> new LedgerLineResponse(
                        l.getId(),
                        l.getAccount().getId(),
                        l.getAccount().getCode(),
                        l.getAccount().getName(),
                        l.getDirection(),
                        l.getAmountMinor(),
                        l.getSignedDeltaMinor(),
                        l.getCurrency()
                ))
                .toList();

        return new JournalEntryResponse(
                e.getId(),
                e.getReference(),
                e.getDescription(),
                e.getStatus(),
                e.getEntryType(),
                e.getCurrency(),
                e.getAmountMinor(),
                e.getReversedEntryId(),
                e.getIdempotencyKey(),
                e.getCreatedAt(),
                lineResponses,
                replayed
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON deserialization failed", e);
        }
    }

    public static String formatMinor(long minorUnits, String currency) {
        BigDecimal major = BigDecimal.valueOf(minorUnits, 2);
        return currency + " " + major.toPlainString();
    }
}
