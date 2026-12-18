package com.harithzull.ledgerflow.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "ledgerflow.outbox.transport", havingValue = "rabbitmq")
public class RabbitMqConfig {

    @Value("${ledgerflow.outbox.exchange:ledgerflow.events}")
    private String exchangeName;

    @Bean
    public TopicExchange ledgerEventsExchange() {
        return new TopicExchange(exchangeName, true, false);
    }

    @Bean
    public Queue settlementAuditQueue() {
        return QueueBuilder.durable("ledgerflow.settlement.audit").build();
    }

    @Bean
    public Binding settlementAuditBinding(Queue settlementAuditQueue, TopicExchange ledgerEventsExchange) {
        return BindingBuilder.bind(settlementAuditQueue).to(ledgerEventsExchange).with("ledger.#");
    }
}
