package com.baramej.fawtara.processor.kafka;

import com.baramej.fawtara.processor.InvoiceProcessorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

/**
 * Kafka consumer for the invoices.submitted topic.
 *
 * Reads invoice UUIDs published by the intake service.
 * sends processing to InvoiceProcessorService.
 *
 * for offset:
 * The Kafka offset is only committed AFTER successful processing.
 * If the processor crashes mid-invoice, Kafka re-delivers the
 * message to another consumer. No invoice is ever lost.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class InvoiceConsumer {

    private final InvoiceProcessorService processorService;

    @KafkaListener(
            topics = "invoices.submitted",
            groupId = "fawtara-processor-group",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void consume(
            ConsumerRecord<String, String> record,
            Acknowledgment acknowledgment) {

        String invoiceUuid = record.value();
        String tenantVatin = record.key();

        log.info("Invoice received from Kafka — uuid: {}, tenant: {}, " +
                        "partition: {}, offset: {}",
                invoiceUuid,
                tenantVatin,
                record.partition(),
                record.offset());

        try {
            processorService.process(invoiceUuid);

            // Only commit offset after successful processing
            // If process() throws, offset is NOT committed
            // Kafka will redeliver to another consumer
            acknowledgment.acknowledge();

            log.info("Invoice processed successfully — uuid: {}", invoiceUuid);

        } catch (Exception e) {
            log.error("Invoice processing failed — uuid: {}, error: {}",
                    invoiceUuid, e.getMessage(), e);

            // Dont acknowledge Kafka will retry
            // After max retries exhausted, goes to DLQ
            // configured in KafkaConfig
        }
    }
}