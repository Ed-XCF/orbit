package io.github.orbit.session;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;

interface SessionRepository extends Repository<SessionService.Session, String> {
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
  @Query("update orbit_session set sandbox_id=:box where session_id=:id")
  void bind(String id, String box);

  @Modifying
  @Query("update orbit_session set snapshot_id=:snapshot where session_id=:id")
  void commitSnapshot(String id, String snapshot);
}
