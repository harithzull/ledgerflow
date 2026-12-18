package com.harithzull.ledgerflow.repository;

import com.harithzull.ledgerflow.domain.entity.ReconciliationRun;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRun, UUID> {

    @EntityGraph(attributePaths = {"items"})
    Optional<ReconciliationRun> findWithItemsById(UUID id);

    List<ReconciliationRun> findTop20ByOrderByCreatedAtDesc();
}
