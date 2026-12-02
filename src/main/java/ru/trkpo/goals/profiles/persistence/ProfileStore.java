package ru.trkpo.goals.profiles.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.profiles.domain.AccountDeletion;
import ru.trkpo.goals.profiles.domain.PublicProfile;

@Repository
public class ProfileStore {

  private final JdbcClient db;

  public ProfileStore(JdbcClient db) {
    this.db = db;
  }

  /**
   * Blocks sign-in and further deletion attempts. The row is kept until the cleanup job removes it
   * so the deletion can be replayed through idempotency and audited.
   */
  public Optional<AccountDeletion> softDeleteUser(UUID userId) {
    return db.sql(
            """
            update identity.users
            set deleted_at = now(), updated_at = now(), version = version + 1
            where id = :userId and deleted_at is null
            returning deleted_at,
                      deleted_at + interval '24 hours' as feed_cleanup_deadline
            """)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new AccountDeletion(
                    toInstant(rs.getObject("deleted_at", OffsetDateTime.class)),
                    toInstant(rs.getObject("feed_cleanup_deadline", OffsetDateTime.class))))
        .optional();
  }

  public void lockAccountGoals(UUID userId) {
    db.sql("select id from goals.goals where user_id = :userId order by id for update")
        .param("userId", userId)
        .query(UUID.class)
        .list();
  }

  /** Emits removal signals before the publication rows disappear from the truth store. */
  public void insertAccountDeletionSignals(UUID userId) {
    db.sql(
            """
            insert into feed.projection_deletions (publication_id, reason)
            select p.id, cast('account_deleted' as feed.deletion_reason)
            from feed.publications p
            join goals.goals g on g.id = p.goal_id
            where p.author_id = :userId or g.user_id = :userId
            """)
        .param("userId", userId)
        .update();
  }

  /** Physically removes every row owned by the account; the user row stays soft-deleted. */
  public void deleteAccountData(UUID userId) {
    db.sql("delete from feed.reactions where user_id = :userId").param("userId", userId).update();
    db.sql("delete from feed.publications where author_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from goals.goals where user_id = :userId").param("userId", userId).update();
    db.sql("delete from notifications.reminders where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from notifications.notifications where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from notifications.settings where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from profiles.profiles where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from identity.sessions where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from identity.email_confirmation_codes where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql("delete from identity.password_reset_requests where user_id = :userId")
        .param("userId", userId)
        .update();
    db.sql(
            """
            delete from identity.auth_rate_attempts
            where subject in (select lower(email) from identity.users where id = :userId)
            """)
        .param("userId", userId)
        .update();
  }

  public Optional<PublicProfile> findPublicProfile(UUID userId) {
    return db.sql(
            """
            select p.user_id, p.nickname, p.avatar_id, u.created_at as registered_at,
                   p.goals_created, p.results_published
            from profiles.profiles p
            join identity.users u on u.id = p.user_id
            where p.user_id = :userId and u.deleted_at is null
            """)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new PublicProfile(
                    rs.getObject("user_id", UUID.class),
                    rs.getString("nickname"),
                    rs.getString("avatar_id"),
                    toInstant(rs.getObject("registered_at", OffsetDateTime.class)),
                    rs.getInt("goals_created"),
                    rs.getInt("results_published")))
        .optional();
  }

  private static Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
