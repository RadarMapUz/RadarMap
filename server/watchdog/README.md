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
4. В `wrangler.toml` — сроки в `RENEWALS`: `{"what", "until": "ГГГГ-ММ-ДД"}`
   (последний оплаченный день) или `{"what", "monthly": 6}` (каждый месяц 6-го).
   Сейчас: VPS — каждое 6-е, домен radarmap.uz — до 21.07.2027 (whois).
5. `npx wrangler deploy`.

Проверка после выкладки: в Cloudflare → Workers → radarmap-watchdog → Logs
прогоны идут раз в минуту без ошибок.
