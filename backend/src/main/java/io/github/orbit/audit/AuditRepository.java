package io.github.orbit.audit;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.Repository;

interface AuditRepository extends Repository<AuditRepository.Entry, Long> {
  @Table("orbit_audit")
  record Entry(
      @Id long auditId,
      String eventId,
      String requestId,
      String topicId,
      String userId,
      String sessionId,
      String runId,
      String sandboxId,
      String source,
      String actor,
      String action,
      String outcome,
      String rule,
      Long policyVersion,
      Long guardVersion,
      String detail,
      Instant occurredAt,
      Instant createdAt) {}

  @Modifying
  @Query(
      """
      insert into orbit_audit(request_id,topic_id,user_id,session_id,run_id,sandbox_id,source,actor,action,outcome,rule,policy_version,guard_version,detail,occurred_at)
      values(:request,:topic,:owner,:session,:run,:box,:source,:actor,:action,:outcome,:rule,:policy,:guard,cast(:detail as jsonb),clock_timestamp())
      """)
  void append(
      String request,
      String topic,
      String owner,
      String session,
      String run,
      String box,
      String source,
      String actor,
      String action,
      String outcome,
      String rule,
      Long policy,
      Long guard,
      String detail);

  @Query(
      """
      select rule,detail->>'expected' as action,
      (count(distinct run_id)+coalesce(sum(cast(detail->>'hits' as bigint)),0))::bigint as hits
      from orbit_audit where ((action='EXECUTION_CHECK' and outcome='OBSERVED') or action='EXECUTION_SUMMARY')
      and ((cast(:topic as text) is null and detail->>'scope'='GLOBAL' and guard_version=:version)
      or (topic_id=:topic and detail->>'scope'='TOPIC' and policy_version=:version))
      group by rule,detail->>'expected' order by rule,action
      """)
  List<AuditLog.Hit> hits(String topic, long version);

  @Query(
      "select exists(select 1 from orbit_audit where run_id=:run and action='EXECUTION_CHECK' and"
          + " source='SANDBOX' and outcome='DENIED')")
  boolean denied(String run);

  @Query("select audit_id from orbit_audit where detail->>'event_id'=:eventId")
  java.util.Optional<Long> position(String eventId);

  @Query(
      """
      with matches as not materialized (
      select a.*
      from orbit_audit a where (not :tasks or (run_id is not null and user_id is not null))
      and (cast(:#{#filter.topicId()} as text) is null or topic_id=:#{#filter.topicId()})
      and (cast(:#{#filter.userId()} as text) is null or user_id=:#{#filter.userId()})
      and (cast(:#{#filter.sessionId()} as text) is null or session_id=:#{#filter.sessionId()})
      and (cast(:#{#filter.runId()} as text) is null or run_id=:#{#filter.runId()})
      and (cast(:#{#filter.requestId()} as text) is null or request_id=:#{#filter.requestId()} or detail->>'subrequest_id'=:#{#filter.requestId()})
      and (cast(:#{#filter.sandboxId()} as text) is null or sandbox_id=:#{#filter.sandboxId()})
      and (cast(:#{#filter.actor()} as text) is null or actor=:#{#filter.actor()})
      and (cast(:#{#filter.action()} as text) is null or action=:#{#filter.action()})
      and (cast(:#{#filter.outcome()} as text) is null or outcome=:#{#filter.outcome()})
      and (cast(:#{#filter.since()} as timestamptz) is null or occurred_at>=:#{#filter.since()})
      and (cast(:#{#filter.until()} as timestamptz) is null or occurred_at<:#{#filter.until()})), filtered as (
      select * from matches where not :tasks
      union all
      (select distinct on (run_id) * from matches where :tasks order by run_id,audit_id desc))
      select audit_id,detail->>'event_id' as event_id,request_id,topic_id,user_id,session_id,run_id,sandbox_id,source,actor,action,outcome,rule,policy_version,guard_version,(detail-'event_id')::text as detail,occurred_at,created_at from filtered where (:cursor=0 or
      (case when :ascending then audit_id>:cursor else audit_id<:cursor end))
      order by case when :ascending then audit_id end asc, audit_id desc limit 101
      """)
  List<Entry> search(AuditLog.Filter filter, boolean tasks, boolean ascending, long cursor);
}
