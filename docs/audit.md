# Журнал операций audit

Домен `audit` фиксирует операции создания, изменения и удаления (NF_Obs_1). Схема — `audit.events`
в миграции V5: записи только добавляются, `UPDATE` и `DELETE` блокирует триггер
`audit_events_append_only`. Контракт чтения — [`docs/API.md`](API.md), раздел `audit.events.list`.

## Что записывается

Событие пишется в той же транзакции, что и изменение данных: при откате события нет. Повтор запроса
с `Idempotency-Key`, который возвращает сохранённый ответ, тело операции не выполняет — дубликат
события не создаётся.

| Операция | Событие | `payload` |
|---|---|---|
| `POST /goals` | `goal` / `create` | `title`, `status` |
| `PATCH /goals/{id}` (непустое изменение) | `goal` / `update` | только изменённые поля: `title`, `goal_text`, `path_text`, `expected_result`, `planned_end_at` |
| `PATCH /goals/{id}/status` | `goal` / `update` | `status` |
| Публикация при завершении (`publish_to_feed: true`) | `post` / `create` | `goal_id` |
| `DELETE /goals/{id}` | `post` / `delete` по каждой публикации цели, затем `goal` / `delete` | `goal_id` у публикации; `{}` у цели |
| `POST /identity/auth/login` | `session` / `create` | `{}` |
| `POST /identity/auth/refresh` | `session` / `create` нового сеанса и `session` / `update` прежнего | `{}`; `replaced_by_id` |

`user_id` события — пользователь, выполнивший операцию. В `payload` не попадают пароли, коды
подтверждения и токены: передаются только перечисленные выше поля.

## Что не записывается

- Чтение (`GET`): журнал фиксирует только изменения.
- Операции без сущности в enum `audit.entity_type` (`goal`, `post`, `profile`, `session`):
  восстановление пароля, подтверждение e-mail, смена пароля. Для них нет типа объекта; решение
  о расширении enum — отдельное изменение схемы.
- Напоминания (`notifications`): домен ещё не реализован.

## Места подключения для разрабатываемых операций

Запись подключается по мере готовности обработчиков (задача #59). Точки подключения:

| Операция | Где подключать | Событие | Задача |
|---|---|---|---|
| Регистрация | `identity` — создание учётной записи и профиля | `profile` / `create` | #13, PR #61 |
| Удаление аккаунта | `profiles.me.delete` — каскадное удаление | `profile` / `delete` | #21, PR #62 |
| Редактирование профиля | `profiles.me.update` | `profile` / `update` | #18 |
| Скрытие / повторный показ публикации | `feed.publications.visibility.update` | `post` / `update` | домен feed |
| Удаление публикации | `feed.publications.delete` | `post` / `delete` | домен feed |
| Выход из аккаунта | `identity.auth.logout` (эндпоинт пока не описан в API.md) | `session` / `delete` | пробел контракта, см. `api/README.md` |

Записи журнала переживают удаление аккаунта: `audit.events.user_id` не имеет внешнего ключа на
`identity.users`, каскад его не затрагивает.

## Чтение

`GET /api/v1/audit/events` — внутренний API (#60): доступ по `X-Service-Token`, снаружи маршрут
закрыт на edge (#64). Фильтры `user_id`, `entity_type`, `from`, `to`; курсор по паре
`(occurred_at, id)`, порядок от новых событий к старым.
