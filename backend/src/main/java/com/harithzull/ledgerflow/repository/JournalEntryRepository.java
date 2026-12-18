package com.harithzull.ledgerflow.repository;

import com.harithzull.ledgerflow.domain.entity.JournalEntry;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {

    Optional<JournalEntry> findByReference(String reference);

    boolean existsByReference(String reference);

    @EntityGraph(attributePaths = {"lines", "lines.account"})
    Optional<JournalEntry> findWithLinesById(UUID id);

    @EntityGraph(attributePaths = {"lines", "lines.account"})
    List<JournalEntry> findAllByOrderByCreatedAtDesc(Pageable pageable);

    List<JournalEntry> findByCurrencyOrderByCreatedAtDesc(String currency);
}
