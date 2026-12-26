package com.example.vod.worker.consumer;

import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.TaskDeadLetter;
import com.example.vod.common.domain.media.TaskDeadLetterMapper;
import com.example.vod.common.messaging.TaskRetry;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class TaskRetrySupportTest {

    private RabbitTemplate rabbitTemplate;
    private TaskDeadLetterMapper deadLetterMapper;
    private MediaTaskMapper mediaTaskMapper;
    private Channel channel;
    private TaskRetrySupport retrySupport;

    @BeforeEach
    void setUp() {
        rabbitTemplate = mock(RabbitTemplate.class);
        deadLetterMapper = mock(TaskDeadLetterMapper.class);
        mediaTaskMapper = mock(MediaTaskMapper.class);
        channel = mock(Channel.class);
        retrySupport = new TaskRetrySupport(rabbitTemplate, deadLetterMapper, mediaTaskMapper);
    }

    @Test
    void canRetryUntilMaxAttempts() {
        assertTrue(retrySupport.canRetry(1, 3));
        assertTrue(retrySupport.canRetry(2, 3));
        assertFalse(retrySupport.canRetry(3, 3));
        assertTrue(retrySupport.canRetry(0, 3));
    }

    @Test
    void completeFailureSchedulesRetryAndAcks() throws Exception {
        Object message = "payload";

        boolean retried = retrySupport.completeFailure(
                TaskRetry.Pipeline.DOCUMENT_SPLIT,
                message,
                9L,
                1,
                3,
                "download failed",
                false,
                () -> {
                    throw new AssertionError("retry path must not persist dead letter");
                },
                channel,
                7L);

        assertTrue(retried);
        verify(mediaTaskMapper).updateRetryWait(eq(9L), eq(MediaTaskStatus.PENDING), eq("download failed"));
        verify(rabbitTemplate).convertAndSend(
                TaskRetry.EXCHANGE_NAME,
                TaskRetry.routingKey(TaskRetry.Pipeline.DOCUMENT_SPLIT, 1),
                message);
        verify(channel).basicAck(7L, false);
        verify(deadLetterMapper, never()).upsert(any());
    }

    @Test
    void completeFailureParksPoisonWithoutRetry() throws Exception {
        Object message = "payload";
        TaskDeadLetter row = TaskRetrySupport.deadLetter(
                9L, 1L, "f1", "raw/a.bin", "SPLIT_CHAPTER", null, 1, "no chapters");

        boolean retried = retrySupport.completeFailure(
                TaskRetry.Pipeline.DOCUMENT_SPLIT,
                message,
                9L,
                1,
                3,
                "no chapters",
                true,
                () -> retrySupport.persist(row),
                channel,
                7L);

        assertFalse(retried);
        verify(rabbitTemplate, never()).convertAndSend(
                eq(TaskRetry.EXCHANGE_NAME), anyString(), any(Object.class));
        verify(deadLetterMapper).upsert(row);
        verify(rabbitTemplate).convertAndSend(
                TaskRetry.DEAD_EXCHANGE, TaskRetry.Pipeline.DOCUMENT_SPLIT.dlqRoutingKey(), message);
        verify(channel).basicAck(7L, false);
        verify(mediaTaskMapper, never()).updateRetryWait(any(), any(), any());
    }

    @Test
    void parkFailureDoesNotAck() throws Exception {
        doThrow(new RuntimeException("db down")).when(deadLetterMapper).upsert(any());
        TaskDeadLetter row = TaskRetrySupport.deadLetter(
                9L, 1L, "f1", "raw/a.bin", "THUMBNAIL", null, 3, "download failed");

        assertThrows(TaskRetrySupport.DeadLetterParkException.class, () ->
                retrySupport.completeFailure(
                        TaskRetry.Pipeline.IMAGE_THUMBNAIL,
                        "payload",
                        9L,
                        3,
                        3,
                        "download failed",
                        false,
                        () -> retrySupport.persist(row),
                        channel,
                        7L));

        verify(channel, never()).basicAck(7L, false);
        verify(rabbitTemplate, never()).convertAndSend(
                eq(TaskRetry.DEAD_EXCHANGE), anyString(), any(Object.class));
    }
}
