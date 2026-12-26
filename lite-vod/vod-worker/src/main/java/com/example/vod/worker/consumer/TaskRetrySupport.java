package com.example.vod.worker.consumer;

import com.example.vod.common.domain.media.MediaTaskMapper;
import com.example.vod.common.domain.media.MediaTaskStatus;
import com.example.vod.common.domain.media.TaskDeadLetter;
import com.example.vod.common.domain.media.TaskDeadLetterMapper;
import com.example.vod.common.messaging.TaskRetry;
import com.rabbitmq.client.Channel;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 三条业务队列共用的延迟重试组件。
 *
 * <p>约定与转码相同：不调用 {@code basicNack}；失败处理成功后再 ack 原消息，
 * 另发一条到等待队列或 DLQ。落库或投递失败时不 ack，交给监听器立即重投。
 *
 * <p>消费者只负责业务状态（媒资 / 回调 / 毒消息判定），本组件负责：
 * 能否重试、任务回到 PENDING、投递等待队列、写死信、进 DLQ、ack。
 */
@Component
public class TaskRetrySupport {

    static final int ERROR_MSG_MAX = 512;

    private final RabbitTemplate rabbitTemplate;
    private final TaskDeadLetterMapper deadLetterMapper;
    private final MediaTaskMapper mediaTaskMapper;

    public TaskRetrySupport(RabbitTemplate rabbitTemplate,
                            TaskDeadLetterMapper deadLetterMapper,
                            MediaTaskMapper mediaTaskMapper) {
        this.rabbitTemplate = rabbitTemplate;
        this.deadLetterMapper = deadLetterMapper;
        this.mediaTaskMapper = mediaTaskMapper;
    }

    public boolean canRetry(int attempt, int maxAttempts) {
        return Math.max(attempt, 1) < maxAttempts;
    }

    /**
     * 还能再试：任务回到 PENDING，消息进对应 TTL 等待队列。
     */
    public void scheduleRetry(TaskRetry.Pipeline pipeline, Object message, Long taskId,
                              int attempt, String errorMsg) {
        int effectiveAttempt = Math.max(attempt, 1);
        if (taskId != null) {
            mediaTaskMapper.updateRetryWait(taskId, MediaTaskStatus.PENDING, truncate(errorMsg));
        }
        rabbitTemplate.convertAndSend(
                TaskRetry.EXCHANGE_NAME,
                TaskRetry.routingKey(pipeline, effectiveAttempt),
                message);
    }

    /**
     * 次数用尽或不可重试：落 {@code task_dead_letter}，原消息进该管道 DLQ。
     */
    public void park(TaskRetry.Pipeline pipeline, Object message, TaskDeadLetter row) {
        park(pipeline, message, () -> persist(row));
    }

    /** 只写 {@code task_dead_letter}，供 {@link #completeFailure} 的停放回调使用。 */
    public void persist(TaskDeadLetter row) {
        deadLetterMapper.upsert(row);
    }

    /**
     * 停放死信。{@code persistDeadLetter} 由调用方写入对应死信表
     * （转码 {@code procedure_dead_letter}，切章 / 缩略图 {@code task_dead_letter}）。
     */
    public void park(TaskRetry.Pipeline pipeline, Object message, Runnable persistDeadLetter) {
        persistDeadLetter.run();
        rabbitTemplate.convertAndSend(TaskRetry.DEAD_EXCHANGE, pipeline.dlqRoutingKey(), message);
    }

    /**
     * 失败收口：可重试则进等待队列，否则停放 DLQ；两步都成功后才 ack。
     *
     * @param poison 毒消息（时长超限、切不出章、非 UTF-8 等），即使次数未用尽也不重试
     * @return {@code true} 已安排重试；{@code false} 已停放
     */
    public boolean completeFailure(TaskRetry.Pipeline pipeline, Object message, Long taskId,
                                   int attempt, int maxAttempts, String errorMsg, boolean poison,
                                   Runnable persistDeadLetter,
                                   Channel channel, long deliveryTag) throws IOException {
        if (!poison && canRetry(attempt, maxAttempts)) {
            scheduleRetry(pipeline, message, taskId, attempt, errorMsg);
            ack(channel, deliveryTag);
            return true;
        }
        try {
            park(pipeline, message, persistDeadLetter);
            ack(channel, deliveryTag);
            return false;
        } catch (RuntimeException | IOException parkError) {
            throw new DeadLetterParkException(parkError);
        }
    }

    public static void ack(Channel channel, long deliveryTag) throws IOException {
        channel.basicAck(deliveryTag, false);
    }

    public static TaskDeadLetter deadLetter(Long taskId, Long mediaId, String fileId, String objectKey,
                                            String pipeline, String payload, int attempt, String errorMsg) {
        TaskDeadLetter row = new TaskDeadLetter();
        row.setTaskId(taskId);
        row.setMediaId(mediaId);
        row.setFileId(fileId);
        row.setObjectKey(objectKey);
        row.setPipeline(pipeline);
        row.setPayload(payload);
        row.setAttempt(Math.max(attempt, 1));
        row.setErrorMsg(truncate(errorMsg));
        return row;
    }

    public static String summarize(Throwable cause) {
        if (cause == null) {
            return "task failed";
        }
        String msg = cause.getMessage();
        return truncate(msg == null || msg.isBlank() ? cause.getClass().getSimpleName() : msg);
    }

    public static String truncate(String msg) {
        if (msg == null || msg.isBlank()) {
            return "task failed";
        }
        return msg.length() <= ERROR_MSG_MAX ? msg : msg.substring(0, ERROR_MSG_MAX);
    }

    /**
     * 已经决定停放。停放失败时不要再走可重试失败，否则会把毒消息重新投回等待队列。
     */
    public static final class DeadLetterParkException extends RuntimeException {
        public DeadLetterParkException(Throwable cause) {
            super(cause);
        }
    }
}
