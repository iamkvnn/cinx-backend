package com.cinx.learning.catalog.infrastructure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
@EnableAsync
public class AsyncConfig {

    @Bean(name = "asyncTaskExecutor")
    public Executor asyncTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(5);       // Số luồng tối thiểu.
        executor.setMaxPoolSize(20);       // Số luồng tối đa.
        executor.setQueueCapacity(100);    // Số tác vụ tối đa đang chờ.
        executor.setThreadNamePrefix("async-");
        executor.initialize();
        return executor;
    }
}

