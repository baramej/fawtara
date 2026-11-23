package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.InvoiceFinding;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import java.util.List;

public interface InvoiceFindingRepository extends JpaRepository<InvoiceFinding, Long> {

    List<InvoiceFinding> findByInvoiceUuidAndActiveTrueOrderByIdAsc(String invoiceUuid);

    @Modifying
    @Query("UPDATE InvoiceFinding f SET f.active = false WHERE f.invoiceUuid = :uuid AND f.source = :source")
    int deactivate(String uuid, String source);
}