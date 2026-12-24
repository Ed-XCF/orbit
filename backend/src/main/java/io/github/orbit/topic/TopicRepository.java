package io.github.orbit.topic;

import java.util.Optional;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;

interface TopicRepository extends Repository<TopicRepository.Topic, String> {
  @Table("orbit_topic")
  record Topic(
      @Id String topicId,
      String engine,
      long policyVersion,
      boolean enabled,
      boolean blockOutput) {}

  String ACCESS =
      """
      select t.engine,t.policy_version,t.block_output from orbit_topic t
      join orbit_member m using(topic_id)
      where t.topic_id=:topic and m.user_id=:user and t.enabled
      """;

  @Query(ACCESS)
  Optional<TopicAccess.Policy> read(String topic, String user);

  @Query(ACCESS + " for share")
  Optional<TopicAccess.Policy> lock(String topic, String user);
}
