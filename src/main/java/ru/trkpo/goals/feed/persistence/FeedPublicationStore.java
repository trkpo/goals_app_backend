package ru.trkpo.goals.feed.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.feed.domain.FeedPublication;
import ru.trkpo.goals.feed.domain.LockedGoal;

@Repository
public class FeedPublicationStore {

  private final JdbcClient db;

  public FeedPublicationStore(JdbcClient db) {
    this.db = db;
  }

  public Optional<LockedGoal> lockGoal(UUID goalId, UUID userId) {
    return db.sql(
            """
            select g.id, g.status::text as status, g.expected_result,
                   exists(select 1 from goals.reflections r where r.goal_id = g.id)
                       as has_reflection
            from goals.goals g
            where g.id = :goalId and g.user_id = :userId
            for update
            """)
        .param("goalId", goalId)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new LockedGoal(
                    rs.getObject("id", UUID.class),
                    rs.getString("status"),
                    rs.getString("expected_result"),
                    rs.getBoolean("has_reflection")))
        .optional();
  }

  public Optional<FeedPublication> findByGoalId(UUID goalId) {
    return db.sql(
            """
            select p.id, p.goal_id, p.visibility::text as status, g.expected_result
            from feed.publications p
            join goals.goals g on g.id = p.goal_id
            where p.goal_id = :goalId
            """)
        .param("goalId", goalId)
        .query(
            (rs, row) ->
                new FeedPublication(
                    rs.getObject("id", UUID.class),
                    rs.getObject("goal_id", UUID.class),
                    rs.getString("status"),
                    rs.getString("expected_result")))
        .optional();
  }

  public FeedPublication insert(
      UUID goalId, UUID authorId, Instant publishedAt, String expectedResult) {
    UUID publicationId =
        db.sql(
                """
                insert into feed.publications
                    (goal_id, author_id, visibility, published_at, created_at, updated_at)
                values
                    (:goalId, :authorId, 'visible',
                     cast(:publishedAt as timestamptz), cast(:publishedAt as timestamptz),
                     cast(:publishedAt as timestamptz))
                returning id
                """)
            .param("goalId", goalId)
            .param("authorId", authorId)
            .param("publishedAt", OffsetDateTime.ofInstant(publishedAt, ZoneOffset.UTC))
            .query(UUID.class)
            .single();
    return new FeedPublication(publicationId, goalId, "visible", expectedResult);
  }

  public Optional<FeedPublication> lockOwnedPublication(UUID publicationId, UUID userId) {
    return db.sql(
            """
            select p.id, p.goal_id, p.visibility::text as status, g.expected_result
            from feed.publications p
            join goals.goals g on g.id = p.goal_id
            where p.id = :publicationId and p.author_id = :userId
            for update of p
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new FeedPublication(
                    rs.getObject("id", UUID.class),
                    rs.getObject("goal_id", UUID.class),
                    rs.getString("status"),
                    rs.getString("expected_result")))
        .optional();
  }

  public void updateVisibility(UUID publicationId, String visibility, Instant updatedAt) {
    db.sql(
            """
            update feed.publications
            set visibility = cast(:visibility as feed.publication_visibility),
                version = version + 1,
                updated_at = cast(:updatedAt as timestamptz)
            where id = :publicationId
            """)
        .param("publicationId", publicationId)
        .param("visibility", visibility)
        .param("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
        .update();
  }

  public void insertDeletionSignal(UUID publicationId) {
    db.sql(
            """
            insert into feed.projection_deletions (publication_id, reason)
            values (:publicationId, cast('publication_deleted' as feed.deletion_reason))
            """)
        .param("publicationId", publicationId)
        .update();
  }

  public void delete(UUID publicationId) {
    db.sql("delete from feed.publications where id = :publicationId")
        .param("publicationId", publicationId)
        .update();
  }
}
