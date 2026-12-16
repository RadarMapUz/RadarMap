// node --test server/watchdog/
import { test } from "node:test";
import assert from "node:assert/strict";
import {
  DAY, FAILS_TO_ALERT, HOUR, MINUTE, PROBES, REPEAT_EVERY, STATUS_MAX_AGE,
  decide, evaluate, html, minutes, nextMonthly, plural, reminders, weekly,
} from "./logic.mjs";
import { run } from "./worker.mjs";

const NOW = Date.parse("2026-12-08T06:00:00Z");      // вторник, 11:00 по Ташкенту
const all = (reason) => Object.fromEntries(PROBES.map((p) => [p.id, reason]));
const probe = (id) => PROBES.find((p) => p.id === id);

function runs(results, count, state = {}, start = NOW) {
  const messages = [];
  for (let i = 0; i < count; i++) {
    const out = decide(state, results, start + i * MINUTE);
    state = out.state;
    messages.push(...out.messages);
  }
  return { state, messages };
}

test("одна неудача — не тревога, две подряд — тревога", () => {
  const bad = { ...all(null), api: "код 500" };
  assert.deepEqual(runs(bad, FAILS_TO_ALERT - 1).messages, []);
  const { messages } = runs(bad, FAILS_TO_ALERT);
  assert.equal(messages.length, 1);
  assert.match(messages[0], /^🔴 <b>RadarMap: сбой<\/b>\nС 11:00 \(1 мин\)\.\n\n• <b>API<\/b> — код 500\n   Водители: не уходят отметки/);
});

test("одиночный сбой между удачами не будит и не копится", () => {
  let { state } = runs({ ...all(null), api: "таймаут" }, 1);
  ({ state } = runs(all(null), 1, state, NOW + MINUTE));
  assert.equal(state.checks, undefined);
  assert.deepEqual(runs({ ...all(null), api: "таймаут" }, 1, state, NOW + 2 * MINUTE).messages, []);
});

test("лёг весь VPS — одно сообщение про сервер, не пять строк", () => {
  const { messages } = runs(all("код 522 — Cloudflare не достучался до сервера"), FAILS_TO_ALERT);
  assert.match(messages[0], /\nС 11:00 \(1 мин\)\./, "с первой неудачной минуты, а не с минуты тревоги");
  assert.equal(messages.length, 1);
  assert.match(messages[0], /^🔴 <b>Сервер RadarMap недоступен<\/b>\nС 11:00 \(1 мин\)\. Код 522 — Cloudflare/);
  assert.match(messages[0], /<b>Что сделать:<\/b> проверить VPS и оплату/);
  assert.match(messages[0], /<b>Работает:<\/b> предупреждения о камерах/);
});

test("пока лежит — тишина до повтора, повтор раз в два часа", () => {
  const bad = { ...all(null), osrm: "маршрут не построен" };
  let { state } = runs(bad, FAILS_TO_ALERT);
  const before = JSON.stringify(state);
  const quiet = runs(bad, 30, state, NOW + FAILS_TO_ALERT * MINUTE);
  assert.deepEqual(quiet.messages, []);
  assert.equal(JSON.stringify(quiet.state), before, "без событий состояние не меняется — KV не пишется");
  const repeat = decide(state, bad, NOW + (FAILS_TO_ALERT - 1) * MINUTE + REPEAT_EVERY);
  assert.equal(repeat.messages.length, 1);
  assert.match(repeat.messages[0], /всё ещё не работает<\/b>\nС \d\d:\d\d \(2 ч \d+ мин\)\.[\s\S]*<b>Маршруты<\/b>/);
});

test("восстановление — с длительностью и в журнал сбоев", () => {
  const bad = { ...all(null), tiles: "код 404" };
  let { state } = runs(bad, 5);
  const out = decide(state, all(null), NOW + 47 * MINUTE);
  assert.match(out.messages[0], /^✅ <b>RadarMap: снова работает<\/b>\n• <b>Карта<\/b> — не работало 47 мин, 11:00–11:47$/);
  assert.equal(out.state.checks, undefined);
  assert.equal(out.state.incidents.length, 1);
});

test("несвежий status.json — пульт на сервере остановился", () => {
  const body = JSON.stringify({ at: (NOW - STATUS_MAX_AGE - MINUTE) / 1000 });
  assert.match(evaluate(probe("status"), { status: 200, body }, NOW), /не запускались 16 мин/);
  const fresh = JSON.stringify({ at: (NOW - MINUTE) / 1000 });
  assert.equal(evaluate(probe("status"), { status: 200, body: fresh }, NOW), null);
});

test("склонение и экранирование", () => {
  assert.equal(plural(1, "день", "дня", "дней"), "день");
  assert.equal(plural(3, "день", "дня", "дней"), "дня");
  assert.equal(plural(11, "день", "дня", "дней"), "дней");
  assert.equal(plural(21, "день", "дня", "дней"), "день");
  assert.equal(html("<b>&"), "&lt;b&gt;&amp;");
  const { messages } = runs({ ...all(null), api: "ответ <script>" }, FAILS_TO_ALERT);
  assert.match(messages[0], /ответ &lt;script&gt;/);
});

test("ответы разбираются без исключений", () => {
  assert.match(evaluate(probe("db"), { status: 521, body: "" }, NOW), /Cloudflare не достучался/);
  assert.equal(evaluate(probe("db"), { status: 200, body: "<html>" }, NOW), "ответ не разобрался");
  assert.equal(evaluate(probe("db"), { status: 200, body: '{"version":3}' }, NOW), "нет подписи");
  assert.equal(evaluate(probe("api"), { error: "нет ответа (таймаут)" }, NOW), "нет ответа (таймаут)");
  assert.equal(minutes(125 * MINUTE), "2 ч 5 мин");
});

test("напоминание об оплате — по разу на рубеж, только днём", () => {
  const renewals = [{ what: "оплата VPS", until: "2026-12-15" }];
  let out = reminders({}, renewals, NOW);
  assert.equal(out.messages[0], "💳 <b>Оплата VPS</b> — через 7 дней, 15.12.2026");
  assert.deepEqual(reminders(out.state, renewals, NOW + HOUR).messages, [], "тот же рубеж второй раз не шлётся");
  const night = Date.parse("2026-12-12T20:00:00Z");
  assert.deepEqual(reminders(out.state, renewals, night).messages, [], "ночью не будит");
  out = reminders(out.state, renewals, Date.parse("2026-12-12T06:00:00Z"));
  assert.match(out.messages[0], /через 3 дня/);
  out = reminders(out.state, renewals, Date.parse("2026-12-15T06:00:00Z"));
  assert.match(out.messages[0], /сегодня последний день/);
  out = reminders(out.state, renewals, Date.parse("2026-12-16T06:00:00Z"));
  assert.match(out.messages[0], /срок прошёл 15\.12\.2026/);
  assert.deepEqual(reminders(out.state, renewals, Date.parse("2026-12-16T07:00:00Z")).messages, []);
  assert.match(reminders(out.state, renewals, Date.parse("2026-12-17T06:00:00Z")).messages[0], /срок прошёл/, "просрочку — каждый день");
});

test("оплата каждый месяц 6-го — ближайшее 6-е, напоминания по рубежам", () => {
  assert.equal(nextMonthly(6, NOW), "2027-01-06");
  assert.equal(nextMonthly(6, Date.parse("2027-01-06T06:00:00Z")), "2027-01-06");
  assert.equal(nextMonthly(6, Date.parse("2027-01-05T20:00:00Z")), "2027-01-06", "по Ташкенту уже 6-е");
  const vps = [{ what: "оплата VPS", monthly: 6 }];
  assert.deepEqual(reminders({}, vps, NOW).messages, [], "за месяц — рано");
  let out = reminders({}, vps, Date.parse("2026-12-30T06:00:00Z"));
  assert.equal(out.messages[0], "💳 <b>Оплата VPS</b> — через 7 дней, 06.01.2027");
  out = reminders(out.state, vps, Date.parse("2027-01-06T06:00:00Z"));
  assert.match(out.messages[0], /сегодня последний день/);
  out = reminders(out.state, vps, Date.parse("2027-01-07T06:00:00Z"));
  assert.deepEqual(out.messages, [], "после 6-го — следующий месяц, без «просрочено»");
  assert.match(reminders(out.state, vps, Date.parse("2027-01-23T06:00:00Z")).messages[0], /через 14 дней/);
});

test("сводка за неделю — по понедельникам, раз, с доступностью", () => {
  const monday = Date.parse("2026-12-14T05:00:00Z");
  const state = { incidents: [{ id: "api", start: monday - 2 * DAY, end: monday - 2 * DAY + HOUR },
                              { id: "osrm", start: monday - 2 * DAY + 30 * MINUTE, end: monday - 2 * DAY + 90 * MINUTE }] };
  const out = weekly(state, monday);
  assert.equal(out.messages[0], "📊 <b>RadarMap за неделю</b> (07.12–13.12)\nДоступность 99,11 %. Сбоев: 2, самый долгий — 1 ч 0 мин.\nСторож работает.");
  assert.deepEqual(weekly(out.state, monday + MINUTE).messages, []);
  assert.deepEqual(weekly({}, NOW).messages, [], "не понедельник");
  assert.match(weekly({}, monday).messages[0], /Сбоев не было\./);
});

test("воркер: шлёт и пишет состояние только при событии", async () => {
  const sent = [];
  let puts = 0, stored = null;
  const env = {
    TG_TOKEN: "t", TG_CHAT: "c", RENEWALS: "[]",
    STATE: { get: async () => stored, put: async (_k, v) => { puts++; stored = v; } },
  };
  let down = false;
  globalThis.fetch = async (url, init) => {
    if (String(url).startsWith("https://api.telegram.org/")) {
      sent.push(JSON.parse(init.body).text);
      return new Response("{}");
    }
    if (down) return new Response("", { status: 522 });
    const path = new URL(url).pathname;
    const body = path.endsWith("status.json") ? JSON.stringify({ at: Date.now() / 1000 })
      : path.endsWith("health") ? '{"ok": true}'
      : path.includes("/osrm/") ? '{"code":"Ok"}' : '{"sig":"x"}';
    return new Response(body);
  };
  await run(env, Date.now());
  assert.match(sent.shift(), /Сторож RadarMap запущен/, "первый прогон — проверка доставки");
  const first = puts;
  await run(env, Date.now());
  assert.equal(puts, first, "всё зелёное — KV не трогается");
  assert.equal(sent.length, 0);
  down = true;
  await run(env, Date.now());
  await run(env, Date.now() + MINUTE);
  assert.equal(sent.length, 1);
  assert.match(sent[0], /Сервер RadarMap недоступен/);
  const writes = puts;
  await run(env, Date.now() + 2 * MINUTE);
  assert.equal(puts, writes, "лежит дальше — без записей");
  down = false;
  await run(env, Date.now() + 10 * MINUTE);
  assert.match(sent[1], /✅ <b>Сервер RadarMap снова работает<\/b>/);
});
