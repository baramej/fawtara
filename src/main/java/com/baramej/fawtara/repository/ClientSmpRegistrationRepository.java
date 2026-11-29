package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.ClientSmpRegistration;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface ClientSmpRegistrationRepository extends JpaRepository<ClientSmpRegistration, Long> {
    List<ClientSmpRegistration> findByClientIdOrderByIdAsc(String clientId);
    Optional<ClientSmpRegistration> findByClientIdAndDocumentType(String clientId, String documentType);
}