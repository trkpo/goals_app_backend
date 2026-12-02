package ru.trkpo.goals.feed.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.feed.domain.ReactionCounts;
import ru.trkpo.goals.feed.domain.ReactionState;

@Repository
public class FeedReactionStore {

  private final JdbcClient db;

  public FeedReactionStore(JdbcClient db) {
    this.db = db;
  }

  public Optional<UUID> lockPublication(UUID publicationId) {
    return db.sql("select author_id from feed.publications where id = :publicationId for update")
        .param("publicationId", publicationId)
        .query(UUID.class)
        .optional();
  }

  public Optional<String> findReaction(UUID publicationId, UUID userId) {
    return db.sql(
            """
            select reaction::text
            from feed.reactions
            where publication_id = :publicationId and user_id = :userId
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .query(String.class)
        .optional();
  }

  public void upsertReaction(UUID publicationId, UUID userId, String reaction, Instant updatedAt) {
    db.sql(
            """
            insert into feed.reactions (publication_id, user_id, reaction, updated_at)
            values (:publicationId, :userId, cast(:reaction as feed.reaction_type),
                    cast(:updatedAt as timestamptz))
            on conflict (publication_id, user_id) do update set
                reaction = excluded.reaction,
                updated_at = excluded.updated_at
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .param("reaction", reaction)
        .param("updatedAt", OffsetDateTime.ofInstant(updatedAt, ZoneOffset.UTC))
        .update();
  }

  public void deleteReaction(UUID publicationId, UUID userId) {
    db.sql(
            """
            delete from feed.reactions
            where publication_id = :publicationId and user_id = :userId
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .update();
  }

  public ReactionState state(UUID publicationId, UUID userId) {
    return db.sql(
            """
            select
                coalesce(sum(case when reaction = 'support' then 1 else 0 end), 0)
                    as support_count,
                coalesce(sum(case when reaction = 'energy' then 1 else 0 end), 0)
                    as energy_count,
                count(*) as reactions_total,
                max(case when user_id = :userId then reaction::text end) as my_reaction
            from feed.reactions
            where publication_id = :publicationId
            """)
        .param("publicationId", publicationId)
        .param("userId", userId)
        .query(
            (rs, row) ->
                new ReactionState(
                    publicationId,
                    rs.getString("my_reaction"),
                    new ReactionCounts(rs.getLong("support_count"), rs.getLong("energy_count")),
                    rs.getLong("reactions_total")))
        .single();
  }
}
