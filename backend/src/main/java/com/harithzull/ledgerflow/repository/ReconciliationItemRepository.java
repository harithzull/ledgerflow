package com.harithzull.ledgerflow.repository;

import com.harithzull.ledgerflow.domain.entity.ReconciliationItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ReconciliationItemRepository extends JpaRepository<ReconciliationItem, UUID> {
}
