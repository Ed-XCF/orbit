package io.github.orbit.session;

import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@Profile("runtime")
@RequiredArgsConstructor
class SandboxBindings {
  private final JdbcClient db;

  enum Status {
    STARTING,
    RUNNING,
    UNKNOWN,
    STOPPING,
    STOPPED,
    FAILED
  }

  record Sandbox(
      String sandboxId,
      String instanceId,
      String sessionId,
      String userId,
      String topicId,
      long generation,
      long configVersion,
      long memoryVersion,
      Status status,
      boolean stopRequested,
      boolean historyRestoreFailed,
      String absenceReference,
      OffsetDateTime createdAt,
      OffsetDateTime readyAt,
      OffsetDateTime stsExpiresAt,
      OffsetDateTime stoppedAt) {
    AuditLog.Context context() {
      return new AuditLog.Context(topicId, userId, sessionId, null, sandboxId, configVersion, null);
    }
  }

  record Binding(String sandboxId, long generation, String instanceId, long policyVersion) {}

  Binding requireRunning(String sessionId) {
    var box =
        current(sessionId)
            .filter(b -> b.status() == Status.RUNNING)
            .orElseThrow(() -> new ServiceException(HttpStatus.CONFLICT));
    return new Binding(box.sandboxId(), box.generation(), box.instanceId(), box.configVersion());
  }

  Optional<Sandbox> current(String sessionId) {
    return db.sql("select * from orbit_sandbox where session_id=? and stopped_at is null")
        .param(sessionId)
        .query(Sandbox.class)
        .optional();
  }

  Sandbox lock(String id) {
    return db.sql("select * from orbit_sandbox where sandbox_id=? for update")
        .param(id)
        .query(Sandbox.class)
        .optional()
        .orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
  }

  List<Sandbox> active() {
    return db.sql("select * from orbit_sandbox where stopped_at is null order by created_at")
        .query(Sandbox.class)
        .list();
  }

  List<Sandbox> list(int limit, int offset) {
    return db.sql(
            "select * from orbit_sandbox order by created_at desc,sandbox_id limit ? offset ?")
        .params(limit, offset)
        .query(Sandbox.class)
        .list();
  }

  private record Limits(int maxActive, int maxPerUser, int maxPerTopic) {}

  static class HistoryRestoreFailed extends ServiceException {
    HistoryRestoreFailed() {
      super(HttpStatus.CONFLICT);
    }
  }

  private record Scope(boolean platformFull, boolean userFull, boolean topicFull) {
    boolean full() {
      return platformFull || userFull || topicFull;
    }
  }

  private Scope scope(String user, String topic, int topicLimit, Limits limits) {
    return db.sql(
            """
            select count(*) >= ? as platform_full,
              count(*) filter(where user_id=?) >= ? as user_full,
              count(*) filter(where topic_id=?) >= ? as topic_full
            from orbit_sandbox where stopped_at is null
            """)
        .params(
            limits.maxActive(),
            user,
            limits.maxPerUser(),
            topic,
            Math.min(topicLimit, limits.maxPerTopic()))
        .query(Scope.class)
        .single();
  }

  List<Sandbox> blocked(String user, String topic, int topicLimit) {
    var limits = db.sql("select * from orbit_capacity where id=1").query(Limits.class).single();
    var scope = scope(user, topic, topicLimit, limits);
    if (scope.platformFull()) return active();
    return db.sql(
            """
             select * from orbit_sandbox where stopped_at is null
             and ((? and user_id=?) or (? and topic_id=?)) order by created_at
            """)
        .params(scope.userFull(), user, scope.topicFull(), topic)
        .query(Sandbox.class)
        .list();
  }

  // Serialize across replicas. Lock the latest generation before checking its recovery
  // failure so an ordinary poll racing a failed ready callback cannot recreate it.
  Optional<Sandbox> reserve(
      String session,
      String user,
      String topic,
      long version,
      long memory,
      int topicLimit,
      boolean retry) {
    var limits =
        db.sql("select * from orbit_capacity where id=1 for update").query(Limits.class).single();
    var previous =
        db.sql(
                """
                select * from orbit_sandbox where session_id=? order by generation desc limit 1 for update
                """)
            .param(session)
            .query(Sandbox.class)
            .optional();
    if (previous.isPresent()) {
      if (previous.get().historyRestoreFailed() && !retry) throw new HistoryRestoreFailed();
      if (previous.get().stoppedAt() == null) return Optional.empty();
    }
    if (scope(user, topic, topicLimit, limits).full()) return Optional.empty();
    return db.sql(
            """
            insert into orbit_sandbox(sandbox_id,generation,user_id,topic_id,session_id,status,config_version,memory_version)
            select ?, coalesce(max(generation),0)+1, ?, ?, ?, 'STARTING', ?, ?
            from orbit_sandbox where session_id=?
            on conflict (session_id) where stopped_at is null do nothing returning *
            """)
        .params(UUID.randomUUID().toString(), user, topic, session, version, memory, session)
        .query(Sandbox.class)
        .optional();
  }

  void terminate(Sandbox box) {
    db.sql(
            """
            update orbit_sandbox set status=case when startup_failed or (ready_at is null and not stop_requested) then 'FAILED' else 'STOPPED' end,
               stopped_at=now() where sandbox_id=? and stopped_at is null
            """)
        .param(box.sandboxId())
        .update();
  }

  Sandbox observe(String id, String instance, Status status) {
    return db.sql(
            """
            update orbit_sandbox set instance_id=coalesce(instance_id,?),status=?
            where sandbox_id=? and stopped_at is null returning *
            """)
        .params(instance, status.name(), id)
        .query(Sandbox.class)
        .single();
  }

  Sandbox requestStop(String id, boolean startupFailed, boolean historyFailed) {
    return db.sql(
            """
            update orbit_sandbox set stop_requested=true,startup_failed=startup_failed or ?,
              history_restore_failed=history_restore_failed or ?,status='STOPPING'
            where sandbox_id=? and stopped_at is null returning *
            """)
        .params(startupFailed, historyFailed, id)
        .query(Sandbox.class)
        .single();
  }

  // Admission locks this same row before inserting the next generation.
  Sandbox recordLateFailure(String id, boolean historyFailed) {
    return db.sql(
            """
            update orbit_sandbox b set startup_failed=true, status='FAILED',
              history_restore_failed=history_restore_failed or ?
            where b.sandbox_id=? and b.stopped_at is not null and b.ready_at is null
              and not exists(select 1 from orbit_sandbox newer
                where newer.session_id=b.session_id and newer.generation>b.generation)
            returning *
            """)
        .params(historyFailed, id)
        .query(Sandbox.class)
        .optional()
        .orElseThrow(() -> new ServiceException(HttpStatus.CONFLICT));
  }

  void confirmAbsent(String id, String reference) {
    db.sql(
            """
            update orbit_sandbox set absence_reference=?,status='FAILED',stopped_at=now()
            where sandbox_id=? and status='UNKNOWN' and instance_id is null
            """)
        .params(reference, id)
        .update();
  }

  void ready(String id, long expiresAt) {
    db.sql(
            """
            update orbit_sandbox set status='RUNNING',ready_at=clock_timestamp(),sts_expires_at=to_timestamp(?)
            where sandbox_id=? and status='STARTING'
            """)
        .params(expiresAt, id)
        .update();
  }
}
