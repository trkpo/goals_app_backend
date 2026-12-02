package ru.trkpo.goals.profiles.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.profiles.domain.AccountDeletion;
import ru.trkpo.goals.profiles.domain.OwnProfile;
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
    db.sql(
            """
            delete from identity.password_recovery_events
            where email in (select lower(email) from identity.users where id = :userId)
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

  public Optional<OwnProfile> findOwnProfile(UUID userId) {
    return db.sql(
            """
            select p.user_id, p.nickname, u.email, p.avatar_id, u.created_at, p.version,
                   (select count(*) from goals.goals g where g.user_id = p.user_id) as goals_created,
                   (select count(*) from feed.publications f where f.author_id = p.user_id)
                       as results_published,
                   (select coalesce(round(avg(r.self_score), 1), 0.0)
                    from goals.goals g join goals.reflections r on r.goal_id = g.id
                    where g.user_id = p.user_id and g.status = 'completed') as average_self_score
            from profiles.profiles p
            join identity.users u on u.id = p.user_id
            where p.user_id = :userId and u.deleted_at is null
            """)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new OwnProfile(
                    rs.getObject("user_id", UUID.class),
                    rs.getString("nickname"),
                    rs.getString("email"),
                    rs.getString("avatar_id"),
                    rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                    rs.getInt("goals_created"),
                    rs.getInt("results_published"),
                    rs.getBigDecimal("average_self_score"),
                    rs.getLong("version")))
        .optional();
  }

  public boolean lockAccount(UUID userId) {
    return db.sql("select id from identity.users where id = :id and deleted_at is null for update")
        .param("id", userId)
        .query(UUID.class)
        .optional()
        .isPresent();
  }

  public boolean avatarExists(String avatarId) {
    return db.sql("select avatar_id from profiles.avatars where avatar_id = :id for key share")
        .param("id", avatarId)
        .query(String.class)
        .optional()
        .isPresent();
  }

  public boolean emailInUse(String email) {
    return db.sql(
            "select exists(select 1 from identity.users where lower(email) = :email and deleted_at is null)")
        .param("email", email)
        .query(Boolean.class)
        .single();
  }

  public void updateOwnProfile(UUID userId, String nickname, @Nullable String avatarId) {
    db.sql(
            """
            update profiles.profiles
            set nickname = :nickname, avatar_id = :avatarId, version = version + 1,
                updated_at = clock_timestamp()
            where user_id = :userId
            """)
        .param("userId", userId)
        .param("nickname", nickname)
        .param("avatarId", avatarId, java.sql.Types.VARCHAR)
        .update();
  }

  public void saveEmailChange(UUID userId, String email, String codeHash) {
    db.sql(
            """
            insert into identity.profile_email_changes (user_id, email, code_hash, expires_at)
            values (:userId, :email, :codeHash, clock_timestamp() + interval '10 minutes')
            on conflict (user_id) do update
            set email = excluded.email, code_hash = excluded.code_hash,
                expires_at = excluded.expires_at
            """)
        .param("userId", userId)
        .param("email", email)
        .param("codeHash", codeHash)
        .update();
  }

  public Optional<EmailChange> activeEmailChange(UUID userId) {
    return db.sql(
            """
            select email, code_hash from identity.profile_email_changes
            where user_id = :userId and expires_at > clock_timestamp()
            """)
        .param("userId", userId)
        .query((rs, row) -> new EmailChange(rs.getString("email"), rs.getString("code_hash")))
        .optional();
  }

  public void applyEmailChange(UUID userId, String email) {
    db.sql(
            """
            update identity.users
            set email = :email, email_confirmed_at = clock_timestamp(),
                version = version + 1, updated_at = clock_timestamp()
            where id = :userId
            """)
        .param("email", email)
        .param("userId", userId)
        .update();
    db.sql("delete from identity.profile_email_changes where user_id = :userId")
        .param("userId", userId)
        .update();
  }

  public record EmailChange(String email, String codeHash) {}

  private static Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
