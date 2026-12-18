package com.harithzull.ledgerflow.service;

import com.harithzull.ledgerflow.domain.entity.OutboxEvent;
import com.harithzull.ledgerflow.domain.enums.OutboxStatus;
import com.harithzull.ledgerflow.dto.LedgerDtos.OutboxEventResponse;
import com.harithzull.ledgerflow.dto.LedgerDtos.OutboxSummaryResponse;
import com.harithzull.ledgerflow.exception.ResourceNotFoundException;
import com.harithzull.ledgerflow.metrics.LedgerMetrics;
import com.harithzull.ledgerflow.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class OutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectProvider<RabbitTemplate> rabbitTemplateProvider;
    private final LedgerMetrics metrics;

    private final boolean relayEnabled;
    private final int batchSize;
    private final int maxRetries;
    private final String transport;
    private final String exchange;
    private final String routingKeyPrefix;

    private final AtomicBoolean chaosFailureMode = new AtomicBoolean(false);

    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            ObjectProvider<RabbitTemplate> rabbitTemplateProvider,
            LedgerMetrics metrics,
            @Value("${ledgerflow.outbox.relay-enabled:true}") boolean relayEnabled,
            @Value("${ledgerflow.outbox.batch-size:25}") int batchSize,
            @Value("${ledgerflow.outbox.max-retries:4}") int maxRetries,
            @Value("${ledgerflow.outbox.transport:local}") String transport,
            @Value("${ledgerflow.outbox.exchange:ledgerflow.events}") String exchange,
            @Value("${ledgerflow.outbox.routing-key-prefix:ledger.}") String routingKeyPrefix
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplateProvider = rabbitTemplateProvider;
        this.metrics = metrics;
        this.relayEnabled = relayEnabled;
        this.batchSize = batchSize;
        this.maxRetries = maxRetries;
        this.transport = transport;
        this.exchange = exchange;
        this.routingKeyPrefix = routingKeyPrefix;
    }

    @Scheduled(fixedDelayString = "${ledgerflow.outbox.poll-interval-ms:1500}")
    public void scheduledRelay() {
        if (!relayEnabled) {
            return;
        }
        dispatchPendingBatch();
    }

    @Transactional
    public int dispatchPendingBatch() {
        List<OutboxEvent> readyEvents = outboxEventRepository.findReadyForDelivery(
                OutboxStatus.PENDING,
                Instant.now(),
                PageRequest.of(0, batchSize)
        );
        int publishedCount = 0;

        for (OutboxEvent event : readyEvents) {
            try {
                deliverEvent(event);
                event.markPublished();
                metrics.recordOutboxPublished();
                publishedCount++;
            } catch (Exception ex) {
                event.recordFailure(ex.getMessage(), maxRetries);
                if (event.getStatus() == OutboxStatus.DEAD_LETTER) {
                    metrics.recordOutboxDeadLetter();
                    log.warn("Outbox event {} moved to DEAD_LETTER after {} retries: {}",
                            event.getId(), event.getRetryCount(), ex.getMessage());
                } else {
                    log.debug("Outbox event {} delivery failed (attempt {}/{}), next attempt at {}",
                            event.getId(), event.getRetryCount(), maxRetries, event.getNextAttemptAt());
                }
            }
            outboxEventRepository.save(event);
        }
        return publishedCount;
    }

    private void deliverEvent(OutboxEvent event) {
        if (chaosFailureMode.get()) {
            throw new IllegalStateException("Simulated downstream broker outage (chaosFailureMode=true)");
        }
        if ("rabbitmq".equalsIgnoreCase(transport)) {
            RabbitTemplate rabbitTemplate = rabbitTemplateProvider.getIfAvailable();
            if (rabbitTemplate == null) {
                throw new IllegalStateException("RabbitMQ transport enabled but RabbitTemplate bean is unavailable");
            }
            String routingKey = routingKeyPrefix + event.getEventType().toLowerCase(Locale.ROOT);
            rabbitTemplate.convertAndSend(exchange, routingKey, event.getPayload());
            log.info("Published outbox event {} to RabbitMQ exchange={} routingKey={}", event.getId(), exchange, routingKey);
        } else {
            // Local reliable in-process sink for zero-Docker evaluation & tests
            log.debug("[LocalOutboxSink] Delivered event={} type={} aggregate={}",
                    event.getId(), event.getEventType(), event.getAggregateId());
        }
    }

    @Transactional
    public OutboxEventResponse replayEvent(UUID eventId) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new ResourceNotFoundException("Outbox event not found: " + eventId));
        event.requeueForReplay();
        outboxEventRepository.save(event);
        return toResponse(event);
    }

    public boolean setChaosFailureMode(boolean enabled) {
        chaosFailureMode.set(enabled);
        return chaosFailureMode.get();
    }

    public boolean isChaosFailureMode() {
        return chaosFailureMode.get();
    }

    @Transactional(readOnly = true)
    public OutboxSummaryResponse getSummary() {
        long pending = outboxEventRepository.countByStatus(OutboxStatus.PENDING);
        long published = outboxEventRepository.countByStatus(OutboxStatus.PUBLISHED);
        long deadLetter = outboxEventRepository.countByStatus(OutboxStatus.DEAD_LETTER);

        List<OutboxEventResponse> recent = outboxEventRepository.findTop50ByOrderByCreatedAtDesc().stream()
                .map(this::toResponse)
                .toList();

        return new OutboxSummaryResponse(
                pending,
                published,
                deadLetter,
                transport,
                chaosFailureMode.get(),
                recent
        );
    }

    private OutboxEventResponse toResponse(OutboxEvent e) {
        return new OutboxEventResponse(
                e.getId(),
                e.getAggregateType(),
                e.getAggregateId(),
                e.getEventType(),
                e.getStatus(),
                e.getRetryCount(),
                e.getNextAttemptAt(),
                e.getLastError(),
                e.getCreatedAt(),
                e.getPublishedAt(),
                e.getPayload()
        );
    }
}
