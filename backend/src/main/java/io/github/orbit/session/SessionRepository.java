package io.github.orbit.session;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

interface SessionRepository extends Repository<SessionService.Session, String> {
  @Query(
      """
      select case when r.dispatched and r.sandbox_id=:box and s.sandbox_id=:box
      and s.blocked_reason is null and t.enabled and t.policy_version=r.policy_version and p.audience=:audience
      and (b.state='READY' or (r.status='PREPARING' and b.state='UNKNOWN'))
      then r.status else 'FAILED' end as status
      from orbit_session s
      left join orbit_run r on r.session_id=s.session_id and r.run_id=:run
      left join orbit_binding b on b.sandbox_id=s.sandbox_id and b.session_id=s.session_id
      join orbit_topic t on s.topic_id=t.topic_id
      join orbit_member m on m.topic_id=t.topic_id and m.user_id=s.user_id
      join orbit_release p on p.topic_id=t.topic_id and p.version=t.policy_version
      where s.session_id=:id and s.user_id=:user
      """)
  Optional<Run.Status> verify(String id, String run, String user, String box, String audience);

  @Query("select * from orbit_session where session_id=:id")
  Optional<SessionService.Session> read(String id);

  @Query("select * from orbit_session where session_id=:id for update")
  Optional<SessionService.Session> lock(String id);

  @Query("select * from orbit_session where session_id in (:ids)")
  List<SessionService.Session> batch(List<String> ids);

  @Modifying
  @Query(
      "insert into orbit_session(session_id,user_id,topic_id,engine)"
          + " values(:id,:user,:topic,:engine)")
  void create(String id, String user, String topic, String engine);

  @Modifying
  @Query(
      "update orbit_session set"
          + " sandbox_id=:box,binding_version=:version,memory_version=:memory,last_used=now() where"
          + " session_id=:id")
  void bind(String id, String box, long version, long memory);

  @Modifying
  @Query("insert into orbit_binding(sandbox_id,session_id,state) values(:box,:id,'CREATING')")
  void createBinding(String id, String box);

  @Modifying
  @Query(
      "update orbit_binding set state='READY' where sandbox_id=:box and state in"
          + " ('CREATING','UNKNOWN')")
  void ready(String box);

  @Modifying
  @Query("update orbit_session set agent_session_id=session_id where sandbox_id=:box")
  void initialized(String box);

  @Query("select exists(select 1 from orbit_binding where sandbox_id=:box and state='UNKNOWN')")
  boolean isUnknown(String box);

  @Modifying
  @Query(
      "update orbit_binding set state='UNKNOWN' where sandbox_id=:box and state in"
          + " ('READY','CREATING')")
  void unknown(String box);

  @Query(
      """
      select s.* from orbit_session s
      where s.sandbox_id is not null and (s.blocked_reason='RELEASING' or
      (s.blocked_reason is null and (s.last_used<now()-:idle*interval '1 second' )
      and not exists(select 1 from orbit_run where session_id=s.session_id and status not in ('COMPLETED','CANCELLED','FAILED'))))
      order by s.last_used limit 32 for update of s skip locked
      """)
  List<SessionService.Session> idle(long idle);

  @Modifying
  @Query("update orbit_session set blocked_reason='RELEASING' where session_id=:id")
  void block(String id);

  @Modifying
  @Query(
      "update orbit_binding set state='RELEASING' where sandbox_id=:box and terminated_at is null")
  void releasing(String box);

  @Modifying
  @Query(
      "update orbit_binding set state='TERMINATED',terminated_at=now() where sandbox_id=:box and"
          + " state='RELEASING'")
  void terminated(String box);

  @Modifying
  @Query(
      "update orbit_session set"
          + " sandbox_id=null,agent_session_id=null,binding_version=null,memory_version=null,blocked_reason=null"
          + " where sandbox_id=:box and blocked_reason='RELEASING'")
  void clear(String box);

  @Modifying
  @Query("update orbit_session set last_used=now(),snapshot_id=:snapshot where session_id=:id")
  void commitSnapshot(String id, String snapshot);
}
