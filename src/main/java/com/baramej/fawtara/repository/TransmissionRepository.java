package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.Transmission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TransmissionRepository extends JpaRepository<Transmission, Long> {

    Optional<Transmission> findByTransmissionId(String transmissionId);

    List<Transmission> findByInvoiceUuidOrderByCreatedAtAsc(String invoiceUuid);

    List<Transmission> findByInvoiceUuid(String invoiceUuid);

    Optional<Transmission> findFirstByInvoiceUuidAndDocKindAndDirectionOrderByCreatedAtDesc(
            String invoiceUuid, String docKind, String direction);

    @Query("SELECT t FROM Transmission t WHERE t.status = 'SENT' AND t.mlsCode IS NULL " +
            "AND t.mlsDueAt IS NOT NULL AND t.mlsDueAt < :now")
    List<Transmission> findOverdueMls(LocalDateTime now);
}