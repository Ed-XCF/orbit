package io.github.orbit.session;

import io.github.orbit.EngineName;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

interface SessionRepository extends Repository<SessionService.Session, String> {
  @Query(
      """
      select exists(select 1 from orbit_binding where sandbox_id=:box and session_id=:id
       and state='READY' and policy_version=:version)
      """)
  boolean readyFor(String box, String id, long version);

  @Modifying
  @Query(
      "update orbit_session set clarify_json=:pending,clarify_until=:expiry where session_id=:id")
  void clarify(String id, String pending, Long expiry);

  @Modifying
  @Query("update orbit_session set clarify_json=null,clarify_until=null where clarify_until<=:now")
  void expire(long now);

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
  void create(String id, String user, String topic, EngineName engine);

  @Modifying
  @Query(
      "update orbit_session set"
          + " sandbox_id=:box,binding_version=:version,memory_version=:memory,last_used=now()"
          + " where session_id=:id")
  void bind(String id, String box, long version, long memory);

  @Modifying
  @Query(
      "insert into orbit_binding(sandbox_id,session_id,state,policy_version,image)"
          + " values(:box,:id,'CREATING',:version,:image)")
  void createBinding(String id, String box, long version, String image);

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
