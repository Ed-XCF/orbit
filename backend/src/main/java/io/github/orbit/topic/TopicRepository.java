package io.github.orbit.topic;

import io.github.orbit.EngineName;
import io.github.orbit.sandbox.PublishedObjects;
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
  int initialize(String topic, long version);

  @Modifying
  @Query(
      """
      insert into orbit_release(topic_id,version,image,model,skills,audience,deny_input,deny_output,max_active,
       display_name,description,resources_id,mcp_grants,execution_json,relevance_json,output_mode,created_at)
      values(:topic,:version,:image,:model,:skills,:audience,:input,:output,:maximum,
       :name,:description,:resources,:mcp,:execution,:relevance,:outputMode,now())
      on conflict do nothing
      """)
  int add(
      String topic,
      long version,
      String image,
      String model,
      String skills,
      String audience,
      String input,
      String output,
      int maximum,
      String name,
      String description,
      String resources,
      String mcp,
      String execution,
      String relevance,
      String outputMode);

  @Modifying
  @Query(
      """
      update orbit_topic t set
        policy_version=r.version,
        revision=t.revision+1,enabled=:enabled
      from orbit_release r
      where t.topic_id=:topic and r.topic_id=t.topic_id and r.version=:version
      and (cast(:revision as bigint) is null or t.revision=:revision)
      and not r.draft_only
      """)
  int activate(String topic, long version, boolean enabled, Long revision);

  @Modifying
  @Query(
      """
      update orbit_topic set draft_id=:key,draft_name=:name,draft_description=:description,revision=revision+1
      where topic_id=:topic and revision=:revision and engine='DSH_AGENT'
      """)
  int saveDraft(String topic, long revision, String key, String name, String description);

  @Modifying
  @Query(
      """
      update orbit_topic set draft_id=null,draft_name=null,draft_description=null,revision=revision+1
      where topic_id=:topic and revision=:revision and draft_id is not null and
        (:publishing or exists(select 1 from orbit_release r where r.topic_id=:topic and r.version=orbit_topic.policy_version and not r.draft_only))
      """)
  int clearDraft(String topic, long revision, boolean publishing);

  @Query("select coalesce(max(version),0)+1 from orbit_release where topic_id=:topic")
  long nextVersion(String topic);

  String CATALOG =
      """
      select t.topic_id,coalesce(t.draft_name,r.display_name,t.topic_id) as name,
        coalesce(t.draft_description,r.description,'') as description,t.engine,t.enabled,
        r.version as active_version,t.draft_id is not null as has_draft,t.revision
      from orbit_topic t left join orbit_release r on t.topic_id=r.topic_id and t.policy_version=r.version and not r.draft_only
      where t.engine='DSH_AGENT'
      """;

  @Query(CATALOG + " order by t.topic_id")
  List<TopicCatalog.Summary> catalog();

  @Query(CATALOG + " and t.topic_id=:topic")
  Optional<TopicCatalog.Summary> summary(String topic);

  @Query(CATALOG + " and t.topic_id=:topic for update of t")
  Optional<TopicCatalog.Summary> lockSummary(String topic);

  @Query("select draft_id from orbit_topic where topic_id=:topic and revision=:revision")
  Optional<String> draft(String topic, long revision);

  @Query(
      """
      select version,coalesce(display_name,topic_id) as name,image,
        (draft_only or relevance_json is null) as draft_only,created_at from orbit_release
      where topic_id=:topic order by version desc
      """)
  List<TopicCatalog.Version> versions(String topic);

  @Query(
      """
      select coalesce(display_name,topic_id) as name,description,image,model,resources_id,skills,audience,deny_input,
        deny_output,max_active,execution_json,relevance_json,output_mode from orbit_release where topic_id=:topic and version=:version
      """)
  Optional<TopicCatalog.Stored> release(String topic, long version);

  String ACCESS =
      """
      select t.engine,t.policy_version,t.block_output,r.image,r.skills,r.audience,r.resources_id,r.mcp_grants,
        r.deny_input,r.deny_output,r.execution_json,r.relevance_json,r.output_mode,
        coalesce(r.max_active,32) as max_active
      from orbit_topic t
      left join orbit_release r on r.topic_id=t.topic_id and r.version=t.policy_version and not r.draft_only
      where t.topic_id=:topic and t.enabled and r.version is not null
      """;

  @Query(
      """
      select count(*) from orbit_topic t
      left join orbit_release r on r.topic_id=t.topic_id and r.version=t.policy_version and not r.draft_only
      where t.topic_id in (:ids) and t.enabled and r.version is not null
      """)
  int available(List<String> ids);

  @Query(ACCESS)
  Optional<TopicAccess.Policy> read(String topic);

  // A locking join can lose the row when a concurrent switch changes the join key.
  // Lock the topic first so the next statement sees the committed release.
  @Query("select topic_id from orbit_topic where topic_id=:topic for share")
  Optional<String> lockId(String topic);

  @Query(
      "select coalesce(max(version),0) from orbit_memory where topic_id=:topic and user_id=:user")
  long memoryVersion(String topic, String user);

  @Query(
      """
      select version from orbit_memory where topic_id=:topic and user_id=:user
      and (cast(:before as bigint) is null or version < :before)
      order by version desc limit 100
      """)
  List<Long> memoryVersions(String topic, String user, Long before);

  @Query(
      """
      select exists(select 1 from orbit_memory
        where topic_id=:topic and user_id=:user and version=:version)
      """)
  boolean published(String topic, String user, long version);

  @Query(
      """
      select preference from orbit_memory where topic_id=:topic and user_id=:user
        and version<=:version order by version
      """)
  List<String> memory(String topic, String user, long version);

  default PublishedObjects.Memory publishedMemory(String topic, String user, long version) {
    return new PublishedObjects.Memory(topic, user, version, memory(topic, user, version));
  }

  @Query(
      "select image,skills,audience,resources_id,mcp_grants,execution_json from"
          + " orbit_release where topic_id=:topic and version=:version and not draft_only")
  Optional<TopicAccess.Resources> resources(String topic, long version);

  // Assign versions in commit order for each user's memory, including the first entry.
  @Modifying
  @Query(
      """
      insert into orbit_memory(topic_id,user_id,source_run,preference)
      select :topic,:user,:run,:text from pg_advisory_xact_lock(hashtext(:topic),hashtext(:user))
      on conflict (source_run) do nothing
      """)
  int publish(String topic, String user, String run, String text);
}
