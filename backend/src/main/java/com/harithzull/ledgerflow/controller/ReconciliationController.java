package com.harithzull.ledgerflow.controller;

import com.harithzull.ledgerflow.dto.LedgerDtos.ReconciliationItemResponse;
import com.harithzull.ledgerflow.dto.LedgerDtos.ReconciliationRequest;
import com.harithzull.ledgerflow.dto.LedgerDtos.ReconciliationRunResponse;
import com.harithzull.ledgerflow.service.ReconciliationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/reconciliations")
public class ReconciliationController {

    private final ReconciliationService reconciliationService;

    public ReconciliationController(ReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @GetMapping
    public List<ReconciliationRunResponse> listRuns() {
        return reconciliationService.listRuns();
    }

    @GetMapping("/{id}")
    public ReconciliationRunResponse getRun(@PathVariable UUID id) {
        return reconciliationService.getRun(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ReconciliationRunResponse runReconciliation(@Valid @RequestBody ReconciliationRequest request) {
        return reconciliationService.runReconciliation(request);
    }

    @PostMapping("/items/{itemId}/resolve")
    public ReconciliationItemResponse resolveItem(@PathVariable UUID itemId) {
        return reconciliationService.resolveItem(itemId);
    }

    @GetMapping(value = "/sample-csv", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, String> generateSampleCsv(@RequestParam(defaultValue = "MYR") String currency) {
        return Map.of(
                "sourceName", "Maybank-Corporate-Settlement-Sample.csv",
                "currency", currency.toUpperCase(),
                "csvContent", reconciliationService.generateSampleCorruptedCsv(currency)
        );
    }
}
