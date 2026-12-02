-- Напоминания включены по умолчанию (F_Rem_2): создаём строки для целей,
-- у которых их ещё нет. Срок рассчитывается от даты создания цели (F_Rem_1)
-- и только для активных целей; черновики получат срок при активации (F_Rem_7).
insert into notifications.reminders
    (goal_id, user_id, enabled, remind_after_days, scheduled_at)
select
    g.id,
    g.user_id,
    true,
    null,
    case
        when g.status = 'active'
            then g.created_at + (coalesce(s.default_remind_after_days, 1) * interval '1 day')
        else null
    end
from goals.goals g
left join notifications.settings s on s.user_id = g.user_id
where g.status in ('draft', 'active')
  and not exists (
      select 1 from notifications.reminders r where r.goal_id = g.id
  );
