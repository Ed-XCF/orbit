package io.github.orbit.topic;

import io.github.orbit.EngineName;
import java.util.List;
import java.util.Optional;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;

interface TopicRepository extends Repository<TopicRepository.Topic, String> {
  @Table("orbit_topic")
  record Topic(
      @Id String topicId,
      EngineName engine,
      long policyVersion,
      boolean enabled,
      boolean blockOutput) {}

  @Modifying
  @Query(
      """
      insert into orbit_topic(topic_id,engine,enabled,policy_version) values(:topic,'DSH_AGENT',false,:version)
      on conflict do nothing
      """)
  void initialize(String topic, long version);

  @Modifying
  @Query(
      """
      insert into orbit_release(topic_id,version,image,skills,audience,deny_input,deny_output,observe,max_active,max_bytes)
      values(:topic,:version,:image,:skills,:audience,:input,:output,:observe,:maximum,:bytes)
      on conflict do nothing
      """)
  int add(
      String topic,
      long version,
      String image,
      String skills,
      String audience,
      String input,
      String output,
      boolean observe,
      int maximum,
      long bytes);

  @Modifying
  @Query(
      """
      update orbit_topic t set
        policy_version=case when r.observe then t.policy_version else r.version end,
        observe_version=case when r.observe then r.version end,
        enabled=:enabled
      from orbit_release r
      where t.topic_id=:topic and r.topic_id=t.topic_id and r.version=:version
      and (not r.observe or exists(select 1 from orbit_release active
         where active.topic_id=:topic and active.version=t.policy_version and not active.observe))
      """)
  int activate(String topic, long version, boolean enabled);

  @Modifying
  @Query(
      """
      insert into orbit_member(topic_id,user_id,enabled) select topic_id,:user,:enabled from orbit_topic where topic_id=:topic
      on conflict(topic_id,user_id) do update set enabled=excluded.enabled
      """)
  int membership(String topic, String user, boolean enabled);

  String ACCESS =
      """
           select t.engine,t.policy_version,t.block_output,r.image,r.skills,r.audience,r.deny_input,r.deny_output,candidate.version as observe_version,
        candidate.deny_input as observe_input,candidate.deny_output as observe_output,
      coalesce(r.max_active,32) as max_active,coalesce(r.max_bytes,8388608) as max_bytes,coalesce(mem.version,0) as memory_version from orbit_topic t
           join orbit_member m using(topic_id)
           left join orbit_release r on r.topic_id=t.topic_id and r.version=t.policy_version
      left join orbit_release candidate on candidate.topic_id=t.topic_id and candidate.version=t.observe_version
      left join lateral (select version from orbit_memory where topic_id=t.topic_id and user_id=m.user_id order by version desc limit 1) mem on true
      where (t.engine='SIMULATOR' or r.version is not null) and t.topic_id=:topic and m.user_id=:user and m.enabled and t.enabled
      """;

  @Query(
      "select user_id from orbit_member where topic_id=:topic and user_id=:user and enabled for no"
          + " key update")
  Optional<String> lockMemoryOwner(String topic, String user);

  @Query(
      """
      select preference from orbit_memory where topic_id=:topic and user_id=:user
        and version<=:version order by version
      """)
  List<String> memory(String topic, String user, long version);

  @Query(
      "select image,skills,audience,max_bytes from orbit_release where topic_id=:topic and"
          + " version=:version and not observe")
  Optional<TopicAccess.Resources> resources(String topic, long version);

  @Query(ACCESS)
  Optional<TopicAccess.Policy> read(String topic, String user);

  @Modifying
  @Query(
      """
      insert into orbit_memory(topic_id,user_id,source_run,preference)
      select t.topic_id,m.user_id,:run,:text from orbit_topic t
      join orbit_member m using(topic_id) join orbit_release r on t.topic_id=r.topic_id and t.policy_version=r.version
      where t.topic_id=:topic and m.user_id=:user and m.enabled and t.enabled and not t.block_output
      and (r.deny_input='' or strpos(:text,r.deny_input)=0)
      and (r.deny_output='' or strpos(:text,r.deny_output)=0)
      on conflict do nothing
      """)
  void publish(String topic, String user, String run, String text);

  @Query(ACCESS + " for share of t,m")
  Optional<TopicAccess.Policy> lock(String topic, String user);
}
