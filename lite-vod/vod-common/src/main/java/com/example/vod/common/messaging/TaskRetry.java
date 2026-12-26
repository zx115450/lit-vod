package com.example.vod.common.messaging;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;

import java.util.ArrayList;
import java.util.List;

/**
 * 媒资处理任务共用的延迟重试拓扑。
 *
 * <p>三条业务队列各自一套等待队列和 DLQ，共用 {@code vod.retry} / {@code vod.dead}：
 * <ul>
 *   <li>{@link Pipeline#PROCEDURE} → {@code vod.procedure}</li>
 *   <li>{@link Pipeline#DOCUMENT_SPLIT} → {@code vod.document.split}</li>
 *   <li>{@link Pipeline#IMAGE_THUMBNAIL} → {@code vod.image.thumbnail}</li>
 * </ul>
 *
 * <p>失败且还能重试：发到 {@code vod.retry}，按 routingKey 进入对应 TTL 等待队列，
 * 到期死信回 {@code vod.direct} 的业务 routingKey。次数用尽：发到 {@code vod.dead} 进该管道 DLQ。
 */
public final class TaskRetry {

    public static final String EXCHANGE_NAME = "vod.retry";
    public static final String DEAD_EXCHANGE = "vod.dead";
    public static final int DELAY_STEP_MILLIS = 5_000;

    private TaskRetry() {
    }

    /**
     * 一条业务处理管道：等待队列名前缀、回业务队列的 routingKey、最终 DLQ。
     */
    public enum Pipeline {
        PROCEDURE(RabbitConfig.QUEUE_NAME, RabbitConfig.ROUTING_KEY, ProcedureRetry.DLQ_NAME),
        DOCUMENT_SPLIT(RabbitConfig.DOCUMENT_SPLIT_QUEUE, RabbitConfig.DOCUMENT_SPLIT_ROUTING_KEY,
                "vod.document.split.dlq"),
        IMAGE_THUMBNAIL(RabbitConfig.IMAGE_THUMBNAIL_QUEUE, RabbitConfig.IMAGE_THUMBNAIL_ROUTING_KEY,
                "vod.image.thumbnail.dlq");

        private final String queuePrefix;
        private final String businessRoutingKey;
        private final String dlqName;

        Pipeline(String queuePrefix, String businessRoutingKey, String dlqName) {
            this.queuePrefix = queuePrefix;
            this.businessRoutingKey = businessRoutingKey;
            this.dlqName = dlqName;
        }

        public String queuePrefix() {
            return queuePrefix;
        }

        public String businessRoutingKey() {
            return businessRoutingKey;
        }

        public String dlqName() {
            return dlqName;
        }

        /** DLQ 与死信交换机的绑定键，与队列名相同。 */
        public String dlqRoutingKey() {
            return dlqName;
        }
    }

    public static int delayMillis(int attempt) {
        int safeAttempt = Math.max(attempt, 1);
        return Math.multiplyExact(safeAttempt, DELAY_STEP_MILLIS);
    }

    /** 等待队列名：{@code {pipeline}.retry.{delayMs}ms}。 */
    public static String queueName(Pipeline pipeline, int delayMillis) {
        return pipeline.queuePrefix() + ".retry." + delayMillis + "ms";
    }

    public static String routingKey(Pipeline pipeline, int attempt) {
        return queueName(pipeline, delayMillis(attempt));
    }

    /**
     * 声明三条管道的重试拓扑。交换机只声明一次。
     *
     * @param maxAttempts 最大尝试次数；≤0 时默认按 3
     */
    public static Declarables declarables(int maxAttempts) {
        int max = maxAttempts <= 0 ? 3 : maxAttempts;
        DirectExchange retryExchange = new DirectExchange(EXCHANGE_NAME);
        DirectExchange deadExchange = new DirectExchange(DEAD_EXCHANGE);

        List<Declarable> declarables = new ArrayList<>();
        declarables.add(retryExchange);
        declarables.add(deadExchange);

        for (Pipeline pipeline : Pipeline.values()) {
            addPipeline(declarables, retryExchange, deadExchange, pipeline, max);
        }
        return new Declarables(declarables);
    }

    /**
     * 仅声明某一管道，供单测对照；生产启动走 {@link #declarables(int)}。
     */
    public static Declarables declarables(Pipeline pipeline, int maxAttempts) {
        int max = maxAttempts <= 0 ? 3 : maxAttempts;
        DirectExchange retryExchange = new DirectExchange(EXCHANGE_NAME);
        DirectExchange deadExchange = new DirectExchange(DEAD_EXCHANGE);
        List<Declarable> declarables = new ArrayList<>();
        declarables.add(retryExchange);
        declarables.add(deadExchange);
        addPipeline(declarables, retryExchange, deadExchange, pipeline, max);
        return new Declarables(declarables);
    }

    private static void addPipeline(List<Declarable> declarables,
                                    DirectExchange retryExchange,
                                    DirectExchange deadExchange,
                                    Pipeline pipeline,
                                    int maxAttempts) {
        for (int attempt = 1; attempt < maxAttempts; attempt++) {
            int delayMs = delayMillis(attempt);
            String name = queueName(pipeline, delayMs);
            Queue queue = QueueBuilder.durable(name)
                    .ttl(delayMs)
                    .deadLetterExchange(RabbitConfig.EXCHANGE_NAME)
                    .deadLetterRoutingKey(pipeline.businessRoutingKey())
                    .build();
            declarables.add(queue);
            declarables.add(BindingBuilder.bind(queue).to(retryExchange).with(name));
        }

        Queue deadQueue = QueueBuilder.durable(pipeline.dlqName()).build();
        declarables.add(deadQueue);
        declarables.add(BindingBuilder.bind(deadQueue).to(deadExchange).with(pipeline.dlqRoutingKey()));
    }
}
