package io.github.orbit.session;

import io.github.orbit.ExecutionPolicy;
import io.github.orbit.sandbox.Engine;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

interface RunRepository extends Repository<Run, String> {
  @Modifying
  @Query(
      """
      insert into orbit_checkpoint(run_id,object_id) values(:id,:key)
      on conflict(run_id) do update set object_id=excluded.object_id,saved_at=now()
      """)
  void checkpoint(String id, String key);

  @Query(
      "select not exists(select 1 from orbit_checkpoint where run_id=:id and"
          + " saved_at>now()-interval '10 seconds')")
  boolean due(String id);

  @Query("select object_id from orbit_checkpoint where run_id=:id")
  Optional<String> checkpointOf(String id);

  @Query("select id from orbit_capacity where id=1 for update")
  int quotaLock();

  @Query(
      """
      select count(*)>=:maximum or count(*) filter(where s.user_id=:user)>=:perUser or count(*) filter(where s.topic_id=:topic)>=:perTopic
      from orbit_run r join orbit_session s using(session_id)
      where r.status not in ('COMPLETED','CANCELLED','FAILED')
      """)
  boolean exhausted(String user, String topic, int maximum, int perUser, int perTopic);

  @Query(
      """
      select * from orbit_run where status in ('COMPLETED','CANCELLED','FAILED')
      and archive_id is null and updated_at<now()-:age*interval '1 second' order by updated_at limit 32
      """)
  List<Run> cold(long age);

  @Modifying
  @Query(
      """
      insert into orbit_execution_observation(topic_id,version,rule,action)
      values(:topic,:version,:rule,:action)
      on conflict (topic_id,version,rule,action) do update set hits=orbit_execution_observation.hits+1
      """)
  void observed(String topic, long version, Run.Rule rule, ExecutionPolicy.Action action);

  @Query(
      """
      select rule, action, hits from orbit_execution_observation
      where version=:version and topic_id is not distinct from cast(:topic as text)
      order by rule,action
      """)
  List<ExecutionAudit.Hit> observations(String topic, long version);

  record AuditEntry(
      Long auditId,
      String sessionId,
      String topicId,
      String userId,
      Run.Actor actor,
      Run.Stage stage,
      Run.Rule rule,
      String runId,
      String requestId,
      long policyVersion,
      Long guardVersion,
      Run.Audit action,
      Instant occurred) {}

  String AUDITS =
      """
      select a.audit_id,a.session_id,s.topic_id,s.user_id,a.run_id,a.request_id,
             a.policy_version,a.guard_version,a.action,a.rule,a.created_at as occurred,
             split_part(a.action,'_',1) as stage,
             case when a.action in ('EXECUTION_DENIED','EXECUTION_STOPPED') then 'SANDBOX' else 'ORBIT' end as actor
      from orbit_audit a join orbit_session s on s.session_id=a.session_id
      """;

  @Query(
      AUDITS
          + " where a.run_id in (:ids) and a.action not like 'OUTPUT_RECHECK%' order by a.audit_id")
  List<AuditEntry> audits(List<String> ids);

  @Query(
      AUDITS
          + """
           where (a.run_id is null or a.action like 'OUTPUT_RECHECK%') and a.created_at<now()-:age*interval '1 second'
           order by a.audit_id limit 32
          """)
  List<AuditEntry> standalone(long age);

  @Modifying
  @Query(
      """
      with archived as (
        delete from orbit_audit where audit_id=:id and (run_id is null or action like 'OUTPUT_RECHECK%')
        returning audit_id,request_id,session_id,run_id,created_at
      )
      insert into orbit_audit_archive(audit_id,request_id,session_id,run_id,created_at,object_id)
      select audit_id,request_id,session_id,run_id,created_at,:key from archived
      """)
  void archiveStandalone(long id, String key);

  @Query("select * from orbit_event where run_id in (:ids) order by sequence")
  List<EventStream.Event> archiveEvents(List<String> ids);

  @Query(
      "select session_id from orbit_run where session_id in (:ids) and status not in"
          + " ('COMPLETED','CANCELLED','FAILED')")
  List<String> busySessions(List<String> ids);

  @Modifying
  @Query("update orbit_run set archive_id=:key where run_id=:id")
  void archived(String id, String key);

  @Modifying
  @Query("delete from orbit_event where run_id=:id")
  void evictEvents(String id);

  @Modifying
  @Query("delete from orbit_audit where run_id=:id and action not like 'OUTPUT_RECHECK%'")
  void evictAudits(String id);

  @Modifying
  @Query(
      """
      update orbit_run set issue=:issue,missing_from=:missing,issue_since=coalesce(issue_since,now())
      where run_id=:id
      """)
  void problem(String id, Run.Issue issue, Long missing);

  @Modifying
  @Query("update orbit_run set issue=null,missing_from=null,issue_since=null where run_id=:id")
  void recovered(String id);

  @Query("select * from orbit_run where run_id=:id")
  Optional<Run> read(String id);

  @Query("select * from orbit_run where run_id=:id for update")
  Optional<Run> lock(String id);

  @Query("select * from orbit_run where session_id=:id and request_key=:key")
  Optional<Run> previous(String id, String key);

  @Query(
      """
      select * from orbit_run where status not in ('COMPLETED','CANCELLED','FAILED')
      and run_id>:cursor order by run_id limit 64
      """)
  List<Run> active(String cursor);

  @Query(
      """
      select exists(select 1 from orbit_run where session_id=:id
      and status not in ('COMPLETED','CANCELLED','FAILED'))
      """)
  boolean busy(String id);

  @Modifying
  @Query(
      """
      insert into orbit_run(run_id,session_id,request_id,request_key,input_text,policy_version,guard_version,status)
      values(:run,:session,:request,:key,:input,:version,:guard,'QUEUED')
      """)
  void admit(
      String run,
      String session,
      String request,
      String key,
      String input,
      long version,
      long guard);

  @Modifying
  @Query(
      """
      insert into orbit_audit(request_id,session_id,run_id,policy_version,guard_version,action,rule)
      values(:request,:session,:run,:version,:guard,:action,:rule) on conflict do nothing
      """)
  void audit(
      String request,
      String session,
      String run,
      long version,
      long guard,
      Run.Audit action,
      Run.Rule rule);

  @Modifying
  @Query(
      """
      insert into orbit_artifact(run_id,artifact_id,path,delivery)
      select :id,artifact_id,path,delivery
      from jsonb_to_recordset(cast(:metadata as jsonb)) as f(artifact_id text,path text,delivery text)
      """)
  void register(String id, String metadata);

  @Query("select artifact_id,path,delivery from orbit_artifact where run_id=:id order by path")
  List<ArtifactService.Entry> artifacts(String id);

  @Modifying
  @Query("insert into orbit_event(run_id,sequence,kind,content) values(:run,:sequence,:kind,:text)")
  void append(String run, int sequence, Run.Kind kind, String text);

  @Query("select coalesce(max(sequence),0) from orbit_event where run_id=:run")
  int cursor(String run);

  @Query(
      "select * from orbit_event where run_id=:run and sequence>:cursor order by sequence limit 64")
  List<EventStream.Event> events(String run, long cursor);

  @Modifying
  @Query(
      """
      update orbit_run set status=:status,delivery=:delivery,updated_at=now() where run_id=:id
      """)
  void transition(String id, Run.Status status, Run.Delivery delivery);

  @Modifying
  @Query(
      """
      update orbit_run set sandbox_id=:box,status='PREPARING',updated_at=now() where run_id=:id
      """)
  void prepare(String id, String box);

  @Modifying
  @Query("update orbit_run set dispatched=true,updated_at=now() where run_id=:id")
  void markDispatched(String id);

  @Modifying
  @Query("update orbit_run set internal_cursor=:cursor where run_id=:id")
  void progress(String id, long cursor);

  @Modifying
  @Query(
      """
      update orbit_run set status='SAVING',engine_result=:result,expected_last=:last,updated_at=now() where run_id=:id
      """)
  void saving(String id, Engine.Result result, long last);

  @Modifying
  @Query(
      """
      update orbit_run set status=engine_result,delivery=:delivery,internal_cursor=:cursor,
      snapshot_id=:snapshot,issue=null,missing_from=null,issue_since=null,updated_at=now() where run_id=:id
      """)
  void finish(String id, Run.Delivery delivery, long cursor, String snapshot);
}
