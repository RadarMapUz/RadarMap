// Внешний сторож RadarMap: что проверять и когда будить владельца.
// Чистая логика без сети и хранилища — её гоняют тесты (test_logic.mjs).

export const MINUTE = 60_000;
export const HOUR = 60 * MINUTE;
export const DAY = 24 * HOUR;

// Тревога — после стольких неудачных проверок подряд (раз в минуту).
export const FAILS_TO_ALERT = 2;
// Пока не починено, красное повторяется так часто.
export const REPEAT_EVERY = 2 * HOUR;
// status.json старше этого — пульт на сервере перестал запускаться.
export const STATUS_MAX_AGE = 15 * MINUTE;
// Напоминания об оплате — за столько дней, и каждый день после срока.
export const REMIND_DAYS = [14, 7, 3, 1, 0];
// Напоминания и сводка — днём по Ташкенту (UTC+5): 09:00–21:00.
export const QUIET_UTC = { from: 4, to: 16 };
// Сводка за неделю — по понедельникам в 10:00 по Ташкенту.
export const WEEKLY = { weekday: 1, hourUtc: 5 };
const INCIDENTS_KEEP = 8 * DAY;

export const PROBES = [
  {
    id: "status", title: "Пульт сервера", path: "/radarmap/status.json",
    meaning: "проверки на самом сервере не идут — о сбоях базы, лимитов и тайлов никто не узнает",
    check: (body, now) => {
      const at = Number(JSON.parse(body).at) * 1000;
      if (!Number.isFinite(at)) return "нет поля at";
      const age = now - at;
      return age > STATUS_MAX_AGE ? `не обновлялся ${minutes(age)} — остановился cron или status.py` : null;
    },
  },
  {
    id: "tiles", title: "Тайлы карты", path: "/radarmap/tiles_root.json",
    meaning: "у новых участков карты нет дорог",
    check: (body) => (JSON.parse(body).sig ? null : "нет подписи"),
  },
  {
    id: "db", title: "База камер", path: "/radarmap/version.json",
    meaning: "обновления базы камер не доходят (предупреждения работают по базе на телефоне)",
    check: (body) => (JSON.parse(body).sig ? null : "нет подписи"),
  },
  {
    id: "api", title: "API", path: "/radarmap/api/health",
    meaning: "не уходят отметки «Радар!», пробки, отзывы и сводки",
    check: (body) => (body.includes('"ok"') ? null : "ответ без ok"),
  },
  {
    id: "osrm", title: "Маршруты", path: "/radarmap/osrm/route/v1/driving/69.24,41.31;69.28,41.33?overview=false",
    meaning: "маршрут строится только через Apple, внутри страны его почти нет",
    check: (body) => (body.includes('"code":"Ok"') ? null : "маршрут не построен"),
    timeout: 15_000,
  },
];

// Ответ проверки → null (всё хорошо) или причина словами.
export function evaluate(probe, outcome, now) {
  if (outcome.error) return outcome.error;
  const status = outcome.status;
  if (status >= 520 && status <= 527) return `код ${status} — Cloudflare не достучался до сервера`;
  if (status !== 200) return `код ${status}`;
  try {
    return probe.check(outcome.body, now);
  } catch {
    return "ответ не разобрался";
  }
}

export function minutes(ms) {
  const total = Math.max(1, Math.round(ms / MINUTE));
  const h = Math.floor(total / 60);
  const m = total % 60;
  return h ? `${h} ч ${m} мин` : `${m} мин`;
}

const ORIGIN = /Cloudflare не достучался/;

// Новое состояние и сообщения по результатам одного прогона.
// results: {id: причина или null}. state: то, что лежит в KV.
export function decide(state, results, now) {
  const next = structuredClone(state ?? {});
  next.checks ??= {};
  next.incidents ??= [];
  const down = [], still = [], back = [];
  for (const probe of PROBES) {
    const reason = results[probe.id];
    const was = next.checks[probe.id] ?? { fails: 0 };
    if (reason) {
      if (was.alerted) {
        if (now - was.repeated >= REPEAT_EVERY) {
          still.push({ probe, reason, since: was.since });
          next.checks[probe.id] = { ...was, reason, repeated: now };
        }
        continue;
      }
      const fails = was.fails + 1;
      const since = was.since ?? now;
      if (fails >= FAILS_TO_ALERT) {
        down.push({ probe, reason });
        next.checks[probe.id] = { fails, since, alerted: true, repeated: now, reason };
      } else {
        next.checks[probe.id] = { fails, since, reason };
      }
    } else if (was.fails || was.alerted) {
      if (was.alerted) {
        back.push({ probe, since: was.since });
        next.incidents.push({ id: probe.id, start: was.since, end: now });
      }
      delete next.checks[probe.id];
    }
  }
  next.incidents = next.incidents.filter((i) => now - i.end < INCIDENTS_KEEP);
  if (!Object.keys(next.checks).length) delete next.checks;
  if (!next.incidents.length) delete next.incidents;
  const messages = [];
  if (down.length) messages.push(downMessage("🔴 RadarMap: не работает", down, now));
  if (still.length) messages.push(downMessage("🔴 RadarMap: всё ещё не работает", still, now));
  if (back.length) {
    messages.push("🟢 RadarMap: восстановлено\n" +
      back.map(({ probe, since }) => `• ${probe.title} — не работало ${minutes(now - since)}`).join("\n"));
  }
  return { state: next, messages };
}

function downMessage(head, items, now) {
  // Все проверки разом с ответом Cloudflare «не достучался» — лежит сам VPS.
  if (items.length === PROBES.length && items.every((i) => ORIGIN.test(i.reason))) {
    const since = items[0].since ? ` (${minutes(now - items[0].since)})` : "";
    return `${head}${since}\nСервер (VPS) не отвечает: ${items[0].reason}.\n` +
      "Карта без наших дорог, нет маршрутов, пробок и обновлений базы. " +
      "Предупреждения о камерах работают. Проверь VPS и оплату у хостера.";
  }
  return head + "\n" + items.map(({ probe, reason, since }) =>
    `• ${probe.title}: ${reason}${since ? ` (${minutes(now - since)})` : ""} — ${probe.meaning}`).join("\n");
}

const tashkentDay = (ms) => Math.floor((ms + 5 * HOUR) / DAY);

export function inDaytime(now) {
  const hour = new Date(now).getUTCHours();
  return hour >= QUIET_UTC.from && hour < QUIET_UTC.to;
}

// Ближайшее число месяца `day` по Ташкенту, сегодня включительно: "ГГГГ-ММ-ДД".
export function nextMonthly(day, now) {
  const local = new Date(now + 5 * HOUR);
  let year = local.getUTCFullYear(), month = local.getUTCMonth();
  if (local.getUTCDate() > day) month += 1;
  const date = new Date(Date.UTC(year, month, day));
  return date.toISOString().slice(0, 10);
}

// renewals: [{what, until: "ГГГГ-ММ-ДД"}] или [{what, monthly: число}] — оплата
// каждый месяц в этот день (VPS). У ежемесячной нет «просрочено»: оплачена ли
// она, сторож не знает, а выключенный сервер он и так увидит.
export function reminders(state, renewals, now) {
  const next = structuredClone(state ?? {});
  next.reminded ??= {};
  const messages = [];
  const done = () => {
    if (!Object.keys(next.reminded).length) delete next.reminded;
    return { state: next, messages };
  };
  if (!inDaytime(now)) return done();
  for (const entry of renewals ?? []) {
    const what = entry.what;
    const until = entry.monthly ? nextMonthly(entry.monthly, now) : entry.until;
    const last = Date.parse(`${until}T00:00:00+05:00`);
    if (!Number.isFinite(last)) continue;
    // Дни по календарю Ташкента: «до 15.12» — 15-го ещё работает, 16-го просрочено.
    const days = tashkentDay(last) - tashkentDay(now);
    const step = days < 0 ? `просрочено:${new Date(now).toISOString().slice(0, 10)}`
      : REMIND_DAYS.find((d) => days <= d && days > (REMIND_DAYS[REMIND_DAYS.indexOf(d) + 1] ?? -1));
    if (step === undefined) continue;
    const key = `${what}|${until}`;
    if (next.reminded[key] === String(step)) continue;
    next.reminded[key] = String(step);
    const date = until.split("-").reverse().join(".");
    messages.push(days < 0 ? `⏰ Просрочено: ${what} (${date}). Сервер могут выключить.`
      : days === 0 ? `⏰ Сегодня кончается: ${what} (${date}).`
      : `⏰ Через ${days} дн. кончается: ${what} (${date}).`);
  }
  return done();
}

// Сводка за неделю: доступность по объединению сбоев. Без неё молчащий сторож
// неотличим от мёртвого.
export function weekly(state, now) {
  const next = structuredClone(state ?? {});
  const date = new Date(now);
  const today = date.toISOString().slice(0, 10);
  if (date.getUTCDay() !== WEEKLY.weekday || date.getUTCHours() !== WEEKLY.hourUtc || next.weekly === today) {
    return { state: next, messages: [] };
  }
  next.weekly = today;
  const from = now - 7 * DAY;
  const spans = (next.incidents ?? []).filter((i) => i.end > from)
    .map((i) => [Math.max(i.start, from), i.end]).sort((a, b) => a[0] - b[0]);
  let down = 0, longest = 0, end = -Infinity;
  for (const [s, e] of spans) {
    const start = Math.max(s, end);
    if (e > start) down += e - start;
    end = Math.max(end, e);
    longest = Math.max(longest, e - s);
  }
  const uptime = (100 * (1 - down / (7 * DAY))).toFixed(2).replace(".", ",");
  const tail = spans.length ? `, сбоев ${spans.length}, самый долгий ${minutes(longest)}` : ", сбоев не было";
  return { state: next, messages: [`📋 RadarMap за неделю: доступность ${uptime} %${tail}. Сторож работает.`] };
}
