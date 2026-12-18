package com.harithzull.ledgerflow.repository;

import com.harithzull.ledgerflow.domain.entity.LedgerLine;
import com.harithzull.ledgerflow.domain.enums.EntryDirection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface LedgerLineRepository extends JpaRepository<LedgerLine, UUID> {

    @Query("SELECT COALESCE(SUM(l.amountMinor), 0) FROM LedgerLine l WHERE l.direction = :direction")
    long sumAmountByDirection(@Param("direction") EntryDirection direction);

    @Query("SELECT l.account.id, COALESCE(SUM(l.signedDeltaMinor), 0) FROM LedgerLine l GROUP BY l.account.id")
    List<Object[]> sumSignedDeltaGroupedByAccount();
}
