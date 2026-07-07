package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface InvoiceVatBreakdownRepository
        extends JpaRepository<InvoiceVatBreakdown, Long> {

    // Get VAT breakdown for a specific invoice
    List<InvoiceVatBreakdown> findByInvoiceUuid(String invoiceUuid);
}