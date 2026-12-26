package com.example.vod.worker.config;

import org.springframework.amqp.rabbit.listener.AbstractMessageListenerContainer;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

/**
 * 拉长监听容器停机等待，给正在跑的转码留出收尾时间。
 */
@Component
public class RabbitShutdownConfig implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof AbstractMessageListenerContainer container) {
            container.setShutdownTimeout(90_000L);
            container.setForceStop(false);
        }
        return bean;
    }
}
