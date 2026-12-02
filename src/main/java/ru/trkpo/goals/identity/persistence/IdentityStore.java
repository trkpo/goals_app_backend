package ru.trkpo.goals.identity.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.identity.domain.Identity;

@Repository
public class IdentityStore {

  private final JdbcClient db;

  public IdentityStore(JdbcClient db) {
    this.db = db;
  }

  public record Credentials(Identity identity, String passwordHash) {}

  public record RefreshSession(UUID id, UUID userId) {}

  public Optional<Identity> createPendingUser(String email, String passwordHash) {
    return db.sql(
            """
            with pending_user as (
              insert into identity.users (email, password_hash)
              values (:email, :passwordHash)
              on conflict (lower(email)) where deleted_at is null do nothing
              returning id, email, email_confirmed_at, created_at
            ), new_profile as (
              insert into profiles.profiles (user_id, nickname)
              select id, 'Пользователь' from pending_user
              returning user_id
            )
            select u.id, u.email, u.email_confirmed_at, u.created_at
            from pending_user u join new_profile p on p.user_id = u.id
            """)
        .param("email", email)
        .param("passwordHash", passwordHash)
        .query((rs, row) -> identity(rs))
        .optional();
  }

  public record EmailConfirmationTarget(UUID id, String email, boolean emailConfirmed) {}

  public record ConfirmationCode(UUID id, String codeHash) {}

  public Optional<EmailConfirmationTarget> findEmailConfirmationTarget(String email) {
    return db.sql(
            """
            select id, email, email_confirmed_at
            from identity.users
            where lower(email) = lower(:email) and deleted_at is null
            """)
        .param("email", email)
        .query(
            (rs, row) ->
                new EmailConfirmationTarget(
                    rs.getObject("id", UUID.class),
                    rs.getString("email"),
                    rs.getObject("email_confirmed_at") != null))
        .optional();
  }

  public Optional<ConfirmationCode> lockActiveConfirmationCode(UUID userId) {
    return db.sql(
            """
            select id, code_hash
            from identity.email_confirmation_codes
            where user_id = :userId and consumed_at is null and expires_at > clock_timestamp()
            for update
            """)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new ConfirmationCode(rs.getObject("id", UUID.class), rs.getString("code_hash")))
        .optional();
  }

  public void invalidateActiveConfirmationCodes(UUID userId) {
    db.sql(
            """
            update identity.email_confirmation_codes
            set consumed_at = clock_timestamp()
            where user_id = :userId and consumed_at is null
            """)
        .param("userId", userId)
        .update();
  }

  public void saveConfirmationCode(UUID userId, String codeHash, Duration ttl) {
    db.sql(
            """
            insert into identity.email_confirmation_codes (user_id, code_hash, expires_at)
            values (:userId, :codeHash, clock_timestamp() + make_interval(secs => :seconds))
            """)
        .param("userId", userId)
        .param("codeHash", codeHash)
        .param("seconds", ttl.toSeconds())
        .update();
  }

  public void consumeConfirmationCode(UUID id) {
    db.sql(
            """
            update identity.email_confirmation_codes
            set consumed_at = clock_timestamp()
            where id = :id and consumed_at is null
            """)
        .param("id", id)
        .update();
  }

  public void markEmailConfirmed(UUID userId) {
    db.sql(
            """
            update identity.users
            set email_confirmed_at = coalesce(email_confirmed_at, clock_timestamp()),
                updated_at = clock_timestamp(),
                version = version + 1
            where id = :id and deleted_at is null
            """)
        .param("id", userId)
        .update();
  }

  public Optional<Credentials> findCredentials(String email) {
    return db.sql(
            """
            select id, email, email_confirmed_at, created_at, password_hash
            from identity.users
            where lower(email) = lower(:email) and deleted_at is null
            """)
        .param("email", email)
        .query((rs, row) -> new Credentials(identity(rs), rs.getString("password_hash")))
        .optional();
  }

  public Optional<Identity> findConfirmedIdentity(UUID userId) {
    return db.sql(
            """
            select id, email, email_confirmed_at, created_at
            from identity.users
            where id = :id and deleted_at is null and email_confirmed_at is not null
            """)
        .param("id", userId)
        .query((rs, row) -> identity(rs))
        .optional();
  }

  public Optional<Credentials> lockCredentials(UUID userId) {
    return db.sql(
            """
            select id, email, email_confirmed_at, created_at, password_hash
            from identity.users
            where id = :id and deleted_at is null and email_confirmed_at is not null
            for update
            """)
        .param("id", userId)
        .query((rs, row) -> new Credentials(identity(rs), rs.getString("password_hash")))
        .optional();
  }

  public void updatePassword(UUID userId, String passwordHash) {
    db.sql(
            """
            update identity.users
            set password_hash = :hash, version = version + 1, updated_at = now()
            where id = :id and deleted_at is null
            """)
        .param("hash", passwordHash)
        .param("id", userId)
        .update();
  }

  public boolean isActiveSession(UUID userId, UUID sessionId) {
    return db.sql(
            """
            select exists (
                select 1
                from identity.sessions
                where id = :id and user_id = :userId
                  and revoked_at is null and expires_at > clock_timestamp()
            )
            """)
        .param("id", sessionId)
        .param("userId", userId)
        .query(Boolean.class)
        .single();
  }

  public int revokeOtherSessions(UUID userId, UUID keepSessionId) {
    return db.sql(
            """
            update identity.sessions
            set revoked_at = now(), updated_at = now()
            where user_id = :userId and id <> :keepSessionId and revoked_at is null
            """)
        .param("userId", userId)
        .param("keepSessionId", keepSessionId)
        .update();
  }

  public int revokeAllSessions(UUID userId) {
    return db.sql(
            """
            update identity.sessions
            set revoked_at = now(), updated_at = now()
            where user_id = :userId and revoked_at is null
            """)
        .param("userId", userId)
        .update();
  }

  public Optional<RefreshSession> lockActiveSession(String hash) {
    return db.sql(
            """
            select s.id, s.user_id
            from identity.sessions s
            join identity.users u on u.id = s.user_id
            where s.refresh_token_hash = :hash and s.revoked_at is null
              and s.expires_at > clock_timestamp()
              and u.deleted_at is null and u.email_confirmed_at is not null
            for update of s
            """)
        .param("hash", hash)
        .query(
            (rs, row) ->
                new RefreshSession(
                    rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)))
        .optional();
  }

  public UUID createSession(UUID userId, String hash, Duration ttl) {
    return db.sql(
            """
            insert into identity.sessions (user_id, refresh_token_hash, expires_at)
            values (:userId, :hash, now() + make_interval(secs => :seconds))
            returning id
            """)
        .param("userId", userId)
        .param("hash", hash)
        .param("seconds", ttl.toSeconds())
        .query(UUID.class)
        .single();
  }

  public void markReplaced(UUID previousId, UUID replacementId) {
    db.sql(
            """
            update identity.sessions
            set revoked_at = now(), replaced_by_id = :replacement, updated_at = now()
            where id = :previous
            """)
        .param("replacement", replacementId)
        .param("previous", previousId)
        .update();
  }

  private static Identity identity(ResultSet rs) throws SQLException {
    return new Identity(
        rs.getObject("id", UUID.class),
        rs.getString("email"),
        rs.getObject("email_confirmed_at") != null,
        rs.getObject("created_at", OffsetDateTime.class).toInstant());
  }
}
