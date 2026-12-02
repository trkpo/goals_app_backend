package ru.trkpo.goals.identity.service;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Physically removes accounts whose data was already deleted by {@code DELETE /api/v1/profiles/me}.
 * The soft-deleted row is kept for a day so idempotent retries can still replay the response
 * (NF_Data_1).
 */
@Component
class IdentityCleanup {

  private final JdbcClient db;

  IdentityCleanup(JdbcClient db) {
    this.db = db;
  }

  @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
  void deletePurgedAccounts() {
    db.sql(
            """
            with ready_accounts as (
                select id from identity.users
                where deleted_at is not null
                  and deleted_at <= clock_timestamp() - interval '24 hours'
                order by deleted_at limit 1000 for update skip locked
            ), removal_signals as (
                insert into feed.projection_deletions (publication_id, reason)
                select p.id, 'account_deleted'::feed.deletion_reason
                from feed.publications p
                join goals.goals g on g.id = p.goal_id
                where p.author_id in (select id from ready_accounts)
                   or g.user_id in (select id from ready_accounts)
            )
            delete from identity.users where id in (select id from ready_accounts)
            """)
        .update();
  }
}
