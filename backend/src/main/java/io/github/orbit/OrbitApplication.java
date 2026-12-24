package io.github.orbit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jdbc.repository.config.EnableJdbcAuditing;

@SpringBootApplication
@EnableJdbcAuditing(dateTimeProviderRef = "microsecondDateTimeProvider")
public class OrbitApplication {
  public static void main(String[] args) {
    SpringApplication.run(OrbitApplication.class, args);
  }
}
