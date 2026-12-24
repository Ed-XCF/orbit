package io.github.orbit;

import java.time.Instant;
import lombok.Data;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;

@Data
public abstract class Row {
  @Id private Long id;
  @CreatedDate private Instant createdTime;
  @LastModifiedDate private Instant updatedTime;
}
