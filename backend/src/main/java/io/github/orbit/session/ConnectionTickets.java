package io.github.orbit.session;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

@Repository
@Profile("runtime")
@RequiredArgsConstructor
class ConnectionTickets {
  static final int LIFETIME_SECONDS = 60;
  private final JdbcClient db;
  private final SecureRandom random = new SecureRandom();

  String issue(String id) {
    byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.sql(
            """
            insert into orbit_connection_ticket(digest,sandbox_id,expires_at)
            values(?,?,clock_timestamp() + ? * interval '1 second')
            """)
        .params(digest(ticket), id, LIFETIME_SECONDS)
        .update();
    return ticket;
  }

  boolean consume(String id, String ticket) {
    return db.sql(
                """
                delete from orbit_connection_ticket
                where sandbox_id=? and digest=? and expires_at > clock_timestamp()
                """)
            .params(id, digest(ticket))
            .update()
        == 1;
  }

  @Scheduled(fixedDelayString = "PT15M")
  void purge() {
    db.sql("delete from orbit_connection_ticket where expires_at<=now()").update();
  }

  private static String digest(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
