package com.baramej.fawtara.messaging;

import com.baramej.fawtara.entity.OutboxEvent;
import com.baramej.fawtara.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Publishes committed outbox rows to Kafka.
 * FOR UPDATE SKIP LOCKED lets several pods relay in parallel without
 * publishing the same row twice. Consumers must still be idempotent
 * (at-least-once delivery) — handled in Step 3.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxRelay {

    private final OutboxEventRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Value("${fawtara.outbox.batch-size:100}")
    private int batchSize;

    @Value("${fawtara.outbox.max-attempts:20}")
    private int maxAttempts;

    @Scheduled(fixedDelayString = "${fawtara.outbox.poll-ms:500}")
    @Transactional
    public void relay() {
        List<OutboxEvent> batch = repository.lockNextBatch(batchSize);
        for (OutboxEvent e : batch) {
            try {
                kafkaTemplate.send(e.getTopic(), e.getMsgKey(), e.getPayload())
                        .get(10, TimeUnit.SECONDS);
                e.setStatus("SENT");
                e.setSentAt(LocalDateTime.now());
                e.setLastError(null);
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                e.setAttempts(e.getAttempts() + 1);
                e.setLastError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
                if (e.getAttempts() >= maxAttempts) {
                    e.setStatus("FAILED");
                    log.error("Outbox event {} FAILED after {} attempts — topic {}, aggregate {}",
                            e.getId(), e.getAttempts(), e.getTopic(), e.getAggregateId());
                } else {
                    log.warn("Outbox publish failed (attempt {}) — event {}: {}",
                            e.getAttempts(), e.getId(), ex.getMessage());
                }
                // Kafka is likely down — stop this round, keep order, retry next poll
                repository.save(e);
                break;
            }
            repository.save(e);
        }
    }
}