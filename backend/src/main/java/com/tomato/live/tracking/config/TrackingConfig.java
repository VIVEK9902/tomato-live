package com.tomato.live.tracking.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Configuration
@EnableConfigurationProperties(TrackingProperties.class)
public class TrackingConfig {

    @Bean(name = "trackingDeliveryExecutor", destroyMethod = "shutdown")
    public ExecutorService trackingDeliveryExecutor(TrackingProperties properties) {
        properties.validate();
        int threads = Math.max(1, properties.deliveryThreads());
        int capacity = Math.max(16, properties.deliveryQueueCapacity());
        AtomicInteger counter = new AtomicInteger(1);
        ThreadFactory factory = runnable -> {
            Thread t = new Thread(runnable, "sse-delivery-" + counter.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        return new ThreadPoolExecutor(
                threads,
                threads,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity),
                factory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }
}
