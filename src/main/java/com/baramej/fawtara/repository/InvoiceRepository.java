package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.Invoice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.Optional;
import java.util.List;

@Repository
public interface InvoiceRepository extends JpaRepository<Invoice, Long> {

    Optional<Invoice> findByInvoiceUuid(String invoiceUuid);

    List<Invoice> findByCompanyVatin(String companyVatin);

    List<Invoice> findByCompanyVatinAndStatus(
            String companyVatin,
            String status
    );
}