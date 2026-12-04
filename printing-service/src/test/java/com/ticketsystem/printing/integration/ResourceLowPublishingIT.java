package com.ticketsystem.printing.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketsystem.printing.messaging.RabbitMQConfig;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Publish side of the flow against a real RabbitMQ broker: printing tickets
 * over HTTP until toner crosses its minimum must put exactly one
 * ResourceLowEvent (with an idempotency key) on the resource-events exchange.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ResourceLowPublishingIT {

    static final String TEST_QUEUE = "it.resource-events";

    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:3.13-management-alpine");

    @DynamicPropertySource
    static void rabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @TestConfiguration
    static class TestQueueConfig {
        @Bean
        Queue testQueue() {
            return new Queue(TEST_QUEUE, false);
        }

        @Bean
        Binding testBinding(Queue testQueue, TopicExchange resourceEventsExchange) {
            return BindingBuilder.bind(testQueue).to(resourceEventsExchange).with("resource.*.low");
        }
    }

    @Autowired
    TestRestTemplate http;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    RabbitAdmin rabbitAdmin;

    @Autowired
    ObjectMapper objectMapper;

    @Test
    void crossingTonerMinimumPublishesOneEventWithIdempotencyKey() throws Exception {
        rabbitAdmin.initialize(); // declare exchange + test queue before the first publish

        // Defaults: toner starts at 60, minimum 10, ECONOMY costs 5 toner -> the 10th ticket crosses it
        for (int i = 0; i < 10; i++) {
            ResponseEntity<String> response = http.postForEntity("/tickets?type=ECONOMY", null, String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        }

        Message message = rabbitTemplate.receive(TEST_QUEUE, 10_000);
        assertThat(message).as("a toner-low event should be published").isNotNull();
        assertThat(message.getMessageProperties().getReceivedRoutingKey()).isEqualTo(RabbitMQConfig.TONER_LOW_ROUTING_KEY);

        JsonNode body = objectMapper.readTree(message.getBody());
        assertThat(body.get("resource").asText()).isEqualTo("TONER");
        assertThat(body.get("currentLevel").asInt()).isEqualTo(10);
        assertThat(body.get("eventId").asText()).isNotBlank()
                .isEqualTo(message.getMessageProperties().getMessageId());
        assertThat(body.get("occurredAt").asText()).contains("T"); // ISO-8601, not epoch number

        // Edge-triggered: one more ticket below the minimum must not publish again
        http.postForEntity("/tickets?type=ECONOMY", null, String.class);
        assertThat(rabbitTemplate.receive(TEST_QUEUE, 1_000)).isNull();
    }
}
