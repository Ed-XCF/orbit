package io.github.orbit;

import java.time.Clock;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;

@Configuration
public class ClockConfiguration {
  @Bean
  public Clock clock() {
    return Clock.tick(Clock.systemUTC(), java.time.Duration.ofNanos(1000));
  }

  @Bean
  public DateTimeProvider microsecondDateTimeProvider(Clock clock) {
    return () -> Optional.of(TimePrecision.canonical(clock.instant()));
  }
}
