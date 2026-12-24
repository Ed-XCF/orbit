package io.github.orbit.guardrail;

import java.util.List;
import java.util.Optional;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;

interface RuleRepository extends Repository<RuleRepository.Rule, Long> {
  @Table("orbit_rule")
  record Rule(
      @Id long version,
      String denyInput,
      String denyOutput,
      String audiences,
      int maxActive,
      int maxPerUser,
      int maxPerTopic,
      long maxBytes,
      String executionJson) {}

  @Query("select * from orbit_rule order by version desc")
  List<Rule> versions();

  @Modifying
  @Query(
      """
      insert into orbit_rule(version,deny_input,deny_output,audiences,max_active,max_per_user,max_per_topic,max_bytes,execution_json)
      values(:version,:input,:output,:audiences,:total,:perUser,:perTopic,:bytes,:execution) on conflict do nothing
      """)
  int add(
      long version,
      String input,
      String output,
      String audiences,
      int total,
      int perUser,
      int perTopic,
      long bytes,
      String execution);

  @Query(
      "select r.*, null::bigint as observe_version,null::text as observe_input,null::text as"
          + " observe_output, null::text as observe_execution_json, null::bigint as"
          + " observe_max_bytes, null::text as observe_audiences from orbit_rule r where"
          + " version=:version")
  Optional<Guardrails.Rules> preview(long version);

  @Modifying
  @Query(
      """
      update orbit_guard set active_version=:version,observe_version=:candidate
      where id=1 and exists(select 1 from orbit_rule where version=:version)
      and (cast(:expected as bigint) is null or (active_version=:expected and observe_version is not distinct from cast(:observed as bigint)))
      and (cast(:candidate as bigint) is null or exists(select 1 from orbit_rule where version=:candidate))
      """)
  int activate(long version, Long candidate, Long expected, Long observed);

  String EFFECTIVE =
      """
      select r.*, candidate.version as observe_version, candidate.deny_input as observe_input,
             candidate.deny_output as observe_output, candidate.execution_json as observe_execution_json, candidate.max_bytes as observe_max_bytes,candidate.audiences as observe_audiences
      from orbit_guard g join orbit_rule r on r.version=g.active_version
      left join orbit_rule candidate on candidate.version=g.observe_version
      where g.id=1 and g.available
      """;

  @Query(EFFECTIVE)
  Optional<Guardrails.Rules> current();

  @Query(EFFECTIVE + " for share of g")
  Optional<Guardrails.Rules> lock();
}
