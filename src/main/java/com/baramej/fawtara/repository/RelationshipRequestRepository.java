package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.RelationshipRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface RelationshipRequestRepository extends JpaRepository<RelationshipRequest, Long> {

    Optional<RelationshipRequest> findByRequestId(String requestId);

    List<RelationshipRequest> findByStatusInOrderByDueAtAsc(Collection<String> statuses);

    List<RelationshipRequest> findAllByOrderByReceivedAtDesc();

    List<RelationshipRequest> findByVatinAndStatusInAndRequestTypeIn(
            String vatin, Collection<String> statuses, Collection<String> types);

    @Query("SELECT r FROM RelationshipRequest r WHERE r.status IN ('OPEN','ACCEPTED') AND r.dueAt IS NOT NULL")
    List<RelationshipRequest> findActiveWithDeadline();
}