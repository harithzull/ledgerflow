package com.harithzull.ledgerflow.controller;

import com.harithzull.ledgerflow.dto.LedgerDtos.*;
import com.harithzull.ledgerflow.service.LedgerService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping("/accounts")
    public List<AccountResponse> listAccounts() {
        return ledgerService.listAccounts();
    }

    @GetMapping("/accounts/{id}")
    public AccountResponse getAccount(@PathVariable UUID id) {
        return ledgerService.getAccount(id);
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse createAccount(@Valid @RequestBody CreateAccountRequest request) {
        return ledgerService.createAccount(request);
    }

    @PostMapping("/transfers")
    public ResponseEntity<JournalEntryResponse> executeTransfer(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request
    ) {
        JournalEntryResponse response = ledgerService.executeTransfer(request, idempotencyKey);
        HttpStatus status = response.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .header("X-Idempotency-Replayed", String.valueOf(response.idempotentReplay()))
                .body(response);
    }

    @GetMapping("/journal-entries")
    public List<JournalEntryResponse> listJournalEntries(@RequestParam(defaultValue = "50") int limit) {
        return ledgerService.listJournalEntries(limit);
    }

    @GetMapping("/journal-entries/{id}")
    public JournalEntryResponse getJournalEntry(@PathVariable UUID id) {
        return ledgerService.getJournalEntry(id);
    }

    @PostMapping("/journal-entries")
    public ResponseEntity<JournalEntryResponse> postJournalEntry(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody PostJournalEntryRequest request
    ) {
        JournalEntryResponse response = ledgerService.postJournalEntry(request, idempotencyKey);
        HttpStatus status = response.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                .header("X-Idempotency-Replayed", String.valueOf(response.idempotentReplay()))
                .body(response);
    }

    @PostMapping("/journal-entries/{id}/reverse")
    @ResponseStatus(HttpStatus.CREATED)
    public JournalEntryResponse reverseJournalEntry(
            @PathVariable UUID id,
            @RequestBody(required = false) ReversalRequest request
    ) {
        String reason = request != null ? request.reason() : null;
        return ledgerService.reverseJournalEntry(id, reason);
    }

    @GetMapping("/audit/trial-balance")
    public TrialBalanceAuditResponse auditTrialBalance() {
        return ledgerService.auditTrialBalance();
    }
}
