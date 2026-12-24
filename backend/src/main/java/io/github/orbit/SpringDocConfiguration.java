package io.github.orbit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import io.swagger.v3.core.jackson.ModelResolver;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SpringDocConfiguration {
  @Bean
  public ObjectMapper objectMapperSwagger() {
    return io.swagger.v3.core.util.Json.mapper()
        .copy()
        .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
  }

  @Bean
  public ModelResolver modelResolver(@Qualifier("objectMapperSwagger") ObjectMapper mapper) {
    return new ModelResolver(mapper);
  }
}
