package io.github.orbit.session;

import io.github.orbit.sandbox.Engine;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

interface RunRepository extends Repository<Run, String> {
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
      insert into orbit_audit(request_id,session_id,run_id,policy_version,action)
      values(:request,:session,:run,:version,:action)
      """)
  void audit(String request, String session, String run, long version, Run.Audit action);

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
  @Query(
      """
      update orbit_run set status='SAVING',engine_result=:result,updated_at=now() where run_id=:id
      """)
  void saving(String id, Engine.Result result);

  @Modifying
  @Query(
      """
      update orbit_run set status=engine_result,delivery=:delivery,internal_cursor=:cursor,
      snapshot_id=:snapshot,updated_at=now() where run_id=:id
      """)
  void finish(String id, Run.Delivery delivery, long cursor, String snapshot);
}
