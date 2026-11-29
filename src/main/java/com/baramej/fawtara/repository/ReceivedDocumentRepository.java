package com.baramej.fawtara.repository;

import com.baramej.fawtara.entity.ReceivedDocument;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ReceivedDocumentRepository extends JpaRepository<ReceivedDocument, Long> {

    Optional<ReceivedDocument> findByReceivedUuid(String receivedUuid);

    Optional<ReceivedDocument> findBySbdhInstanceId(String sbdhInstanceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM ReceivedDocument d WHERE d.receivedUuid = :uuid")
    Optional<ReceivedDocument> lockByReceivedUuid(@Param("uuid") String uuid);

    List<ReceivedDocument> findByClientIdOrderByReceivedAtDesc(String clientId);

    List<ReceivedDocument> findByClientIdAndUpdatedAtAfterOrderByUpdatedAtAsc(String clientId, LocalDateTime since);

    @Query("SELECT d FROM ReceivedDocument d WHERE d.clientId = :c AND d.status IN :statuses " +
            "AND (:bs IS NULL OR d.businessStatus = :bs) " +
            "AND d.receivedAt >= :from AND d.receivedAt < :to ORDER BY d.receivedAt DESC")
    Page<ReceivedDocument> search(@Param("c") String clientId, @Param("statuses") List<String> statuses,
                                  @Param("bs") String businessStatus,
                                  @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
                                  Pageable pageable);

    /** Changes feed — cursor (updatedAt, id), strictly after. */
    @Query("SELECT d FROM ReceivedDocument d WHERE d.clientId = :c AND d.status IN :statuses " +
            "AND (d.updatedAt > :t OR (d.updatedAt = :t AND d.id > :id)) ORDER BY d.updatedAt ASC, d.id ASC")
    List<ReceivedDocument> changes(@Param("c") String clientId, @Param("statuses") List<String> statuses,
                                   @Param("t") LocalDateTime after, @Param("id") long afterId, Pageable pageable);

    List<ReceivedDocument> findTop50ByStatusAndNextDeliveryAtBeforeOrderByNextDeliveryAtAsc(
            String status, LocalDateTime before);

    @Query("SELECT d FROM ReceivedDocument d WHERE (:c IS NULL OR d.clientId = :c) ORDER BY d.receivedAt DESC")
    Page<ReceivedDocument> adminSearch(@Param("c") String clientId, Pageable pageable);

    @Query(value = "SELECT nextval('import_sb_seq')", nativeQuery = true)
    long nextImportSeq();

    Optional<ReceivedDocument> findFirstByClientIdAndSbNumber(String clientId, String sbNumber);
}