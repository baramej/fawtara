package com.baramej.fawtara.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "outbox_events")
@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class OutboxEvent {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "aggregate_id", nullable = false) private String aggregateId;
    @Column(name = "topic",        nullable = false) private String topic;
    @Column(name = "msg_key")                        private String msgKey;

    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(name = "status", nullable = false)
    @Builder.Default private String status = "NEW";

    @Column(name = "attempts", nullable = false)
    @Builder.Default private Integer attempts = 0;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "sent_at")                      private LocalDateTime sentAt;

    @PrePersist void onCreate() { createdAt = LocalDateTime.now(); }
}