package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.Client;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface ClientRepository extends JpaRepository<Client, Long> {
    Optional<Client> findByClientId(String clientId);
    Optional<Client> findByVatin(String vatin);
    Optional<Client> findByCrNumber(String crNumber);
    boolean existsByVatin(String vatin);
    boolean existsByCrNumber(String crNumber);
}