package com.harithzull.ledgerflow.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.harithzull.ledgerflow.domain.entity.Account;
import com.harithzull.ledgerflow.domain.entity.JournalEntry;
import com.harithzull.ledgerflow.domain.entity.OutboxEvent;
import com.harithzull.ledgerflow.domain.entity.ReconciliationItem;
import com.harithzull.ledgerflow.domain.entity.ReconciliationRun;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import com.harithzull.ledgerflow.domain.enums.EntryType;
import com.harithzull.ledgerflow.domain.enums.ReconciliationMatchStatus;
import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.exception.LedgerInvariantViolationException;
import com.harithzull.ledgerflow.exception.ResourceNotFoundException;
import com.harithzull.ledgerflow.metrics.LedgerMetrics;
import com.harithzull.ledgerflow.repository.AccountRepository;
import com.harithzull.ledgerflow.repository.JournalEntryRepository;
import com.harithzull.ledgerflow.repository.OutboxEventRepository;
import com.harithzull.ledgerflow.repository.ReconciliationItemRepository;
import com.harithzull.ledgerflow.repository.ReconciliationRunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

@Service
public class ReconciliationService {

    private final JournalEntryRepository journalEntryRepository;
    private final ReconciliationRunRepository runRepository;
    private final ReconciliationItemRepository itemRepository;
    private final AccountRepository accountRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final LedgerService ledgerService;
    private final ObjectMapper objectMapper;
    private final LedgerMetrics metrics;

    public ReconciliationService(
            JournalEntryRepository journalEntryRepository,
            ReconciliationRunRepository runRepository,
            ReconciliationItemRepository itemRepository,
            AccountRepository accountRepository,
            OutboxEventRepository outboxEventRepository,
            LedgerService ledgerService,
            ObjectMapper objectMapper,
            LedgerMetrics metrics
    ) {
        this.journalEntryRepository = journalEntryRepository;
        this.runRepository = runRepository;
        this.itemRepository = itemRepository;
        this.accountRepository = accountRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.ledgerService = ledgerService;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    /**
     * Parses an external bank/ERP settlement CSV (columns: reference,amount,currency)
     * and reconciles every row against posted internal journal entries.
     * Detects 5 classes: MATCHED, AMOUNT_MISMATCH, MISSING_IN_LEDGER, MISSING_IN_EXTERNAL, DUPLICATE_EXTERNAL.
     */
    @Transactional
    public ReconciliationRunResponse runReconciliation(ReconciliationRequest request) {
        String currency = request.currency().trim().toUpperCase(Locale.ROOT);
        List<ExternalStatementRow> parsedRows = parseCsv(request.csvContent(), currency);
        if (parsedRows.isEmpty()) {
            throw new LedgerInvariantViolationException("CSV statement contains no valid data rows");
        }

        // Load all posted TRANSFER/DEPOSIT/ADJUSTMENT entries in target currency (excluding initial SEED entries)
        List<JournalEntry> ledgerEntries = journalEntryRepository.findByCurrencyOrderByCreatedAtDesc(currency).stream()
                .filter(e -> e.getEntryType() != EntryType.SEED)
                .toList();

        Map<String, JournalEntry> ledgerByRef = new LinkedHashMap<>();
        for (JournalEntry entry : ledgerEntries) {
            ledgerByRef.put(entry.getReference(), entry);
        }

        ReconciliationRun run = new ReconciliationRun(request.sourceName().trim(), currency);

        Set<String> seenExternalRefs = new HashSet<>();
        Set<String> matchedLedgerRefs = new HashSet<>();

        int matched = 0;
        int amountMismatch = 0;
        int missingInLedger = 0;
        int missingInExternal = 0;
        int duplicateExternal = 0;
        long totalAbsDiscrepancy = 0L;

        for (ExternalStatementRow row : parsedRows) {
            if (!seenExternalRefs.add(row.reference())) {
                // Duplicate row in external bank/ERP report
                duplicateExternal++;
                totalAbsDiscrepancy += Math.abs(row.amountMinor());
                run.addItem(new ReconciliationItem(
                        run,
                        row.reference(),
                        row.amountMinor(),
                        null,
                        row.amountMinor(),
                        ReconciliationMatchStatus.DUPLICATE_EXTERNAL,
                        null,
                        "Duplicate reference detected in external settlement file"
                ));
                continue;
            }

            JournalEntry ledgerEntry = ledgerByRef.get(row.reference());
            if (ledgerEntry == null) {
                missingInLedger++;
                totalAbsDiscrepancy += Math.abs(row.amountMinor());
                run.addItem(new ReconciliationItem(
                        run,
                        row.reference(),
                        row.amountMinor(),
                        null,
                        row.amountMinor(),
                        ReconciliationMatchStatus.MISSING_IN_LEDGER,
                        null,
                        "Present in external bank/ERP statement but absent from internal ledger"
                ));
            } else {
                matchedLedgerRefs.add(row.reference());
                long diff = row.amountMinor() - ledgerEntry.getAmountMinor();
                if (diff == 0) {
                    matched++;
                    run.addItem(new ReconciliationItem(
                            run,
                            row.reference(),
                            row.amountMinor(),
                            ledgerEntry.getAmountMinor(),
                            0L,
                            ReconciliationMatchStatus.MATCHED,
                            ledgerEntry.getId(),
                            "Exact reference and amount match"
                    ));
                } else {
                    amountMismatch++;
                    totalAbsDiscrepancy += Math.abs(diff);
                    run.addItem(new ReconciliationItem(
                            run,
                            row.reference(),
                            row.amountMinor(),
                            ledgerEntry.getAmountMinor(),
                            diff,
                            ReconciliationMatchStatus.AMOUNT_MISMATCH,
                            ledgerEntry.getId(),
                            "Cent-level discrepancy: external=" + LedgerService.formatMinor(row.amountMinor(), currency)
                                    + " vs ledger=" + LedgerService.formatMinor(ledgerEntry.getAmountMinor(), currency)
                    ));
                }
            }
        }

        // Identify internal ledger entries missing from the external settlement statement
        for (JournalEntry entry : ledgerEntries) {
            if (!matchedLedgerRefs.contains(entry.getReference()) && entry.getEntryType() == EntryType.TRANSFER) {
                missingInExternal++;
                totalAbsDiscrepancy += entry.getAmountMinor();
                run.addItem(new ReconciliationItem(
                        run,
                        entry.getReference(),
                        null,
                        entry.getAmountMinor(),
                        -entry.getAmountMinor(),
                        ReconciliationMatchStatus.MISSING_IN_EXTERNAL,
                        entry.getId(),
                        "Posted in internal ledger but missing from external settlement statement"
                ));
            }
        }

        run.finalizeSummary(
                parsedRows.size(),
                matched,
                amountMismatch,
                missingInLedger,
                missingInExternal,
                duplicateExternal,
                totalAbsDiscrepancy
        );

        ReconciliationRun saved = runRepository.save(run);

        int breakCount = amountMismatch + missingInLedger + missingInExternal + duplicateExternal;
        String eventType = breakCount > 0 ? "RECONCILIATION_ANOMALY_DETECTED" : "RECONCILIATION_COMPLETED";

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reconciliationRunId", saved.getId());
        payload.put("sourceName", saved.getSourceName());
        payload.put("currency", saved.getCurrency());
        payload.put("status", saved.getStatus());
        payload.put("matchedCount", matched);
        payload.put("breakCount", breakCount);
        payload.put("totalDiscrepancyMinor", totalAbsDiscrepancy);

        outboxEventRepository.save(new OutboxEvent(
                "RECONCILIATION_RUN",
                saved.getId(),
                eventType,
                toJson(payload)
        ));

        metrics.recordReconciliationRun(breakCount);
        return toRunResponse(saved);
    }

    /**
     * Resolves a reconciliation break by posting an immutable double-entry ADJUSTMENT
     * against BANK-SETTLEMENT and SUSPENSE-RECON (or acknowledging a duplicate external row).
     */
    @Transactional
    public ReconciliationItemResponse resolveItem(UUID itemId) {
        ReconciliationItem item = itemRepository.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("Reconciliation item not found: " + itemId));

        if (item.isResolved()) {
            return toItemResponse(item);
        }

        if (item.getMatchStatus() == ReconciliationMatchStatus.DUPLICATE_EXTERNAL
                || item.getMatchStatus() == ReconciliationMatchStatus.MISSING_IN_EXTERNAL) {
            item.markResolved(null, "Reviewed and acknowledged by operator (" + item.getMatchStatus() + ")");
            return toItemResponse(itemRepository.save(item));
        }

        String currency = item.getRun().getCurrency();
        Account bankAccount = accountRepository.findByCode("BANK-SETTLEMENT-" + currency)
                .orElseThrow(() -> new ResourceNotFoundException("Settlement account BANK-SETTLEMENT-" + currency + " not found"));
        Account suspenseAccount = accountRepository.findByCode("SUSPENSE-RECON-" + currency)
                .orElseThrow(() -> new ResourceNotFoundException("Suspense account SUSPENSE-RECON-" + currency + " not found"));

        long absDelta = Math.abs(item.getDiscrepancyMinor());
        if (absDelta == 0) {
            item.markResolved(null, "Zero discrepancy; closed");
            return toItemResponse(itemRepository.save(item));
        }

        // Post balanced double-entry adjustment (DEBIT bank, CREDIT suspense if external > ledger, or reverse)
        boolean externalHigher = item.getDiscrepancyMinor() > 0;
        List<JournalLineInput> legs = externalHigher
                ? List.of(
                        new JournalLineInput(bankAccount.getId(), EntryDirection.DEBIT, absDelta),
                        new JournalLineInput(suspenseAccount.getId(), EntryDirection.CREDIT, absDelta))
                : List.of(
                        new JournalLineInput(suspenseAccount.getId(), EntryDirection.DEBIT, absDelta),
                        new JournalLineInput(bankAccount.getId(), EntryDirection.CREDIT, absDelta));

        String adjRef = "ADJ-" + item.getExternalReference() + "-" + UUID.randomUUID().toString().substring(0, 4).toUpperCase(Locale.ROOT);
        JournalEntryResponse adjustment = ledgerService.postJournalEntry(
                new PostJournalEntryRequest(
                        adjRef,
                        "Reconciliation adjustment for " + item.getExternalReference() + " (" + item.getMatchStatus() + ")",
                        EntryType.ADJUSTMENT,
                        currency,
                        legs
                ),
                null
        );

        item.markResolved(adjustment.id(), "Resolved via immutable adjustment journal entry " + adjustment.reference());
        return toItemResponse(itemRepository.save(item));
    }

    @Transactional(readOnly = true)
    public List<ReconciliationRunResponse> listRuns() {
        return runRepository.findTop20ByOrderByCreatedAtDesc().stream()
                .map(r -> runRepository.findWithItemsById(r.getId()).orElse(r))
                .map(this::toRunResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public ReconciliationRunResponse getRun(UUID runId) {
        ReconciliationRun run = runRepository.findWithItemsById(runId)
                .orElseThrow(() -> new ResourceNotFoundException("Reconciliation run not found: " + runId));
        return toRunResponse(run);
    }

    /**
     * Generates a ready-to-run sample CSV containing real current ledger references PLUS
     * realistic anomalies (1 amount mismatch, 1 duplicate row, 1 missing-in-ledger entry).
     */
    @Transactional(readOnly = true)
    public String generateSampleCorruptedCsv(String currency) {
        String curr = currency.toUpperCase(Locale.ROOT);
        List<JournalEntry> transfers = journalEntryRepository.findByCurrencyOrderByCreatedAtDesc(curr).stream()
                .filter(e -> e.getEntryType() == EntryType.TRANSFER)
                .limit(6)
                .toList();

        StringBuilder csv = new StringBuilder("reference,amount,currency\n");
        for (int i = 0; i < transfers.size(); i++) {
            JournalEntry entry = transfers.get(i);
            BigDecimal major = BigDecimal.valueOf(entry.getAmountMinor(), 2);
            if (i == 0) {
                // Exact match + duplicate row immediately after (mirrors ERP duplicate entry bug)
                csv.append(entry.getReference()).append(",").append(major.toPlainString()).append(",").append(curr).append("\n");
                csv.append(entry.getReference()).append(",").append(major.toPlainString()).append(",").append(curr).append("\n");
            } else if (i == 1) {
                // Cent-level mismatch (+RM 1.50 fee discrepancy)
                BigDecimal corrupted = major.add(new BigDecimal("1.50"));
                csv.append(entry.getReference()).append(",").append(corrupted.toPlainString()).append(",").append(curr).append("\n");
            } else if (i == 2) {
                // Intentionally omitted from external CSV -> triggers MISSING_IN_EXTERNAL
            } else {
                // Clean exact match
                csv.append(entry.getReference()).append(",").append(major.toPlainString()).append(",").append(curr).append("\n");
            }
        }
        // Unrecorded external settlement charge -> triggers MISSING_IN_LEDGER
        csv.append("EXT-BANK-UNRECORDED-991,845.25,").append(curr).append("\n");
        return csv.toString();
    }

    private List<ExternalStatementRow> parseCsv(String csvContent, String expectedCurrency) {
        List<ExternalStatementRow> rows = new ArrayList<>();
        String[] lines = csvContent.split("\\r?\\n");
        int lineNumber = 0;

        for (String rawLine : lines) {
            lineNumber++;
            String line = rawLine.trim();
            if (line.isEmpty()) {
                continue;
            }
            // Skip header row
            if (lineNumber == 1 && line.toLowerCase(Locale.ROOT).startsWith("reference")) {
                continue;
            }
            String[] cols = line.split(",");
            if (cols.length < 2) {
                throw new LedgerInvariantViolationException("Malformed CSV on line " + lineNumber + ": expected 'reference,amount[,currency]'");
            }
            String ref = cols[0].trim();
            String amountStr = cols[1].trim();
            String rowCurrency = cols.length >= 3 && !cols[2].trim().isEmpty()
                    ? cols[2].trim().toUpperCase(Locale.ROOT)
                    : expectedCurrency;

            if (!rowCurrency.equals(expectedCurrency)) {
                throw new LedgerInvariantViolationException(
                        "Currency mismatch on CSV line " + lineNumber + ": expected " + expectedCurrency + " but got " + rowCurrency
                );
            }
            try {
                BigDecimal major = new BigDecimal(amountStr);
                long minor = major.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
                if (minor <= 0) {
                    throw new LedgerInvariantViolationException("Amount must be > 0 on CSV line " + lineNumber);
                }
                rows.add(new ExternalStatementRow(ref, minor, rowCurrency));
            } catch (NumberFormatException | ArithmeticException ex) {
                throw new LedgerInvariantViolationException("Invalid monetary amount '" + amountStr + "' on CSV line " + lineNumber);
            }
        }
        return rows;
    }

    private ReconciliationRunResponse toRunResponse(ReconciliationRun r) {
        List<ReconciliationItemResponse> itemResponses = r.getItems().stream()
                .map(this::toItemResponse)
                .toList();
        return new ReconciliationRunResponse(
                r.getId(),
                r.getSourceName(),
                r.getCurrency(),
                r.getTotalExternalRows(),
                r.getMatchedCount(),
                r.getAmountMismatchCount(),
                r.getMissingInLedgerCount(),
                r.getMissingInExternalCount(),
                r.getDuplicateExternalCount(),
                r.getTotalDiscrepancyMinor(),
                r.getStatus(),
                r.getCreatedAt(),
                itemResponses
        );
    }

    private ReconciliationItemResponse toItemResponse(ReconciliationItem i) {
        return new ReconciliationItemResponse(
                i.getId(),
                i.getExternalReference(),
                i.getExternalAmountMinor(),
                i.getLedgerAmountMinor(),
                i.getDiscrepancyMinor(),
                i.getMatchStatus(),
                i.getJournalEntryId(),
                i.getNotes(),
                i.isResolved(),
                i.getResolvedJournalEntryId()
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }

    private record ExternalStatementRow(String reference, long amountMinor, String currency) {}
}
