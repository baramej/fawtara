package com.baramej.fawtara.messaging;

import com.baramej.fawtara.entity.OutboxEvent;
import com.baramej.fawtara.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes a message into outbox_events inside the CALLER's transaction.
 * If the business transaction rolls back, the message is never published.
 */
@Service
@RequiredArgsConstructor
public class OutboxService {

    private final OutboxEventRepository repository;

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String aggregateId, String topic, String key, String payload) {
        repository.save(OutboxEvent.builder()
                .aggregateId(aggregateId)
                .topic(topic)
                .msgKey(key)
                .payload(payload)
                .build());
    }
}