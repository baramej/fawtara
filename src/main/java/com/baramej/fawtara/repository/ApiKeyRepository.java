package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.ApiKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface ApiKeyRepository extends JpaRepository<ApiKey, Long> {

    Optional<ApiKey> findByKeyHashAndStatus(String keyHash, String status);

    List<ApiKey> findByClientIdAndStatus(String clientId, String status);

    @Modifying
    @Transactional
    @Query("UPDATE ApiKey k SET k.status = 'REVOKED' WHERE k.clientId = :clientId")
    void revokeAllForClient(String clientId);

    @Modifying
    @Transactional
    @Query("UPDATE ApiKey k SET k.lastUsedAt = :now WHERE k.keyHash = :keyHash")
    void updateLastUsed(String keyHash, LocalDateTime now);
}