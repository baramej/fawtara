package com.baramej.fawtara.inbound;

import com.baramej.fawtara.messaging.Topics;
import com.baramej.fawtara.pipeline.PermanentFailureException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class InboundListeners {

    private final InboundProcessor processor;

    @RetryableTopic(attempts = "${fawtara.pipeline.transmit.attempts:6}",
            backoff = @Backoff(delayExpression = "${fawtara.pipeline.transmit.delay-ms:30000}", multiplier = 2.0, maxDelay = 900_000),
            exclude = PermanentFailureException.class, kafkaTemplate = "kafkaTemplate",
            dltStrategy = DltStrategy.FAIL_ON_ERROR)
    @KafkaListener(topics = Topics.INBOUND_RECEIVED, groupId = "fawtara-inbound",
            containerFactory = "pipelineListenerFactory")
    public void onReceived(@Payload String receivedUuid) throws Exception {
        processor.process(receivedUuid.trim());
    }

    @RetryableTopic(attempts = "${fawtara.pipeline.transmit.attempts:6}",
            backoff = @Backoff(delayExpression = "${fawtara.pipeline.transmit.delay-ms:30000}", multiplier = 2.0, maxDelay = 900_000),
            exclude = PermanentFailureException.class, kafkaTemplate = "kafkaTemplate",
            dltStrategy = DltStrategy.FAIL_ON_ERROR)
    @KafkaListener(topics = Topics.INBOUND_TDD, groupId = "fawtara-inbound-tdd",
            containerFactory = "pipelineListenerFactory")
    public void onTdd(@Payload String receivedUuid) throws Exception {
        processor.sendTdd(receivedUuid.trim());
    }

    @DltHandler
    public void onDeadLetter(@Payload String receivedUuid,
                             @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
                             @Header(value = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String error) {
        log.error("Inbound DLT — topic {}, document {}: {}", topic, receivedUuid, error);
        processor.markExhausted(receivedUuid.trim(), topic.startsWith(Topics.INBOUND_TDD),
                error != null ? error : "unknown error");
    }
}