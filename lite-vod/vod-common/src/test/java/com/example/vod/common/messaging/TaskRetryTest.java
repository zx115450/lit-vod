package com.example.vod.common.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskRetryTest {

    @Test
    void splitRetryQueueDeadLettersBackToDocumentSplit() {
        List<Queue> queues = ofType(TaskRetry.declarables(TaskRetry.Pipeline.DOCUMENT_SPLIT, 3)
                .getDeclarables().stream().toList(), Queue.class);
        assertEquals(3, queues.size());
        Queue holding = queues.get(0);
        assertEquals("vod.document.split.retry.5000ms", holding.getName());
        assertEquals(RabbitConfig.EXCHANGE_NAME, holding.getArguments().get("x-dead-letter-exchange"));
        assertEquals(RabbitConfig.DOCUMENT_SPLIT_ROUTING_KEY,
                holding.getArguments().get("x-dead-letter-routing-key"));
        assertEquals("vod.document.split.dlq", queues.get(2).getName());
    }

    @Test
    void thumbnailRetryQueueDeadLettersBackToImageThumbnail() {
        List<Queue> queues = ofType(TaskRetry.declarables(TaskRetry.Pipeline.IMAGE_THUMBNAIL, 3)
                .getDeclarables().stream().toList(), Queue.class);
        assertEquals("vod.image.thumbnail.retry.10000ms", queues.get(1).getName());
        assertEquals(RabbitConfig.IMAGE_THUMBNAIL_ROUTING_KEY,
                queues.get(1).getArguments().get("x-dead-letter-routing-key"));
        assertEquals("vod.image.thumbnail.dlq", queues.get(2).getName());
    }

    @Test
    void allPipelinesShareRetryAndDeadExchanges() {
        List<Declarable> declarables = TaskRetry.declarables(3).getDeclarables().stream().toList();
        List<DirectExchange> exchanges = ofType(declarables, DirectExchange.class);
        assertEquals(2, exchanges.size());
        assertEquals(TaskRetry.EXCHANGE_NAME, exchanges.get(0).getName());
        assertEquals(TaskRetry.DEAD_EXCHANGE, exchanges.get(1).getName());

        List<Queue> queues = ofType(declarables, Queue.class);
        // 3 pipelines × (2 holding + 1 dlq)
        assertEquals(9, queues.size());
        assertTrue(queues.stream().anyMatch(q -> "vod.procedure.dlq".equals(q.getName())));
        assertTrue(queues.stream().anyMatch(q -> "vod.document.split.dlq".equals(q.getName())));
        assertTrue(queues.stream().anyMatch(q -> "vod.image.thumbnail.dlq".equals(q.getName())));

        List<Binding> bindings = ofType(declarables, Binding.class);
        assertEquals(9, bindings.size());
    }

    private static <T> List<T> ofType(List<Declarable> declarables, Class<T> type) {
        return declarables.stream().filter(type::isInstance).map(type::cast).toList();
    }
}
