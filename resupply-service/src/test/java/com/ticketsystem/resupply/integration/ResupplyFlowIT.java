package com.ticketsystem.resupply.integration;

import com.ticketsystem.resupply.messaging.RabbitMQConfig;
import com.ticketsystem.resupply.model.MachineStatus;
import com.ticketsystem.resupply.service.PrintingServiceClient;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.ResourceAccessException;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

/**
 * End-to-end messaging test against a real RabbitMQ broker (Testcontainers):
 * an event is published to the resource-events exchange exactly as
 * printing-service sends it (JSON body, printing-service's __TypeId__ header,
 * eventId as message-id), consumed by the real listener container with its
 * retry/DLQ configuration, and turned into a refill call. Only the HTTP
 * client to printing-service is mocked.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        // Keep the backoff short so the dead-letter path finishes quickly
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms",
        "spring.rabbitmq.listener.simple.retry.max-interval=200ms",
        "spring.rabbitmq.listener.simple.retry.max-attempts=3"
})
class ResupplyFlowIT {

    private static final String PUBLISHER_TYPE_ID = "com.ticketsystem.printing.messaging.ResourceLowEvent";
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @MockBean
    PrintingServiceClient printingClient;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    RabbitAdmin rabbitAdmin;

    @Autowired
    MeterRegistry meterRegistry;

    @BeforeEach
    void cleanQueues() {
        rabbitAdmin.purgeQueue(RabbitMQConfig.DEAD_LETTER_QUEUE, false);
    }

    @Test
    void publishedTonerLowEventIsConsumedAndTriggersRefill() {
        when(printingClient.refillToner()).thenReturn(new MachineStatus());

        publish("resource.toner.low", UUID.randomUUID().toString(), "TONER");

        await().atMost(TIMEOUT).untilAsserted(() -> verify(printingClient, times(1)).refillToner());
        verify(printingClient, never()).refillPaper();
    }

    @Test
    void duplicateDeliveryOfSameEventRefillsOnlyOnce() {
        when(printingClient.refillToner()).thenReturn(new MachineStatus());
        double duplicatesBefore = counter("resupply_duplicate_events_total", "toner");
        String eventId = UUID.randomUUID().toString();

        publish("resource.toner.low", eventId, "TONER");
        publish("resource.toner.low", eventId, "TONER");

        await().atMost(TIMEOUT).until(() -> counter("resupply_duplicate_events_total", "toner") == duplicatesBefore + 1);
        verify(printingClient, times(1)).refillToner();
    }

    @Test
    void refillThatFailsOnceIsRetriedAndSucceeds() {
        when(printingClient.refillPaper())
                .thenThrow(new ResourceAccessException("printing-service briefly down"))
                .thenReturn(new MachineStatus());

        publish("resource.paper.low", UUID.randomUUID().toString(), "PAPER");

        await().atMost(TIMEOUT).untilAsserted(() -> verify(printingClient, times(2)).refillPaper());
        assertThat(rabbitTemplate.receive(RabbitMQConfig.DEAD_LETTER_QUEUE, 1000)).isNull();
    }

    @Test
    void refillThatKeepsFailingIsRetriedThenDeadLettered() {
        when(printingClient.refillPaper()).thenThrow(new ResourceAccessException("printing-service down"));
        double deadLetteredBefore = counter("resupply_dead_lettered_total", "paper");
        String eventId = UUID.randomUUID().toString();

        publish("resource.paper.low", eventId, "PAPER");

        Message dead = rabbitTemplate.receive(RabbitMQConfig.DEAD_LETTER_QUEUE, TIMEOUT.toMillis());
        assertThat(dead).as("message should land on the DLQ").isNotNull();
        assertThat(dead.getMessageProperties().getMessageId()).isEqualTo(eventId);
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).contains(eventId);

        verify(printingClient, times(3)).refillPaper(); // max-attempts=3
        assertThat(counter("resupply_dead_lettered_total", "paper")).isEqualTo(deadLetteredBefore + 1);
    }

    private void publish(String routingKey, String eventId, String resource) {
        String json = String.format(
                "{\"eventId\":\"%s\",\"resource\":\"%s\",\"currentLevel\":5,\"occurredAt\":\"2026-01-01T00:00:00Z\"}",
                eventId, resource);
        Message message = MessageBuilder.withBody(json.getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setMessageId(eventId)
                .setHeader("__TypeId__", PUBLISHER_TYPE_ID)
                .build();
        rabbitTemplate.send(RabbitMQConfig.RESOURCE_EVENTS_EXCHANGE, routingKey, message);
    }

    private double counter(String name, String resource) {
        var c = meterRegistry.find(name).tag("resource", resource).counter();
        return c == null ? 0 : c.count();
    }
}
