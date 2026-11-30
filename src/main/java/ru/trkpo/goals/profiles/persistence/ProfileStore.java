package ru.trkpo.goals.profiles.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.profiles.domain.PublicProfile;

@Repository
public class ProfileStore {

  private final JdbcClient db;

  public ProfileStore(JdbcClient db) {
    this.db = db;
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
