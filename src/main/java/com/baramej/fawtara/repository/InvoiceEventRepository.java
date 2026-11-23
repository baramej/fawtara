package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.InvoiceEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface InvoiceEventRepository extends JpaRepository<InvoiceEvent, Long> {
    List<InvoiceEvent> findByInvoiceUuidOrderByCreatedAtAsc(String invoiceUuid);
}