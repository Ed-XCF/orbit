package io.github.orbit.session;

import io.github.orbit.EngineName;
import io.github.orbit.ServiceExceptionControllerAdvice.ServiceException;
import io.github.orbit.audit.AuditLog;
import io.github.orbit.sandbox.ObjectKeys;
import io.github.orbit.topic.TopicAccess;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("runtime")
@RequiredArgsConstructor
class SessionAccess {
  private final JdbcClient db;
  private final TopicAccess topics;
  private final AuditLog audit;

  @org.springframework.beans.factory.annotation.Value("${orbit.model:}")
  private String defaultModel;

  String model(String session) {
    return db.sql("select coalesce(model,'') from orbit_session where session_id=?")
        .param(session)
        .query(String.class)
        .single();
  }

  record Session(String sessionId, String topicId, String userId, EngineName engine) {
    ObjectKeys.Session directory() {
      return new ObjectKeys.Session(topicId, userId, sessionId);
    }
  }

  static void validateUser(String user) {
    if (user == null
        || user.isBlank()
        || user.length() > 128
        || user.contains(",")
        || !user.equals(user.strip())
        || user.chars().anyMatch(Character::isISOControl))
      throw new ServiceException(HttpStatus.UNPROCESSABLE_CONTENT);
  }

  private TopicAccess.Policy permitted(String topic, String user) {
    var policy = topics.require(topic, false);
    if (!db.sql("select enabled from orbit_user_access where topic_id=? and user_id=?")
        .params(topic, user)
        .query(Boolean.class)
        .optional()
        .orElse(true)) throw new ServiceException(HttpStatus.FORBIDDEN);
    return policy;
  }

  @Transactional
  public Session create(String topic, String user) {
    validateUser(user);
    var policy = permitted(topic, user);
    var id = "s_" + UUID.randomUUID().toString().replace("-", "");
    db.sql(
            """
            insert into orbit_session(session_id,topic_id,user_id,engine,model)
            select ?,topic_id,?,?,coalesce(nullif(model,''),?) from orbit_release
            where topic_id=? and version=?
            """)
        .params(id, user, policy.engine().name(), defaultModel, topic, policy.policyVersion())
        .update();
    audit.append(
        new AuditLog.Context(topic, user, id, null, null, policy.policyVersion(), null),
        "BACKEND",
        "SESSION_CREATE",
        "SUCCESS",
        null,
        Map.of());
    return new Session(id, topic, user, policy.engine());
  }

  Session require(String sessionId, String userId) {
    validateUser(userId);
    var session =
        db.sql(
                """
                select session_id,topic_id,user_id,engine from orbit_session
                where session_id=? and user_id=?
                """)
            .params(sessionId, userId)
            .query(Session.class)
            .optional()
            .orElseThrow(() -> new ServiceException(HttpStatus.NOT_FOUND));
    permitted(session.topicId(), userId);
    return session;
  }

  List<Session> list(String user, String after, int limit) {
    validateUser(user);
    return db.sql(
            """
            select s.session_id,s.topic_id,s.user_id,s.engine from orbit_session s
            join orbit_topic t using(topic_id)
            join orbit_release r on r.topic_id=t.topic_id and r.version=t.policy_version
            left join orbit_user_access a on a.topic_id=s.topic_id and a.user_id=s.user_id
            where s.user_id=? and t.enabled and not r.draft_only and coalesce(a.enabled,true)
              and s.session_id>?
            order by s.session_id limit ?
            """)
        .params(user, after, limit)
        .query(Session.class)
        .list();
  }
}
