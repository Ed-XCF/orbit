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
           select t.engine,t.policy_version,t.block_output,r.image,r.skills,r.audience,r.deny_input,r.deny_output,coalesce(r.observe,false) as observe,
      coalesce(mem.version,0) as memory_version from orbit_topic t
           join orbit_member m using(topic_id)
           left join orbit_release r on r.topic_id=t.topic_id and r.version=t.policy_version
      left join lateral (select version from orbit_memory where topic_id=t.topic_id and user_id=m.user_id order by version desc limit 1) mem on true
      where (t.engine='simulator' or r.version is not null) and t.topic_id=:topic and m.user_id=:user and t.enabled
      """;

  @Query(
      "select string_agg(preference,chr(10) order by version) from orbit_memory where"
          + " topic_id=:topic and user_id=:user and version<=:version")
  Optional<String> memory(String topic, String user, long version);

  @Query(ACCESS)
  Optional<TopicAccess.Policy> read(String topic, String user);

  @org.springframework.data.jdbc.repository.query.Modifying
  @Query(
      """
      insert into orbit_memory(topic_id,user_id,source_run,preference)
      select t.topic_id,m.user_id,:run,:text from orbit_topic t
      join orbit_member m using(topic_id) join orbit_release r on t.topic_id=r.topic_id and t.policy_version=r.version
      where t.topic_id=:topic and m.user_id=:user and t.enabled and not t.block_output
      and (r.deny_input='' or strpos(:text,r.deny_input)=0)
      and (r.deny_output='' or strpos(:text,r.deny_output)=0)
      on conflict do nothing
      """)
  void publish(String topic, String user, String run, String text);

  @Query(ACCESS + " for share of t,m")
  Optional<TopicAccess.Policy> lock(String topic, String user);
}
