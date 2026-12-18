package com.harithzull.ledgerflow.controller;

import com.harithzull.ledgerflow.dto.LedgerDtos.ChaosSimulationRequest;
import com.harithzull.ledgerflow.dto.LedgerDtos.ChaosSimulationResponse;
import com.harithzull.ledgerflow.service.ChaosSimulationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/chaos")
public class ChaosController {

    private final ChaosSimulationService chaosSimulationService;

    public ChaosController(ChaosSimulationService chaosSimulationService) {
        this.chaosSimulationService = chaosSimulationService;
    }

    @PostMapping("/simulate")
    public ChaosSimulationResponse simulate(@Valid @RequestBody(required = false) ChaosSimulationRequest request) {
        ChaosSimulationRequest effective = request != null
                ? request
                : new ChaosSimulationRequest(40, 12, 8, true);
        return chaosSimulationService.runChaosSimulation(effective);
    }
}
