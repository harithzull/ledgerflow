package com.harithzull.ledgerflow.controller;

import com.harithzull.ledgerflow.dto.LedgerDtos.OutboxEventResponse;
import com.harithzull.ledgerflow.dto.LedgerDtos.OutboxSummaryResponse;
import com.harithzull.ledgerflow.service.OutboxRelayService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/outbox")
public class OutboxController {

    private final OutboxRelayService outboxRelayService;

    public OutboxController(OutboxRelayService outboxRelayService) {
        this.outboxRelayService = outboxRelayService;
    }

    @GetMapping
    public OutboxSummaryResponse getSummary() {
        return outboxRelayService.getSummary();
    }

    @PostMapping("/dispatch")
    public Map<String, Object> dispatchNow() {
        int published = outboxRelayService.dispatchPendingBatch();
        return Map.of("publishedCount", published);
    }

    @PostMapping("/{id}/replay")
    public OutboxEventResponse replayDeadLetter(@PathVariable UUID id) {
        return outboxRelayService.replayEvent(id);
    }

    @PostMapping("/chaos-mode")
    public Map<String, Object> setChaosMode(@RequestParam boolean enabled) {
        boolean active = outboxRelayService.setChaosFailureMode(enabled);
        return Map.of("chaosFailureMode", active);
    }
}
