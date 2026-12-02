package ru.trkpo.goals.feed.persistence;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.trkpo.goals.feed.domain.FeedAuthor;
import ru.trkpo.goals.feed.domain.FeedCursor;
import ru.trkpo.goals.feed.domain.FeedItem;
import ru.trkpo.goals.feed.domain.FeedReactions;

@Repository
public class FeedStore {

  private final JdbcClient db;

  public FeedStore(JdbcClient db) {
    this.db = db;
  }

  public List<FeedItem> findPage(
      String sort,
      @Nullable String result,
      @Nullable UUID viewerId,
      @Nullable FeedCursor cursor,
      int limit) {
    boolean popular = "popular".equals(sort);
    StringBuilder sql =
        new StringBuilder(
            """
            select p.id as publication_id, p.published_at,
                   u.id as author_id, pr.nickname, pr.avatar_id,
                   g.title, g.expected_result, r.fact_text, r.result::text as result,
                   r.self_score,
                   coalesce(sum(case when re.reaction = 'support' then 1 else 0 end), 0)
                       as support_count,
                   coalesce(sum(case when re.reaction = 'energy' then 1 else 0 end), 0)
                       as energy_count,
                   count(re.*) as reactions_total,
                   max(case when re.user_id = cast(:viewerId as uuid)
                       then re.reaction::text end) as my_reaction
            from feed.publications p
            join goals.goals g on g.id = p.goal_id
            join goals.reflections r on r.goal_id = g.id
            join identity.users u on u.id = p.author_id
            join profiles.profiles pr on pr.user_id = p.author_id
            left join feed.reactions re on re.publication_id = p.id
            where p.visibility = 'visible'
              and g.status = 'completed'
              and u.deleted_at is null
            """);
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("viewerId", viewerId);

    if (result != null) {
      sql.append(" and r.result = cast(:result as goals.reflection_result)");
      params.put("result", result);
    }

    if (cursor != null && !popular) {
      String operator = "oldest".equals(sort) ? ">" : "<";
      sql.append(" and (p.published_at ")
          .append(operator)
          .append(" :cursorPublishedAt or (p.published_at = :cursorPublishedAt and p.id ")
          .append(operator)
          .append(" :cursorId))");
      params.put(
          "cursorPublishedAt",
          OffsetDateTime.ofInstant(cursor.publishedAt(), java.time.ZoneOffset.UTC));
      params.put("cursorId", cursor.id());
    }

    sql.append(
        """
            group by p.id, p.published_at, u.id, pr.nickname, pr.avatar_id,
                     g.title, g.expected_result, r.fact_text, r.result, r.self_score
            """);

    if (cursor != null && popular) {
      sql.append(
          """
          having count(re.*) < :cursorPopularity
             or (count(re.*) = :cursorPopularity and p.published_at < :cursorPublishedAt)
             or (count(re.*) = :cursorPopularity and p.published_at = :cursorPublishedAt
                 and p.id < :cursorId)
          """);
      params.put("cursorPopularity", cursor.popularity());
      params.put(
          "cursorPublishedAt",
          OffsetDateTime.ofInstant(cursor.publishedAt(), java.time.ZoneOffset.UTC));
      params.put("cursorId", cursor.id());
    }

    if (popular) {
      sql.append(
          """
          order by count(re.*) desc, p.published_at desc, p.id desc
          """);
    } else if ("oldest".equals(sort)) {
      sql.append(
          """
          order by p.published_at asc, p.id asc
          """);
    } else {
      sql.append(
          """
          order by p.published_at desc, p.id desc
          """);
    }
    sql.append(" limit :limit");
    params.put("limit", limit);

    return db.sql(sql.toString())
        .params(params)
        .query(
            (rs, row) ->
                new FeedItem(
                    rs.getObject("publication_id", UUID.class),
                    new FeedAuthor(
                        rs.getObject("author_id", UUID.class),
                        rs.getString("nickname"),
                        rs.getString("avatar_id")),
                    toInstant(rs.getObject("published_at", OffsetDateTime.class)),
                    rs.getString("title"),
                    rs.getString("fact_text"),
                    rs.getString("expected_result"),
                    rs.getString("result"),
                    rs.getInt("self_score"),
                    new FeedReactions(rs.getLong("support_count"), rs.getLong("energy_count")),
                    rs.getLong("reactions_total"),
                    rs.getString("my_reaction")))
        .list();
  }

  private static Instant toInstant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
