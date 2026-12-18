package com.harithzull.ledgerflow.repository;

import com.harithzull.ledgerflow.domain.entity.OutboxEvent;
import com.harithzull.ledgerflow.domain.enums.OutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    @Query("SELECT e FROM OutboxEvent e WHERE e.status = :status AND e.nextAttemptAt <= :now ORDER BY e.createdAt ASC")
    List<OutboxEvent> findReadyForDelivery(
            @Param("status") OutboxStatus status,
            @Param("now") Instant now,
            Pageable pageable
    );

    List<OutboxEvent> findTop50ByOrderByCreatedAtDesc();

    long countByStatus(OutboxStatus status);
}
