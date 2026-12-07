// Воркер Cloudflare: раз в минуту проверяет RadarMap снаружи и пишет в Telegram.
// Логика — logic.mjs; здесь только сеть, KV и отправка.
import { PROBES, decide, evaluate, reminders, weekly } from "./logic.mjs";

const STATE_KEY = "state";

const canonical = (value) => JSON.stringify(value, (_key, item) =>
  item && typeof item === "object" && !Array.isArray(item)
    ? Object.fromEntries(Object.entries(item).sort(([a], [b]) => (a < b ? -1 : 1))) : item);

async function probe(base, item, now) {
  // Метка мимо кэша — только файлам: OSRM на лишний параметр отвечает 400.
  const url = `${base}${item.path}${item.path.includes("?") ? "" : `?wd=${now}`}`;
  try {
    const response = await fetch(url, {
      headers: { "Cache-Control": "no-cache", "User-Agent": "RadarMap-watchdog" },
      signal: AbortSignal.timeout(item.timeout ?? 10_000),
      cf: { cacheTtl: 0 },
    });
    return { status: response.status, body: await response.text() };
  } catch (error) {
    return { error: error?.name === "TimeoutError" ? "нет ответа (таймаут)" : `нет связи: ${error?.message ?? error}` };
  }
}

async function send(env, text) {
  const response = await fetch(`https://api.telegram.org/bot${env.TG_TOKEN}/sendMessage`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ chat_id: env.TG_CHAT, text, disable_web_page_preview: true }),
  });
  if (!response.ok) throw new Error(`Telegram ответил ${response.status}`);
}

export async function run(env, now = Date.now()) {
  const base = (env.BASE ?? "https://radarmap.uz").replace(/\/$/, "");
  const outcomes = await Promise.all(PROBES.map((item) => probe(base, item, now)));
  const results = Object.fromEntries(PROBES.map((item, i) => [item.id, evaluate(item, outcomes[i], now)]));

  const raw = await env.STATE.get(STATE_KEY);
  const before = raw ? JSON.parse(raw) : {};
  let renewals = [];
  try {
    renewals = JSON.parse(env.RENEWALS ?? "[]");
  } catch {
    console.error("RENEWALS не JSON — напоминания выключены");
  }
  let { state, messages } = decide(before, results, now);
  const reminded = reminders(state, renewals, now);
  const summary = weekly(reminded.state, now);
  state = summary.state;
  messages = [...messages, ...reminded.messages, ...summary.messages];
  // Первый прогон после выкладки — проверка, что сообщения доходят.
  if (!state.started) {
    state.started = new Date(now).toISOString();
    messages.unshift("🟢 Сторож RadarMap запущен: проверяю сервер снаружи раз в минуту.");
  }

  // Состояние пишется только после отправки: не ушло сообщение — следующий
  // прогон решит заново и отправит. И только при изменении: у бесплатного KV
  // тысяча записей в сутки, а прогонов 1440.
  for (const text of messages) await send(env, text);
  if (canonical(state) !== canonical(before)) await env.STATE.put(STATE_KEY, JSON.stringify(state));
  return { results, messages };
}

export default {
  async scheduled(_controller, env, ctx) {
    ctx.waitUntil(run(env).catch((error) => console.error("сторож упал:", error)));
  },
  async fetch() {
    return new Response("Not found", { status: 404 });
  },
};
