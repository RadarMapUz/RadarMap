// Карточка вида камеры — одна на страницу «Камеры» (moderate.js) и конструктор
// (editor_gl.js): сектор объектива, «снимает одну сторону / обе», «что
// фиксирует», зона вдоль бордюра, часы, подсказки. Раньше обе страницы
// собирали карточку каждая по-своему; вид камеры — слишком много правил, чтобы
// держать их в двух копиях.
//
//   const form = RMCamForm.mount({ map, base, draft, get, post, redraw, onLimit, editorUrl });
//   form.nodes     — что положить в карточку;
//   form.payload() — covers, dir, checks, zone, hours для сохранения;
//   form.problem() — почему сохранять пока нельзя (или null);
//   form.refresh() — перечитать подсказки (сменили тип или лимит);
//   form.destroy() — убрать с карты зону и точки.
//
// draft: { point:[lng,lat], type, dir, bearing, axis, covers, lensSet, limit,
//          checks:[], zone:[[lat,lon]…]|null, hours:{from,to,days}|null }.
// dir числовой всегда: у «обеих сторон» направление объектива хранится тоже,
// lensSet говорит, отметил ли его человек или это пока догадка по оси дороги.
(function () {
  'use strict';

  const CHECKS = [
    ['speed', 'Радар скорости', 'лимит, сирена, проезд в итогах'],
    ['red', 'Камера на светофоре', 'красный, стоп-линия'],
    ['bus', 'Автобусная полоса', 'заезд на полосу «А»'],
    ['stop', 'Остановка запрещена', 'стоянка у бордюра'],
    ['oncoming', 'Разметка и встречная', 'сплошная, выезд на встречную'],
    ['belt', 'Ремень и телефон', 'в салоне'],
  ];
  const SHORT = { speed: 'скорость', red: 'красный', bus: 'автобусная полоса', stop: 'остановка',
                  oncoming: 'разметка', belt: 'ремень' };
  const ZONE_CHECKS = ['bus', 'stop'];
  const DAYS = [[1, 'Пн'], [2, 'Вт'], [3, 'Ср'], [4, 'Чт'], [5, 'Пт'], [6, 'Сб'], [7, 'Вс']];
  const COMPASS = ['север', 'северо-восток', 'восток', 'юго-восток', 'юг', 'юго-запад', 'запад', 'северо-запад'];
  const M_LAT = 111320;
  const ZONE_DEFAULT_METERS = 25;
  const ZONE_MAX_POINTS = 20;

  function compass(deg) { return COMPASS[Math.round((((deg % 360) + 360) % 360) / 45) % 8]; }
  function facingOf(dir) { return (dir + 180) % 360; }

  // Какие секторы рисовать у черновика: {facing, scale, pale}. Объектив — всегда;
  // «обе стороны» добавляют бледный сектор «в спину». Направление не отмечено —
  // две одинаковые бледные половинки по оси, как раньше: честно «не знаем».
  function coneSpecs(d) {
    if (!d) { return []; }
    if (d.lensSet) {
      const out = [{ facing: facingOf(d.dir), scale: 1, pale: false }];
      if (d.covers === 'both') { out.push({ facing: d.dir % 360, scale: 0.7, pale: true }); }
      return out;
    }
    return [{ facing: d.bearing, scale: 0.7, pale: true }, { facing: (d.bearing + 180) % 360, scale: 0.7, pale: true }];
  }

  // Сектор базы или чужой правки (id, dir, covers) — те же две картинки.
  function coneSpecsOf(dir, covers) {
    if (dir === null || dir === undefined) { return []; }
    const out = [{ facing: facingOf(dir), scale: 1, pale: false }];
    if (covers === 'both') { out.push({ facing: dir % 360, scale: 0.7, pale: true }); }
    return out;
  }

  function sideWords(dir) {
    return 'Смотрит на ' + compass(facingOf(dir)) + ' — снимает машины, которые едут на ' + compass(dir) + '.';
  }

  function words(checks) {
    return (checks || []).map(function (c) { return SHORT[c] || c; }).join(' + ');
  }

  // --- Геометрия зоны в метрах вокруг точки камеры --------------------------

  function makeFrame(origin) {
    const k = Math.cos(origin[1] * Math.PI / 180);
    return {
      xy: function (p) { return [(p[0] - origin[0]) * M_LAT * k, (p[1] - origin[1]) * M_LAT]; },
      ll: function (q) { return [origin[0] + q[0] / (M_LAT * k), origin[1] + q[1] / M_LAT]; },
    };
  }

  function polyline(frame, points) {
    const xys = points.map(frame.xy);
    const cum = [0];
    for (let i = 1; i < xys.length; i += 1) {
      cum.push(cum[i - 1] + Math.hypot(xys[i][0] - xys[i - 1][0], xys[i][1] - xys[i - 1][1]));
    }
    return { xys: xys, cum: cum, length: cum[cum.length - 1] };
  }

  // Ближайшая точка ломаной: s — расстояние вдоль, lateral — со знаком (плюс — слева от хода).
  function project(poly, q) {
    let best = null;
    for (let i = 1; i < poly.xys.length; i += 1) {
      const a = poly.xys[i - 1], b = poly.xys[i];
      const dx = b[0] - a[0], dy = b[1] - a[1];
      const len2 = dx * dx + dy * dy;
      const t = len2 ? Math.max(0, Math.min(1, ((q[0] - a[0]) * dx + (q[1] - a[1]) * dy) / len2)) : 0;
      const foot = [a[0] + dx * t, a[1] + dy * t];
      const dist = Math.hypot(q[0] - foot[0], q[1] - foot[1]);
      if (!best || dist < best.dist) {
        const len = Math.sqrt(len2) || 1;
        const side = ((q[0] - foot[0]) * (-dy) + (q[1] - foot[1]) * dx) / len;
        best = { dist: dist, s: poly.cum[i - 1] + t * Math.sqrt(len2), lateral: side };
      }
    }
    return best;
  }

  function pointAt(poly, s) {
    const clamped = Math.max(0, Math.min(poly.length, s));
    for (let i = 1; i < poly.xys.length; i += 1) {
      if (clamped <= poly.cum[i] || i === poly.xys.length - 1) {
        const a = poly.xys[i - 1], b = poly.xys[i];
        const seg = poly.cum[i] - poly.cum[i - 1] || 1;
        const t = (clamped - poly.cum[i - 1]) / seg;
        const dx = (b[0] - a[0]) / seg, dy = (b[1] - a[1]) / seg;
        return { p: [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t], t: [dx, dy] };
      }
    }
    return { p: poly.xys[0], t: [0, 1] };
  }

  function headingOf(t) { return (Math.atan2(t[0], t[1]) * 180 / Math.PI + 360) % 360; }
  function angleApart(a, b) { return Math.abs(((a - b + 540) % 360) - 180); }

  // Точки кромки между sA и sB: по вершинам ломаной, сдвинутые на полширины
  // полотна в сторону бордюра; не больше ZONE_MAX_POINTS.
  function curbPoints(poly, sA, sB, offset, polySide) {
    const forward = sB >= sA;
    const lo = Math.min(sA, sB), hi = Math.max(sA, sB);
    const stops = [sA];
    poly.cum.forEach(function (c) { if (c > lo + 1 && c < hi - 1) { stops.push(c); } });
    stops.push(sB);
    stops.sort(function (x, y) { return forward ? x - y : y - x; });
    let picked = stops;
    if (stops.length > ZONE_MAX_POINTS) {
      picked = [];
      for (let i = 0; i < ZONE_MAX_POINTS; i += 1) { picked.push(stops[Math.round(i * (stops.length - 1) / (ZONE_MAX_POINTS - 1))]); }
    }
    return picked.map(function (s) {
      const at = pointAt(poly, s);
      const nx = -at.t[1] * polySide, ny = at.t[0] * polySide;
      return [at.p[0] + nx * offset, at.p[1] + ny * offset];
    });
  }

  function lengthOf(zone) {
    let total = 0;
    for (let i = 1; i < zone.length; i += 1) {
      const k = Math.cos((zone[i][0] + zone[i - 1][0]) / 2 * Math.PI / 180);
      total += Math.hypot((zone[i][0] - zone[i - 1][0]) * M_LAT, (zone[i][1] - zone[i - 1][1]) * M_LAT * k);
    }
    return total;
  }

  function injectStyle() {
    if (document.getElementById('rm-camform-style')) { return; }
    const style = document.createElement('style');
    style.id = 'rm-camform-style';
    style.textContent =
      '.cf-checks{display:flex;flex-direction:column;gap:5px}' +
      '.cf-check{display:flex;gap:8px;align-items:flex-start;padding:6px 8px;border:1px solid var(--stroke,#d5d9df);' +
      'border-radius:8px;cursor:pointer;font-size:13px;line-height:1.3}' +
      '.cf-check input{margin:2px 0 0;flex:none}' +
      '.cf-check b{display:block;font-weight:600}.cf-check span{display:block;font-size:11px;color:var(--text-2,#5b616b)}' +
      '.cf-check.on{border-color:var(--accent,#0b62d0);background:var(--accent-soft,#e8f0fe)}' +
      '.cf-chips{display:flex;gap:6px;flex-wrap:wrap;margin:6px 0 0;align-items:center}' +
      '.cf-chip{margin:0;padding:3px 9px;min-height:26px;border-radius:999px;border:1px dashed var(--accent,#0b62d0);' +
      'background:transparent;color:var(--accent,#0b62d0);font-size:12px;font-weight:600;cursor:pointer}' +
      '.cf-chip.done{border-style:solid;opacity:.55;cursor:default}' +
      '.cf-note{font-size:12px;color:var(--text-2,#5b616b);margin:4px 0}' +
      '.cf-warn{font-size:12px;color:#8a5a00;background:#fff4d6;border-radius:8px;padding:7px 9px;margin:6px 0}' +
      '.cf-ok{font-size:12px;color:#177a41;margin:4px 0}' +
      '.cf-days{display:flex;gap:4px;flex-wrap:wrap;margin:4px 0}' +
      '.cf-day{margin:0;min-width:34px;padding:3px 6px;min-height:28px}' +
      '.cf-day.on{border-color:var(--accent,#0b62d0);background:var(--accent-soft,#e8f0fe);color:var(--accent,#0b62d0)}' +
      '.cf-time{display:flex;gap:8px;align-items:center;margin:4px 0}.cf-time input{width:auto}' +
      '.cf-zonept{width:26px;height:26px;border-radius:50%;background:#ffb020;color:#1a1a1a;font-weight:800;font-size:13px;' +
      'border:2px solid #fff;display:flex;align-items:center;justify-content:center;box-shadow:0 2px 8px rgba(0,0,0,.35);cursor:grab}';
    document.head.appendChild(style);
  }

  function h(tag, text, cls) {
    const n = document.createElement(tag);
    if (text) { n.textContent = text; }
    if (cls) { n.className = cls; }
    if (tag === 'button') { n.type = 'button'; }
    return n;
  }

  function mount(ctx) {
    injectStyle();
    const d = ctx.draft;
    const nodes = [];
    const mapOk = !!(ctx.map && window.maplibregl);
    let destroyed = false;
    const state = { suggest: null, lane: null, laneAck: false, zoneRoad: null, markers: [], right: true };
    if (!d.checks) { d.checks = []; }
    if (d.covers !== 'own' && d.covers !== 'both') { d.covers = d.lensSet ? 'own' : 'both'; }
    if (d.dir === null || d.dir === undefined) { d.dir = Math.round(d.bearing || 0) % 360; }

    // --- Объектив и стороны ---------------------------------------------------
    nodes.push(h('div', 'Куда смотрит объектив', 'fieldcap'));
    const facingLine = h('div', '', 'facing');
    const flip = h('button', '⇄ Развернуть (R)', 'ghost');
    const guessRow = h('div', '', 'cf-note');
    const lensNote = h('div', 'Синий сектор на карте — куда смотрит камера. Тяните ↻ на его конце, чтобы повернуть, или нажмите R.', 'cf-note');
    d.onTurn = function () {
      facingLine.textContent = d.lensSet ? sideWords(d.dir) : '';
      guessRow.hidden = d.lensSet;
      if (!d.lensSet) { guessRow.textContent = 'Направление не отмечено: сектор на карте — догадка по оси дороги. Поверните его или '; guessRow.appendChild(setLens); }
      updateZoneHint();
    };
    const setLens = h('button', 'отметьте по оси', 'ghost');
    setLens.style.margin = '0 0 0 4px';
    setLens.addEventListener('click', function () { d.lensSet = true; ctx.redraw(); d.onTurn(); });
    flip.addEventListener('click', function () {
      d.dir = (d.dir + 180) % 360;
      d.bearing = d.dir;
      d.lensSet = true;
      ctx.redraw();
      d.onTurn();
    });
    nodes.push(facingLine, guessRow, flip, lensNote);

    nodes.push(h('div', 'Снимает', 'fieldcap'));
    const coverNote = h('div', '', 'cf-note');
    function covers(value) {
      d.covers = value;
      if (value === 'own') { d.lensSet = true; }
      coverNote.textContent = value === 'own'
        ? 'Только тех, кто едет навстречу объективу. На попутной стороне приложение будет молчать — выбирайте, только если уверены.'
        : 'Встречных и попутных: попутных объектив ловит в спину (бледный сектор на карте). Приложение предупреждает с обеих сторон — не уверены, оставьте так.';
      ctx.redraw();
      d.onTurn();
    }
    const seg = h('div', '', 'seg');
    [['own', 'Только эту сторону', 'встречных объективу'], ['both', 'Обе стороны дороги', 'и в спину']].forEach(function (o) {
      const b = h('button', '', d.covers === o[0] ? 'on' : '');
      b.appendChild(h('b', o[1]));
      b.appendChild(h('span', o[2]));
      b.addEventListener('click', function () {
        seg.querySelectorAll('button').forEach(function (x) { x.classList.remove('on'); });
        b.classList.add('on');
        covers(o[0]);
      });
      seg.appendChild(b);
    });
    nodes.push(seg, coverNote);

    // --- Что фиксирует ---------------------------------------------------------
    nodes.push(h('div', 'Что фиксирует', 'fieldcap'));
    const box = h('div', '', 'cf-checks');
    const inputs = {};
    CHECKS.forEach(function (c) {
      const label = h('label', '', 'cf-check');
      const input = document.createElement('input');
      input.type = 'checkbox';
      input.checked = d.checks.indexOf(c[0]) >= 0;
      inputs[c[0]] = { input: input, label: label };
      const text = h('div');
      text.appendChild(h('b', c[1]));
      text.appendChild(h('span', c[2]));
      label.appendChild(input);
      label.appendChild(text);
      input.addEventListener('change', function () { toggle(c[0], input.checked); });
      box.appendChild(label);
    });
    nodes.push(box);
    const chipsRow = h('div', '', 'cf-chips');
    chipsRow.hidden = true;
    nodes.push(chipsRow);
    const checkNote = h('div', 'Без отметок камера ведёт себя по типу — как сейчас, про скорость.', 'cf-note');
    nodes.push(checkNote);

    function toggle(code, on) {
      const at = d.checks.indexOf(code);
      if (on && at < 0) { d.checks.push(code); }
      if (!on && at >= 0) { d.checks.splice(at, 1); }
      d.checks.sort(function (a, b) { return CHECKS.map(function (c) { return c[0]; }).indexOf(a) - CHECKS.map(function (c) { return c[0]; }).indexOf(b); });
      sync();
    }

    // --- Зона, полоса «А», часы ------------------------------------------------
    const zoneBox = h('div');
    zoneBox.hidden = true;
    const zoneInfo = h('div', '', 'cf-note');
    const zoneActs = h('div', '', 'popacts');
    const drawBtn = h('button', 'Нарисовать зону у бордюра', 'primary');
    const resetBtn = h('button', 'Убрать зону', 'ghost');
    const sideSeg = h('div', '', 'seg');
    zoneBox.appendChild(h('div', 'Зона у бордюра', 'fieldcap'));
    zoneBox.appendChild(zoneInfo);
    zoneActs.appendChild(drawBtn);
    zoneActs.appendChild(resetBtn);
    zoneBox.appendChild(sideSeg);
    zoneBox.appendChild(zoneActs);
    nodes.push(zoneBox);

    const laneBox = h('div');
    laneBox.hidden = true;
    nodes.push(laneBox);

    const hoursBox = h('div');
    hoursBox.hidden = true;
    nodes.push(hoursBox);

    // Часы: «всегда» или время и дни.
    const hoursSeg = h('div', '', 'seg');
    const timeRow = h('div', '', 'cf-time');
    const fromInput = document.createElement('input');
    const toInput = document.createElement('input');
    fromInput.type = toInput.type = 'time';
    timeRow.appendChild(h('span', 'с'));
    timeRow.appendChild(fromInput);
    timeRow.appendChild(h('span', 'до'));
    timeRow.appendChild(toInput);
    const daysRow = h('div', '', 'cf-days');
    const dayButtons = {};
    DAYS.forEach(function (day) {
      const b = h('button', day[1], 'cf-day');
      b.addEventListener('click', function () {
        b.classList.toggle('on');
        collectHours();
      });
      dayButtons[day[0]] = b;
      daysRow.appendChild(b);
    });
    function hoursOn(on) {
      Array.prototype.forEach.call(hoursSeg.querySelectorAll('button'), function (x, i) { x.classList.toggle('on', (i === 1) === on); });
      timeRow.hidden = daysRow.hidden = !on;
      if (!on) { d.hours = null; } else { collectHours(); }
    }
    function collectHours() {
      const days = DAYS.filter(function (day) { return dayButtons[day[0]].classList.contains('on'); }).map(function (day) { return day[0]; });
      d.hours = { from: fromInput.value || '07:00', to: toInput.value || '20:00', days: days.length ? days : [1, 2, 3, 4, 5, 6, 7] };
    }
    [['always', 'Круглосуточно'], ['hours', 'По часам']].forEach(function (o) {
      const b = h('button', '', '');
      b.appendChild(h('b', o[1]));
      b.addEventListener('click', function () { hoursOn(o[0] === 'hours'); });
      hoursSeg.appendChild(b);
    });
    hoursBox.appendChild(h('div', 'Когда действует', 'fieldcap'));
    hoursBox.appendChild(hoursSeg);
    hoursBox.appendChild(timeRow);
    hoursBox.appendChild(daysRow);
    hoursBox.appendChild(h('div', 'Вне этих часов водитель фразу не услышит.', 'cf-note'));
    fromInput.addEventListener('change', collectHours);
    toInput.addEventListener('change', collectHours);
    (function initHours() {
      const hours = d.hours;
      fromInput.value = (hours && hours.from) || '07:00';
      toInput.value = (hours && hours.to) || '20:00';
      DAYS.forEach(function (day) {
        dayButtons[day[0]].classList.toggle('on', hours ? (hours.days || []).indexOf(day[0]) >= 0 : day[0] <= 5);
      });
      hoursOn(!!hours);
    }());

    function zoneWanted() { return d.checks.some(function (c) { return ZONE_CHECKS.indexOf(c) >= 0; }); }
    function limitWanted() { return !d.checks.length || d.checks.indexOf('speed') >= 0; }

    function sync() {
      CHECKS.forEach(function (c) {
        inputs[c[0]].input.checked = d.checks.indexOf(c[0]) >= 0;
        inputs[c[0]].label.classList.toggle('on', d.checks.indexOf(c[0]) >= 0);
      });
      checkNote.textContent = d.checks.length ? 'Приложение скажет «' + words(d.checks) + '»; лимит и сирена — только при «скорости».'
                                               : 'Без отметок камера ведёт себя по типу — как сейчас, про скорость.';
      zoneBox.hidden = hoursBox.hidden = !zoneWanted();
      if (!zoneWanted()) { d.zone = null; d.hours = null; clearZone(); } else { drawBtn.hidden = !!d.zone; resetBtn.hidden = !d.zone; sideSeg.hidden = !d.zone || !state.zoneRoad; showZone(); }
      if (ctx.onLimit) { ctx.onLimit(limitWanted()); }
      renderChips();
      renderLane();
      updateZoneHint();
    }

    // --- Подсказки и полоса «А» -------------------------------------------------
    function renderChips() {
      chipsRow.innerHTML = '';
      const answer = state.suggest;
      if (!answer || !answer.chips || !answer.chips.length) { chipsRow.hidden = true; return; }
      chipsRow.hidden = false;
      chipsRow.appendChild(h('span', answer.source === 'model' ? 'по решениям модераторов:' : 'по окружению:', 'cf-note'));
      answer.chips.forEach(function (chip) {
        const have = d.checks.indexOf(chip.check) >= 0;
        const percent = Math.round(chip.p * 100 / 5) * 5;
        const b = h('button', 'вероятно: ' + chip.name + ' · ' + percent + ' %' + (have ? ' ✓' : ' +'), 'cf-chip' + (have ? ' done' : ''));
        b.title = 'Подсказка по окружению камеры — решаете вы. Щелчок отмечает вид.';
        if (!have) { b.addEventListener('click', function () { toggle(chip.check, true); }); }
        chipsRow.appendChild(b);
      });
    }

    function renderLane() {
      laneBox.innerHTML = '';
      if (d.checks.indexOf('bus') < 0) { laneBox.hidden = true; return; }
      const lane = state.lane;
      laneBox.hidden = false;
      if (!lane || !lane.known) {
        laneBox.appendChild(h('div', 'Полосу «А» на этом куске проверить не удалось: нет данных дороги.', 'cf-note'));
        return;
      }
      if (lane.found) {
        laneBox.appendChild(h('div', 'Полоса «А» на этом куске есть (' + lane.source + ').', 'cf-ok'));
        return;
      }
      const warn = h('div', '', 'cf-warn');
      warn.appendChild(h('div', 'На этом куске дороги нет полосы «А»: камере автобусной полосы не к чему привязаться. ' +
                         'Сначала отметьте полосу в карточке дороги.'));
      const link = h('a', 'Открыть карточку дороги →');
      link.href = (ctx.editorUrl ? ctx.editorUrl(d.point) : '#');
      link.target = '_blank';
      link.rel = 'noopener';
      warn.appendChild(link);
      const ack = h('label', '', 'cf-note');
      const box2 = document.createElement('input');
      box2.type = 'checkbox';
      box2.checked = state.laneAck;
      box2.style.width = 'auto';
      box2.addEventListener('change', function () { state.laneAck = box2.checked; });
      ack.appendChild(box2);
      ack.appendChild(document.createTextNode(' Полосу отмечу позже — сохранить камеру сейчас'));
      warn.appendChild(ack);
      laneBox.appendChild(warn);
    }

    function refresh() {
      if (destroyed || !ctx.get) { return Promise.resolve(); }
      const p = d.point;
      const url = '/api/camera/suggest?lat=' + p[1].toFixed(6) + '&lon=' + p[0].toFixed(6) + '&type=' + (d.type || 'c') +
                  (d.limit ? '&limit=' + d.limit : '');
      return ctx.get(url).then(function (answer) {
        if (destroyed || !answer || answer.error) { return; }
        state.suggest = answer;
        state.lane = answer.busLane || null;
        renderChips();
        renderLane();
      });
    }

    // --- Зона на карте -----------------------------------------------------------
    function ensureLayer() {
      if (!mapOk) { return false; }
      try {
        if (!ctx.map.getSource('rm-camzone')) {
          ctx.map.addSource('rm-camzone', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
          ctx.map.addLayer({ id: 'rm-camzone-casing', type: 'line', source: 'rm-camzone',
                             paint: { 'line-color': '#ffffff', 'line-width': 9, 'line-opacity': 0.9 },
                             layout: { 'line-cap': 'round', 'line-join': 'round' } });
          ctx.map.addLayer({ id: 'rm-camzone-line', type: 'line', source: 'rm-camzone',
                             paint: { 'line-color': '#ffb020', 'line-width': 6 },
                             layout: { 'line-cap': 'round', 'line-join': 'round' } });
        }
        return true;
      } catch (e) { return false; }
    }

    function drawLine() {
      if (!ensureLayer()) { return; }
      const coords = (d.zone || []).map(function (p) { return [p[1], p[0]]; });
      ctx.map.getSource('rm-camzone').setData({ type: 'FeatureCollection', features: coords.length > 1
        ? [{ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: coords } }] : [] });
    }

    function clearMarkers() {
      state.markers.forEach(function (m) { m.remove(); });
      state.markers = [];
    }

    function clearZone() {
      clearMarkers();
      if (mapOk && ctx.map.getSource && ctx.map.getSource('rm-camzone')) {
        ctx.map.getSource('rm-camzone').setData({ type: 'FeatureCollection', features: [] });
      }
    }

    function zoneModel() {
      const road = state.zoneRoad;
      if (!road) { return null; }
      const aligned = angleApart(headingOf(pointAt(road.poly, road.sA).t), d.dir) <= 90;
      const polySide = (state.right ? -1 : 1) * (aligned ? 1 : -1);
      return { aligned: aligned, polySide: polySide };
    }

    // Пересчитать линию кромки по sA, sB и стороне.
    function rebuild() {
      const road = state.zoneRoad;
      if (!road) { return; }
      const model = zoneModel();
      const pts = curbPoints(road.poly, road.sA, road.sB, road.half, model.polySide);
      d.zone = pts.map(function (q) { const ll = road.frame.ll(q); return [Math.round(ll[1] * 1e6) / 1e6, Math.round(ll[0] * 1e6) / 1e6]; });
      if (state.markers.length === 2) {
        state.markers[0].setLngLat([d.zone[0][1], d.zone[0][0]]);
        state.markers[1].setLngLat([d.zone[d.zone.length - 1][1], d.zone[d.zone.length - 1][0]]);
      }
      drawLine();
      updateZoneHint();
    }

    function updateZoneHint() {
      if (!zoneWanted()) { return; }
      if (!d.zone) {
        const onlyBus = d.checks.indexOf('bus') >= 0 && d.checks.indexOf('stop') < 0;
        zoneInfo.textContent = onlyBus
          ? 'Зона — участок вдоль полосы «А», «от — до». Без зоны камера просто предупредит про место.'
          : 'Зона — кусок бордюра «от — до», где нельзя останавливаться. Без зоны камера просто предупредит про место.';
        return;
      }
      const meters = Math.round(lengthOf(d.zone));
      const where = state.zoneRoad
        ? ' · сторона ' + (state.right ? 'справа' : 'слева') + ' по ходу движения на ' + compass(d.dir) + ', линия прилипла к кромке'
        : ' · дороги рядом в данных нет — зона по вашим точкам';
      zoneInfo.textContent = 'Зона ' + meters + ' м' + where + '. Тяните точки А и Б вдоль бордюра.';
    }

    function addMarker(letter, index) {
      const element = h('div', letter, 'cf-zonept');
      element.title = 'Тяните вдоль бордюра';
      const marker = new maplibregl.Marker({ element: element, draggable: true })
        .setLngLat([d.zone[index === 0 ? 0 : d.zone.length - 1][1], d.zone[index === 0 ? 0 : d.zone.length - 1][0]]).addTo(ctx.map);
      marker.on('drag', function () {
        const at = marker.getLngLat();
        const road = state.zoneRoad;
        if (road) {
          const hit = project(road.poly, road.frame.xy([at.lng, at.lat]));
          if (hit.dist > 40) { return; }
          if (index === 0) { road.sA = hit.s; } else { road.sB = hit.s; }
          // Перетащили на другую сторону проезжей части — кромка тоже другая.
          if (Math.abs(hit.lateral) > 2) {
            const model = zoneModel();
            const leftOfPoly = hit.lateral > 0;
            state.right = (leftOfPoly ? 1 : -1) * (model.aligned ? 1 : -1) < 0;
            syncSide();
          }
          rebuild();
        } else {
          const other = state.markers[index === 0 ? 1 : 0].getLngLat();
          d.zone = index === 0 ? [[at.lat, at.lng], [other.lat, other.lng]] : [[other.lat, other.lng], [at.lat, at.lng]];
          drawLine();
          updateZoneHint();
        }
      });
      state.markers.push(marker);
    }

    function showZone() {
      clearMarkers();
      if (!d.zone || d.zone.length < 2 || !mapOk) { drawLine(); return; }
      addMarker('А', 0);
      addMarker('Б', 1);
      drawLine();
    }

    function syncSide() {
      sideSeg.innerHTML = '';
      [[true, 'Справа по ходу'], [false, 'Слева по ходу']].forEach(function (o) {
        const b = h('button', '', state.right === o[0] ? 'on' : '');
        b.appendChild(h('b', o[1]));
        b.addEventListener('click', function () {
          state.right = o[0];
          syncSide();
          rebuild();
        });
        sideSeg.appendChild(b);
      });
    }

    // Дорога у камеры: берём у сервера тот же магнит, что ставит камеры.
    function snapAt(point) {
      return ctx.post('/api/snap', { lat: point[1], lon: point[0] }).then(function (snap) { return (snap && snap.candidates) || []; });
    }

    // pick — как выбрать из кандидатов: по умолчанию ближайшую дорогу; у сохранённой
    // зоны — ту, от оси которой её точки стоят ровно на полширины (кромка), а не
    // соседнюю проезжую часть.
    function loadRoad(around, pick) {
      return snapAt(around).then(function (list) {
        const road = pick ? pick(list) : list[0];
        if (!road || !road.points || road.points.length < 2) { return null; }
        const frame = makeFrame(d.point);
        return { pts: road.points.slice(), poly: polyline(frame, road.points), frame: frame,
                 half: Math.max(1.5, (road.width || 7) / 2), sA: 0, sB: 0, name: road.name || '' };
      });
    }

    // Дороги в данных режутся на перекрёстках: кусок у камеры может быть в шесть
    // метров. Продолжаем линию соседними кусками той же улицы, пока не наберётся
    // достаточно длины, — иначе зону на перекрёстке не растянуть.
    function extendRoad(road, wanted) {
      function end(tail) {
        if (road.poly.length >= wanted) { return Promise.resolve(false); }
        const pts = road.pts;
        const tip = tail ? pts[pts.length - 1] : pts[0];
        const t = pointAt(road.poly, tail ? road.poly.length : 0).t;
        const sign = tail ? 1 : -1;
        const probe = road.frame.ll([road.frame.xy(tip)[0] + sign * t[0] * 12, road.frame.xy(tip)[1] + sign * t[1] * 12]);
        return snapAt(probe).then(function (list) {
          for (let i = 0; i < list.length; i += 1) {
            const cand = list[i].points;
            if (!cand || cand.length < 2 || (road.name && list[i].name && list[i].name !== road.name)) { continue; }
            const first = road.frame.xy(cand[0]), last = road.frame.xy(cand[cand.length - 1]);
            const tipXY = road.frame.xy(tip);
            const dFirst = Math.hypot(first[0] - tipXY[0], first[1] - tipXY[1]);
            const dLast = Math.hypot(last[0] - tipXY[0], last[1] - tipXY[1]);
            if (Math.min(dFirst, dLast) > 4) { continue; }
            const ordered = dFirst <= dLast ? cand : cand.slice().reverse();
            const added = tail ? ordered.slice(1) : ordered.slice(1).reverse();
            if (!added.length) { continue; }
            road.pts = tail ? pts.concat(added) : added.concat(pts);
            // Новый кусок не должен возвращаться назад.
            const before = road.poly.length;
            const poly = polyline(road.frame, road.pts);
            if (poly.length <= before + 1) { road.pts = pts; continue; }
            const shift = tail ? 0 : poly.length - before;
            road.poly = poly;
            road.sA += shift;
            road.sB += shift;
            return true;
          }
          return false;
        });
      }
      function round(n) {
        if (n <= 0 || road.poly.length >= wanted) { return Promise.resolve(); }
        return end(true).then(function (a) { return end(false).then(function (b) { return a || b ? round(n - 1) : null; }); });
      }
      return round(3);
    }

    function startZone() {
      loadRoad(d.point).then(function (road) {
        if (destroyed) { return null; }
        if (!road) {
          // Нет дороги в данных — отрезок вдоль направления объектива, как есть.
          const k = Math.cos(d.point[1] * Math.PI / 180);
          const rad = facingOf(d.dir) * Math.PI / 180;
          const b = [d.point[0] + Math.sin(rad) * ZONE_DEFAULT_METERS / (M_LAT * k), d.point[1] + Math.cos(rad) * ZONE_DEFAULT_METERS / M_LAT];
          d.zone = [[d.point[1], d.point[0]], [b[1], b[0]]];
          state.zoneRoad = null;
          sideSeg.hidden = true;
          return finishZone();
        }
        const cam0 = project(road.poly, road.frame.xy(d.point));
        road.sA = road.sB = cam0.s;
        return extendRoad(road, ZONE_DEFAULT_METERS * 3).then(function () { placeDefaultZone(road); });
      });
    }

    function placeDefaultZone(road) {
      if (destroyed) { return; }
      const cam = project(road.poly, road.frame.xy(d.point));
      const aligned = angleApart(headingOf(pointAt(road.poly, cam.s).t), d.dir) <= 90;
      // Объектив смотрит против хода снимаемых машин: зона — перед ним.
      const toward = aligned ? -1 : 1;
      let end = cam.s + toward * ZONE_DEFAULT_METERS;
      if (end < 0 || end > road.poly.length) { end = cam.s - toward * ZONE_DEFAULT_METERS; }
      end = Math.max(0, Math.min(road.poly.length, end));
      road.sA = cam.s;
      road.sB = end;
      state.zoneRoad = road;
      state.right = true;
      syncSide();
      sideSeg.hidden = false;
      const pts = curbPoints(road.poly, road.sA, road.sB, road.half, zoneModel().polySide);
      d.zone = pts.map(function (q) { const ll = road.frame.ll(q); return [Math.round(ll[1] * 1e6) / 1e6, Math.round(ll[0] * 1e6) / 1e6]; });
      finishZone();
    }

    function finishZone() {
      drawBtn.hidden = true;
      resetBtn.hidden = false;
      showZone();
      updateZoneHint();
      if (mapOk && d.zone) {
        const b = new maplibregl.LngLatBounds();
        d.zone.forEach(function (p) { b.extend([p[1], p[0]]); });
        try { ctx.map.fitBounds(b, { maxZoom: 19.5, padding: 160, duration: 400 }); } catch (e) { /* карта ещё не готова */ }
      }
    }

    function restoreZone() {
      if (!d.zone || d.zone.length < 2) { return; }
      const mid = d.zone[Math.floor(d.zone.length / 2)];
      const frame0 = makeFrame(d.point);
      function curbFit(list) {
        let best = null, bestScore = Infinity;
        list.forEach(function (cand) {
          if (!cand.points || cand.points.length < 2) { return; }
          const poly = polyline(frame0, cand.points);
          const hit = project(poly, frame0.xy([mid[1], mid[0]]));
          const score = Math.abs(hit.dist - Math.max(1.5, (cand.width || 7) / 2));
          if (score < bestScore) { best = cand; bestScore = score; }
        });
        return best;
      }
      loadRoad([mid[1], mid[0]], curbFit).then(function (road) {
        if (destroyed) { return; }
        if (road) {
          const a = project(road.poly, road.frame.xy([d.zone[0][1], d.zone[0][0]]));
          const last = d.zone[d.zone.length - 1];
          const b = project(road.poly, road.frame.xy([last[1], last[0]]));
          if (a.dist < 40 && b.dist < 40) {
            road.sA = a.s;
            road.sB = b.s;
            state.zoneRoad = road;
            extendRoad(road, 120);
            const aligned = angleApart(headingOf(pointAt(road.poly, road.sA).t), d.dir) <= 90;
            state.right = (a.lateral > 0 ? 1 : -1) * (aligned ? 1 : -1) < 0;
            syncSide();
            sideSeg.hidden = false;
          }
        }
        updateZoneHint();
      });
      drawBtn.hidden = true;
      resetBtn.hidden = false;
      showZone();
    }

    drawBtn.addEventListener('click', startZone);
    resetBtn.addEventListener('click', function () {
      d.zone = null;
      state.zoneRoad = null;
      clearZone();
      drawBtn.hidden = false;
      resetBtn.hidden = true;
      sideSeg.hidden = true;
      updateZoneHint();
    });

    covers(d.covers);
    sync();
    restoreZone();
    refresh();

    return {
      nodes: nodes,
      refresh: refresh,
      limitVisible: limitWanted,
      payload: function () {
        const checks = d.checks.slice();
        return {
          covers: d.covers,
          dir: d.lensSet || d.covers === 'own' ? d.dir : null,
          checks: checks,
          zone: zoneWanted() && d.zone ? d.zone : [],
          hours: zoneWanted() && d.hours ? d.hours : {},
        };
      },
      problem: function () {
        if (d.covers === 'own' && !d.lensSet) { return 'Поверните сектор: «только эту сторону» требует направления.'; }
        if (d.checks.indexOf('bus') >= 0 && state.lane && state.lane.known && !state.lane.found && !state.laneAck) {
          return 'На куске нет полосы «А»: отметьте её в карточке дороги или поставьте галочку «отмечу позже».';
        }
        if (d.checks.indexOf('stop') >= 0 && d.checks.indexOf('bus') < 0 && d.zone && lengthOf(d.zone) < 3) {
          return 'Зона короче 3 м — растяните её вдоль бордюра.';
        }
        return null;
      },
      destroy: function () { destroyed = true; clearZone(); },
    };
  }

  window.RMCamForm = { mount: mount, coneSpecs: coneSpecs, coneSpecsOf: coneSpecsOf, sideWords: sideWords,
                       compass: compass, facingOf: facingOf, words: words };
}());
