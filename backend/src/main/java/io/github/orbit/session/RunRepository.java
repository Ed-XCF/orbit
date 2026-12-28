package io.github.orbit.session;

import io.github.orbit.sandbox.Engine;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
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

  record Limits(
      @NotNull @PositiveOrZero Long revision,
      @Positive int maxActive,
      @Positive int maxPerUser,
      @Positive int maxPerTopic) {}

  @Query("select * from orbit_capacity where id=1")
  Limits limits();

  @Query("select * from orbit_capacity where id=1 for update")
  Limits quotaLock();

  @Modifying
  @Query(
      "update orbit_capacity set"
          + " revision=revision+1,max_active=:total,max_per_user=:perUser,max_per_topic=:perTopic"
          + " where id=1 and revision=:revision")
  int updateLimits(long revision, int total, int perUser, int perTopic);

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
      insert into orbit_run(run_id,session_id,request_id,request_key,input_text,policy_version,status)
      values(:run,:session,:request,:key,:input,:version,'QUEUED')
      """)
  void admit(String run, String session, String request, String key, String input, long version);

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
