# Внешний сторож RadarMap

Воркер Cloudflare раз в минуту проверяет сервер снаружи, как телефон:
`status.json` (свежий — значит пульт на сервере жив), корень тайлов, база
камер, `api/health`, маршрут OSRM. Пишет в Telegram:

- 🔴 — после двух неудачных минут подряд; лёг весь VPS — одним сообщением;
- 🔴 повтор раз в 2 часа, пока не починено;
- 🟢 — восстановлено, с длительностью;
- ⏰ — оплата и сроки из `RENEWALS`: за 14, 7, 3, 1 день, в день срока и
  каждый день после (только 09:00–21:00 по Ташкенту);
- 📋 — сводка по понедельникам в 10:00: доступность за неделю.

Логика — `logic.mjs`, проверка: `node --test server/watchdog/test_logic.mjs`.

## Выкладка (владелец, один раз)

Из папки `server/watchdog`:

1. `npx wrangler login` — вход в Cloudflare аккаунта radarmap.uz.
2. `npx wrangler kv namespace create STATE` — вписать выданный id в `wrangler.toml`.
3. `npx wrangler secret put TG_TOKEN` и `npx wrangler secret put TG_CHAT` —
   тот же бот и чат, что у `status.py` на сервере.
4. В `wrangler.toml` вписать сроки в `RENEWALS`, например
   `[{"what": "оплата VPS", "until": "2027-01-07"}, {"what": "домен radarmap.uz", "until": "2027-10-26"}]`
   (`until` — последний оплаченный день).
5. `npx wrangler deploy`.

Проверка после выкладки: в Cloudflare → Workers → radarmap-watchdog → Logs
прогоны идут раз в минуту без ошибок.
