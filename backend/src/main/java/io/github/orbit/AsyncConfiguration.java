package io.github.orbit;

import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableAsync
@org.springframework.scheduling.annotation.EnableScheduling
public class AsyncConfiguration {

  @Bean(name = {"applicationTaskExecutor", "taskExecutor"})
  public ThreadPoolTaskExecutor applicationTaskExecutor() {
    var executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(4);
    executor.setMaxPoolSize(16);
    executor.setQueueCapacity(1000);
    executor.setThreadNamePrefix("orbit-async-");
    executor.setTaskDecorator(contextDecorator());
    return executor;
  }

  @Bean
  public TaskDecorator contextDecorator() {
    return task -> {
      var snapshot = MDC.getCopyOfContextMap();
      return () -> {
        MDC.clear();
        if (snapshot != null) MDC.setContextMap(snapshot);
        try {
          task.run();
        } finally {
          MDC.clear();
        }
      };
    };
  }
}
