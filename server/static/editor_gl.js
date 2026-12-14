// Конструктор карты на MapLibre — на той же карте, что у водителя.
//
// Подложка — стиль приложения и тайлы текущего выпуска (/api/style). Прежний
// конструктор рисовал сеть своим холстом поверх пустой карты Яндекса и на
// каждый сдвиг качал два мегабайта дорог и местности; здесь карту рисует
// видеокарта из тех же тайлов, что у телефона, а сервер отвечает только за
// правки и магнит. Своя работа лежит поверх отдельными слоями: серым —
// черновик, жёлтым — принята и ждёт публикации, зелёным — уже на телефонах.
//
// Правила те же, что у прежнего конструктора (docs/plan_admin_ux.md): работа
// идёт с клавиатуры, любое действие отменяется одним нажатием, магнит не
// выбирает за человека. Контракт с сервером не менялся: /api/snap, /api/edit,
// /api/edit/withdraw, /api/edit/street, /api/edits, /api/todo.
(function () {
  'use strict';
  const tools = document.querySelector('.tools');
  if (!tools || typeof maplibregl === 'undefined') { return; }
  const base = tools.getAttribute('data-base') || '';
  const coarse = !!(window.matchMedia && window.matchMedia('(pointer: coarse)').matches);

  // --- Словари -------------------------------------------------------------

  const NAMES = { lanes: 'Полосы', turn_lanes: 'Направления полос',
                  u_turn: 'Разворот', geometry: 'Своя геометрия',
                  point: 'Обстановка', remove: 'Убрана дорога',
                  lock: 'Размеченная область', name: 'Название',
                  area: 'Местность', turn_ban: 'Запрет поворота',
                  no_entry: 'Кирпич', oneway: 'Одностороннее',
                  unbarrier: 'Убран барьер' };
  const CLASSES = [
    { code: 1, name: 'Магистраль' }, { code: 2, name: 'Скоростная' },
    { code: 3, name: 'Проспект' },   { code: 4, name: 'Улица' },
    { code: 5, name: 'Второстепенная' }, { code: 6, name: 'Жилая' },
    { code: 7, name: 'Проезд, двор' },
  ];
  function className(cls) {
    const found = CLASSES.filter(function (item) { return item.code === cls; })[0];
    return found ? found.name : 'дорога';
  }
  // Совпадают с LANE_METERS и DEFAULT_LANES в map_edits.py: пока линию ведут,
  // правки ещё нет и спросить ширину у сервера не у чего.
  const LANE_METERS = { 1: 3.75, 2: 3.75, 3: 3.75, 4: 3.5, 5: 3.5, 6: 3.5, 7: 4.5 };
  const DEFAULT_LANES = { 1: 6, 2: 6, 3: 6, 4: 4, 5: 4, 6: 2, 7: 1 };
  function classWidth(cls, lanes) {
    return (lanes || DEFAULT_LANES[cls] || 2) * (LANE_METERS[cls] || 3.5);
  }
  const WHYS = ['нет в OSM', 'OSM неверен', 'временная схема'];
  const REMOVE_WHYS = ['нет в жизни', 'перекрыта', 'ошибка OSM'];
  const AREAS = { 2: 'Зелень', 1: 'Вода', 4: 'Квартал', 6: 'Дом', 9: 'Островок',
                  8: 'Контур перекрёстка' };
  const HOUSE_AREA = 6;
  // Контур перекрёстка — код асфальта узла в наборе «d»: сборка ставит его
  // вместо своего (build_roads.drawn_junctions).
  const JUNCTION_AREA = 8;
  const AREA_FILL = { 9: '#c9d1bf', 2: '#9fd39a', 1: '#8cc3ee', 4: '#d9d3c7', 6: '#cfc8bd',
                      8: '#7d8190' };
  const POINTS = { 1: 'Светофор', 2: 'Лежачий полицейский', 3: 'Стоп-линия',
                   4: 'Разворот', 5: 'Пешеходный переход', 6: 'Стрелки полос' };
  const DRAFT = 0, ACCEPTED = 1;
  const TURNS = [['left', '↰ налево'], ['slight_left', '↖ левее'], ['through', '↑ прямо'],
                 ['slight_right', '↗ правее'], ['right', '↱ направо'],
                 ['left;through', '↰↑ налево и прямо'], ['through;right', '↑↱ прямо и направо'],
                 ['left;through;right', '↰↑↱ все'], ['reverse', '↶ разворот'],
                 ['left;reverse', '↶↰ разворот и налево'], ['none', '— без стрелки']];
  // Состояние правки — цветом, штрихом и подписью сразу: на солнце цвет
  // умирает первым, штрих переживает солнце, подпись — и штрих.
  const STATES = {
    0: { colour: '#8a8f98', what: 'черновик' },
    1: { colour: '#ffb020', what: 'принята, ждёт публикации' },
    2: { colour: '#2fb36b', what: 'опубликована' },
  };
  function stateOf(edit) { return STATES[edit.status] || STATES[1]; }

  const ROUTE = { turn_ban: true, no_entry: true, oneway: true, unbarrier: true };
  const RESTRICTIONS = [['no_left_turn', 'налево нельзя'], ['no_right_turn', 'направо нельзя'],
                        ['no_straight_on', 'прямо нельзя'], ['no_u_turn', 'разворот нельзя']];
  const EVIDENCE = [['survey', 'был на месте'], ['dashcam', 'регистратор'],
                    ['imagery', 'снимок Bing/Esri'], ['mapillary', 'Mapillary'],
                    ['yandex', 'панорама Яндекса']];
  const COMPASS = ['север', 'северо-восток', 'восток', 'юго-восток', 'юг', 'юго-запад',
                   'запад', 'северо-запад'];
  const ARM_METERS = 30;
  // Ближе этого конец линии примыкает к существующей дороге.
  const ATTACH_METERS = 12;
  // Ближе этого две вершины — один узел: шаг координат в тайле ~1,1 м.
  const JOIN_METERS = 2;
  // Правки и очередь грузятся только вблизи: на обзоре города их не разобрать,
  // а запрос по всей рамке стоил бы секунд.
  const EDITS_MIN_ZOOM = 13;
  const TODO_MIN_ZOOM = 15;

  const els = {
    hint: document.getElementById('hint'),
    card: document.getElementById('card'),
    toast: document.getElementById('toast'),
    find: document.getElementById('find'),
    found: document.getElementById('found'),
    todo: document.getElementById('todo'),
    work: document.getElementById('work'),
    worksum: document.getElementById('worksum'),
    cover: document.getElementById('cover'),
    viewDay: document.getElementById('viewday'),
    viewSat: document.getElementById('viewsat'),
    viewOld: document.getElementById('viewold'),
    mine: document.getElementById('mine'),
    minesum: document.getElementById('minesum'),
    minebox: document.getElementById('minebox'),
  };

  // --- Состояние ----------------------------------------------------------

  let map = null;
  let kind = 'select';
  let pointCode = 0;
  let markingArea = false;
  let current = null;       // что сейчас в карточке
  let known = {};           // id → правка, как её знает сервер
  let editsInFrame = [];
  // Отмена — стопкой, а не одним шагом: Ctrl+Z подряд снимает правки в
  // обратном порядке. Двадцати хватает на перекрёсток целиком.
  let undoStack = [];
  const UNDO_DEPTH = 20;
  let dragger = null;       // ручка выбранной точечной правки
  let pickShown = false;    // открыт выбор из нескольких дорог
  let drawing = null;       // { points: [[lon,lat]], cls, area, lanes, replace, editId, joins, joined }
  let chosenVertex = -1;
  let lastAttach = null;
  let drawMarkers = [];
  let candidatesOn = false;
  let candidatesInFrame = [];
  let queue = [];
  let queueAt = -1;
  let walking = false;
  let walkTimer = null;
  let loadTimer = null;
  let loadFlight = null;
  const remembered = {};    // выбор стороны на сессию: размечая проспект, выбирают раз

  // --- Сеть ---------------------------------------------------------------

  // Сервер, ответивший ошибкой, — не «сохранено». Худший класс ошибки:
  // человек уходит уверенным, что работа сделана.
  function answer(response) {
    return response.json().catch(function () { return {}; }).then(function (body) {
      if (response.ok) { return body; }
      if (response.status === 401) {
        return { error: 'Сессия кончилась. Откройте панель заново.' };
      }
      if (response.status === 429) {
        return { error: 'Слишком много запросов подряд — подождите секунду.' };
      }
      if (response.status >= 500) {
        return { error: body.error || ('Сервер не ответил (' + response.status +
                                       '). Если это было сохранение — повторите.') };
      }
      return { error: body.error || ('Сервер ответил ' + response.status +
                                     '. Правка НЕ сохранена.') };
    });
  }

  function offline() {
    return { error: 'Нет связи с сервером. Правка НЕ сохранена.' };
  }

  function post(url, body) {
    return fetch(base + url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      credentials: 'same-origin',
      body: JSON.stringify(body),
    }).then(answer, offline);
  }

  function get(url, signal) {
    const options = { credentials: 'same-origin' };
    if (signal) { options.signal = signal; }
    return fetch(base + url, options)
      .then(answer, function (error) {
        if (error && error.name === 'AbortError') { return { aborted: true }; }
        return offline();
      })
      .then(function (body) {
        if (body && body.aborted) { return body; }
        // Чтение молчать не вправе: пустой список работы неотличим от «всё
        // размечено», а пустая карта — от «здесь нет дорог».
        if (body && body.error) { hint(body.error); return {}; }
        return body;
      });
  }

  // --- Мелочи интерфейса --------------------------------------------------

  function hint(text) { if (els.hint) { els.hint.textContent = text; } }

  function node(tag, text, cls) {
    const element = document.createElement(tag);
    if (text) { element.textContent = text; }
    if (cls) { element.className = cls; }
    return element;
  }

  function field(caption, type, value) {
    const label = node('label', caption);
    const input = document.createElement('input');
    input.type = type;
    if (type === 'number') { input.min = '1'; input.max = '15'; }
    input.value = value === undefined || value === null ? '' : value;
    label.appendChild(input);
    return { label: label, input: input };
  }

  function picker(caption, options, value) {
    const label = node('label', caption);
    const pick = document.createElement('select');
    options.forEach(function (o) {
      const option = document.createElement('option');
      option.value = String(o[0]);
      option.textContent = o[1];
      pick.appendChild(option);
    });
    if (value !== undefined && value !== null) { pick.value = String(value); }
    label.appendChild(pick);
    return { label: label, input: pick };
  }

  function check(caption, value) {
    const label = node('label', caption);
    const input = document.createElement('input');
    input.type = 'checkbox';
    input.style.width = 'auto';
    input.style.marginRight = '8px';
    input.checked = !!value;
    label.insertBefore(input, label.firstChild);
    return { label: label, input: input };
  }

  function button(text, cls, action) {
    const element = node('button', text, cls);
    element.addEventListener('click', action);
    return element;
  }

  function openCard(title, subtitle) {
    els.card.hidden = false;
    els.card.innerHTML = '';
    els.card.appendChild(node('h3', title));
    if (subtitle) { els.card.appendChild(node('div', subtitle, 'muted')); }
  }

  function closeCard() {
    els.card.hidden = true;
    els.card.innerHTML = '';
    current = null;
    clearPicks();
    if (dragger) { dragger.remove(); dragger = null; }
    setSource('rm-sel', []);
  }

  // Полоска отмены живёт ДО СЛЕДУЮЩЕГО ДЕЙСТВИЯ, а не десять секунд: пока
  // вспомнишь, что полос-то четыре, уточнять было бы уже нечего.
  function showToast(text, actions) {
    els.toast.innerHTML = '';
    els.toast.appendChild(node('span', text));
    actions.forEach(function (item) {
      els.toast.appendChild(button(item[0], item[2] || '', item[1]));
    });
    els.toast.classList.add('on');
  }

  function pushUndo(text, undoAction) {
    undoStack.push({ text: text, action: undoAction });
    if (undoStack.length > UNDO_DEPTH) { undoStack.shift(); }
  }

  function undoLabel() {
    const top = undoStack[undoStack.length - 1];
    return top.text + (undoStack.length > 1 ? ' · ещё ' + (undoStack.length - 1) + ' назад' : '');
  }

  function showUndoToast() {
    if (!undoStack.length) { els.toast.classList.remove('on'); return; }
    showToast(undoLabel(), [['Отменить', undo, 'ghost']]);
  }

  function offerUndo(text, undoAction) {
    pushUndo(text, undoAction);
    showUndoToast();
  }

  function offerRefine(text, refine, undoAction) {
    pushUndo(text, undoAction);
    showToast(undoLabel(), [['Уточнить', function () { hideToast(); refine(); }],
                            ['Отменить', undo, 'ghost']]);
  }

  function hideToast() {
    els.toast.classList.remove('on');
  }

  function undo() {
    const top = undoStack.pop();
    if (!top) { hint('Отменять нечего.'); showUndoToast(); return; }
    top.action().then(function (result) {
      const failed = [].concat(result || []).filter(function (r) { return r && r.error; })[0];
      hint(failed ? 'Не отменилось «' + top.text + '»: ' + failed.error : 'Отменено: ' + top.text + '.');
      showUndoToast();
      reloadEdits();
    });
  }

  // Беда показывается РЯДОМ С ОБЪЕКТОМ и не исчезает сама; повтор — тут же:
  // обрыв связи самая частая причина, и переделывать работу из-за неё незачем.
  function problem(text, at, retry) {
    if (!at || !map) { hint(text); return; }
    const body = node('div');
    body.appendChild(node('div', text));
    const popup = new maplibregl.Popup({ closeButton: true, maxWidth: '280px' })
      .setLngLat(at).setDOMContent(body).addTo(map);
    if (retry) {
      body.appendChild(button('Повторить', 'ghost', function () { popup.remove(); retry(); }));
    }
  }

  // --- Геометрия ----------------------------------------------------------

  function metersApart(a, b) {
    const lat = (a[1] + b[1]) / 2 * Math.PI / 180;
    return Math.hypot((b[1] - a[1]) * 111320, (b[0] - a[0]) * 111320 * Math.cos(lat));
  }

  function drawnMeters(points) {
    let total = 0;
    for (let i = 1; i < points.length; i++) { total += metersApart(points[i - 1], points[i]); }
    return Math.round(total);
  }

  function bearingOf(a, b) {
    const k = Math.cos(a[1] * Math.PI / 180);
    const deg = Math.atan2((b[0] - a[0]) * k, b[1] - a[1]) * 180 / Math.PI;
    return (deg + 360) % 360;
  }

  function compass(degrees) {
    return COMPASS[Math.round((((degrees % 360) + 360) % 360) / 45) % 8];
  }

  function turnKind(fromArm, toArm) {
    const angle = ((toArm - (fromArm + 180) + 540) % 360) - 180;
    if (Math.abs(angle) >= 150) { return 'no_u_turn'; }
    if (angle <= -30) { return 'no_left_turn'; }
    if (angle >= 30) { return 'no_right_turn'; }
    return 'no_straight_on';
  }

  // Круг на земле — многоугольником: у движка нет «круга в метрах».
  function circle(centre, meters) {
    const ring = [];
    const k = Math.cos(centre[1] * Math.PI / 180);
    for (let i = 0; i <= 48; i++) {
      const a = i / 48 * 2 * Math.PI;
      ring.push([centre[0] + meters * Math.sin(a) / (111320 * k),
                 centre[1] + meters * Math.cos(a) / 111320]);
    }
    return ring;
  }

  function boxAround(points, padDegrees) {
    let south = 90, west = 180, north = -90, east = -180;
    points.forEach(function (p) {
      south = Math.min(south, p[1]); north = Math.max(north, p[1]);
      west = Math.min(west, p[0]); east = Math.max(east, p[0]);
    });
    return [south - padDegrees, west - padDegrees, north + padDegrees, east + padDegrees];
  }

  function boxQuery(box) {
    return '?south=' + box[0].toFixed(6) + '&west=' + box[1].toFixed(6) +
           '&north=' + box[2].toFixed(6) + '&east=' + box[3].toFixed(6);
  }

  function frameBox(margin) {
    const b = map.getBounds();
    const dLat = (b.getNorth() - b.getSouth()) * (margin || 0);
    const dLon = (b.getEast() - b.getWest()) * (margin || 0);
    return [b.getSouth() - dLat, b.getWest() - dLon, b.getNorth() + dLat, b.getEast() + dLon];
  }

  // Дороги вокруг места — для ветвей перекрёстка и узлов. Маленькой рамкой:
  // сеть целиком рисует карта, сервер нужен только для расчёта.
  function roadsAround(box) {
    return get('/api/roads' + boxQuery(box) + '&span=0.002&mpp=0.3')
      .then(function (data) { return (data && data.roads) || []; });
  }

  function armsAt(center, roads) {
    const found = [];
    roads.forEach(function (road) {
      const pts = road.points || [];
      for (let i = 1; i < pts.length; i += 1) {
        const a = metersApart(center, pts[i - 1]), b = metersApart(center, pts[i]);
        if ((a <= ARM_METERS) === (b <= ARM_METERS)) { continue; }
        const outer = a > b ? pts[i - 1] : pts[i];
        const deg = bearingOf(center, outer);
        if (!found.some(function (x) { return Math.abs(((x - deg + 540) % 360) - 180) < 20; })) {
          found.push(deg);
        }
      }
    });
    return found.sort(function (x, y) { return x - y; });
  }

  // --- Карта --------------------------------------------------------------

  const DAY_KEY = 'rm.editor.day';
  function daylight() {
    try { return window.localStorage.getItem(DAY_KEY) !== '0'; } catch (e) { return true; }
  }
  function setDaylight(on) {
    try { window.localStorage.setItem(DAY_KEY, on ? '1' : '0'); } catch (e) { /* приватное окно */ }
  }

  // Адреса стиля приходят путём без хоста: браузер дополняет своим, и
  // политика страницы остаётся «только свой источник».
  function absolute(url) {
    return typeof url === 'string' && url.charAt(0) === '/' ? window.location.origin + url : url;
  }

  function fetchStyle() {
    return fetch(base + '/api/style?theme=' + (daylight() ? 'light' : 'dark'),
                 { credentials: 'same-origin' })
      .then(answer, offline)
      .then(function (style) {
        if (!style || style.error || !style.sources) {
          throw new Error((style && style.error) || 'стиль карты не загрузился');
        }
        Object.keys(style.sources).forEach(function (name) {
          const source = style.sources[name];
          if (Array.isArray(source.tiles)) { source.tiles = source.tiles.map(absolute); }
          if (source.url) { source.url = absolute(source.url); }
        });
        if (style.glyphs) { style.glyphs = absolute(style.glyphs); }
        if (typeof style.sprite === 'string') { style.sprite = absolute(style.sprite); }
        // Камеру ставит конструктор: положение из стиля дёрнуло бы карту.
        ['center', 'zoom', 'bearing', 'pitch'].forEach(function (key) { delete style[key]; });
        return style;
      });
  }

  function placeFromHash() {
    const parts = (window.location.hash || '').replace('#', '').split(',');
    const lat = parseFloat(parts[0]), lon = parseFloat(parts[1]), zoom = parseFloat(parts[2]);
    if (!isFinite(lat) || !isFinite(lon)) { return null; }
    return { center: [lon, lat], zoom: isFinite(zoom) ? zoom : 18 };
  }

  function writeHash() {
    const c = map.getCenter();
    const spot = c.lat.toFixed(5) + ',' + c.lng.toFixed(5) + ',' + map.getZoom().toFixed(1);
    window.history.replaceState(null, '', '#' + spot);
    if (els.viewOld) { els.viewOld.href = els.viewOld.href.split('#')[0] + '#' + spot; }
  }

  function setSource(id, features) {
    if (!map || !map.getSource(id)) { return; }
    map.getSource(id).setData({ type: 'FeatureCollection', features: features });
  }

  // Ширина в метрах → пиксели на широте Ташкента (512-пиксельные тайлы):
  // 40 075 016 · cos(41,3°) / 512 ≈ 58 807 м на пиксель при зуме 0. Своя
  // дорога обязана быть той же ширины, что соседняя того же класса.
  function metersWide(property, extra) {
    return ['interpolate', ['exponential', 2], ['zoom'],
            12, ['+', extra + 1, ['*', ['get', property], 4096 / 58807]],
            22, ['+', extra, ['*', ['get', property], 4194304 / 58807]]];
  }

  // Свои слои поверх карты. Ставятся на каждую загрузку стиля: смена дня и
  // ночи пересоздаёт стиль целиком, и слои без этого пропали бы молча.
  function addOverlay() {
    const empty = { type: 'geojson', data: { type: 'FeatureCollection', features: [] } };
    ['rm-locks', 'rm-areas', 'rm-lines', 'rm-handles', 'rm-cands', 'rm-picks',
     'rm-held', 'rm-draft', 'rm-sel'].forEach(function (id) {
      if (!map.getSource(id)) { map.addSource(id, JSON.parse(JSON.stringify(empty))); }
    });
    const font = ['Noto Sans Regular'];
    const layers = [
      { id: 'rm-locks-fill', type: 'fill', source: 'rm-locks',
        paint: { 'fill-color': '#ffb020', 'fill-opacity': 0.10 } },
      { id: 'rm-locks-line', type: 'line', source: 'rm-locks',
        paint: { 'line-color': '#ffb020', 'line-width': 2, 'line-dasharray': [3, 2] } },
      { id: 'rm-cands-fill', type: 'fill', source: 'rm-cands',
        paint: { 'fill-color': '#3cdcff', 'fill-opacity': 0.18 } },
      { id: 'rm-cands-line', type: 'line', source: 'rm-cands',
        paint: { 'line-color': '#1a9fc0', 'line-width': 1.5, 'line-dasharray': [2, 1] } },
      { id: 'rm-areas-fill', type: 'fill', source: 'rm-areas',
        paint: { 'fill-color': ['get', 'fill'], 'fill-opacity': 0.55 } },
      { id: 'rm-areas-line', type: 'line', source: 'rm-areas',
        paint: { 'line-color': ['get', 'colour'], 'line-width': 2, 'line-dasharray': [3, 2] } },
      // Своя дорога — ДОРОГОЙ, тем же полотном своей ширины, а не ниткой:
      // иначе между «нарисовал» и «увидел» лежала бы неделя до пересборки.
      { id: 'rm-lines-case', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'road'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': '#8b8f96', 'line-width': metersWide('w', 3) } },
      { id: 'rm-lines-body', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'road'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': '#ffffff', 'line-width': metersWide('w', 0) } },
      { id: 'rm-lines-state', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'road'],
        paint: { 'line-color': ['get', 'colour'], 'line-width': 3, 'line-dasharray': [4, 2] } },
      { id: 'rm-lines-removed', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'removed'],
        paint: { 'line-color': '#e5484d', 'line-width': 4, 'line-dasharray': [2, 1.5],
                 'line-opacity': 0.9 } },
      { id: 'rm-sel-line', type: 'line', source: 'rm-sel',
        paint: { 'line-color': '#3cdcff', 'line-width': 6, 'line-opacity': 0.55 } },
      { id: 'rm-picks-line', type: 'line', source: 'rm-picks',
        layout: { 'line-cap': 'round' },
        paint: { 'line-color': ['get', 'colour'], 'line-width': 7, 'line-opacity': 0.8 } },
      { id: 'rm-held-line', type: 'line', source: 'rm-held',
        paint: { 'line-color': '#ffb020', 'line-width': 3, 'line-opacity': 0.7,
                 'line-dasharray': [2, 1.5] } },
      { id: 'rm-draft-fill', type: 'fill', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'Polygon'],
        paint: { 'fill-color': '#38e58c', 'fill-opacity': 0.25 } },
      { id: 'rm-draft-ring', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'Polygon'],
        paint: { 'line-color': '#1f9d5c', 'line-width': 3 } },
      { id: 'rm-draft-case', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'LineString'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': '#8b8f96', 'line-width': metersWide('w', 3), 'line-opacity': 0.95 } },
      { id: 'rm-draft-body', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'LineString'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': '#ffffff', 'line-width': metersWide('w', 0), 'line-opacity': 0.95 } },
      { id: 'rm-draft-dash', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'LineString'],
        paint: { 'line-color': '#ffb020', 'line-width': 2, 'line-dasharray': [3, 2] } },
      { id: 'rm-handles', type: 'circle', source: 'rm-handles',
        paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 13, 3, 18, 7],
                 'circle-color': ['get', 'colour'],
                 'circle-stroke-color': '#ffffff', 'circle-stroke-width': 2 } },
      { id: 'rm-handles-label', type: 'symbol', source: 'rm-handles', minzoom: 17,
        layout: { 'text-field': ['get', 'label'], 'text-font': font, 'text-size': 11,
                  'text-offset': [0, 1.3], 'text-anchor': 'top', 'text-optional': true },
        paint: { 'text-color': '#1d2026', 'text-halo-color': '#ffffff', 'text-halo-width': 1.5 } },
    ];
    layers.forEach(function (layer) { if (!map.getLayer(layer.id)) { map.addLayer(layer); } });
    // Своё полотно — тона асфальта темы: белая лента на ночной карте читалась
    // бы как подсветка, а не как дорога.
    const day = daylight();
    ['rm-lines-body', 'rm-draft-body'].forEach(function (id) {
      map.setPaintProperty(id, 'line-color', day ? '#ffffff' : '#3b3f46');
    });
    ['rm-lines-case', 'rm-draft-case'].forEach(function (id) {
      map.setPaintProperty(id, 'line-color', day ? '#8b8f96' : '#5b6069');
    });
    map.setPaintProperty('rm-handles-label', 'text-color', day ? '#1d2026' : '#e6e9ee');
    map.setPaintProperty('rm-handles-label', 'text-halo-color', day ? '#ffffff' : '#16181c');
    renderEdits();
    renderCandidates();
    renderDrawing();
  }

  // --- Своя работа на карте ------------------------------------------------

  function renderEdits() {
    const locks = [], areas = [], lines = [], handles = [];
    editsInFrame.forEach(function (edit) {
      const state = stateOf(edit);
      const props = edit.props || {};
      const drawn = edit.draw || {};
      if (edit.kind === 'lock') {
        locks.push({ type: 'Feature', properties: { id: edit.id },
                     geometry: { type: 'Polygon', coordinates: [circle(edit.geom, props.radius || 120)] } });
        return;
      }
      if (drawn.shape === 'ring' && Array.isArray(edit.geom) && edit.geom.length >= 3) {
        const ring = edit.geom.concat([edit.geom[0]]);
        areas.push({ type: 'Feature', properties: { id: edit.id, colour: state.colour,
                                                    fill: AREA_FILL[props.area] || '#cfc8bd' },
                     geometry: { type: 'Polygon', coordinates: [ring] } });
      } else if (drawn.shape === 'line' && Array.isArray(edit.geom) && edit.geom.length >= 2) {
        lines.push({ type: 'Feature',
                     properties: { id: edit.id, colour: state.colour,
                                   what: edit.kind === 'geometry' ? 'road' : 'removed',
                                   w: drawn.width || classWidth(drawn.cls || 6) },
                     geometry: { type: 'LineString', coordinates: edit.geom } });
      }
      if (drawn.point) {
        handles.push({ type: 'Feature',
                       properties: { id: edit.id, colour: state.colour, label: editLabel(edit) },
                       geometry: { type: 'Point', coordinates: drawn.point } });
      }
    });
    setSource('rm-locks', locks);
    setSource('rm-areas', areas);
    setSource('rm-lines', lines);
    setSource('rm-handles', handles);
  }

  function renderCandidates() {
    setSource('rm-cands', candidatesOn ? candidatesInFrame.map(function (house, index) {
      return { type: 'Feature', properties: { index: index },
               geometry: { type: 'Polygon', coordinates: [house.points.concat([house.points[0]])] } };
    }) : []);
  }

  // Правки, кандидаты и очередь — на затишье карты, одним поколением: ответ
  // прошлой рамки, пришедший позже, не должен перерисовать нынешнюю.
  function scheduleLoad() {
    clearTimeout(loadTimer);
    loadTimer = setTimeout(reloadEdits, 300);
  }

  function reloadEdits() {
    if (!map) { return Promise.resolve(); }
    if (loadFlight && loadFlight.abort) { loadFlight.abort(); }
    loadFlight = window.AbortController ? new AbortController() : null;
    const signal = loadFlight ? loadFlight.signal : undefined;
    if (map.getZoom() < EDITS_MIN_ZOOM) {
      editsInFrame = [];
      known = {};
      renderEdits();
      renderTodoMessage('Приблизьте карту — правки и работа видны с района.');
      return Promise.resolve();
    }
    const box = frameBox(0.3);
    const edits = get('/api/edits' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      known = {};
      editsInFrame = data.edits || [];
      editsInFrame.forEach(function (edit) { known[edit.id] = edit; });
      renderEdits();
      reloadMine();
    });
    if (candidatesOn && map.getZoom() >= 16) {
      get('/api/candidates' + boxQuery(box), signal).then(function (data) {
        if (!data || data.aborted) { return; }
        candidatesInFrame = data.houses || [];
        renderCandidates();
        hint(candidatesInFrame.length
          ? 'Кандидатов в кадре: ' + candidatesInFrame.length + '. Щёлкните по контуру, чтобы принять.'
          : 'Кандидатов здесь нет — либо всё уже обведено.');
      });
    }
    reloadTodo(signal);
    return edits;
  }

  // --- Мои правки ----------------------------------------------------------
  //
  // «Что я сегодня наделал и как это вернуть» — списком, а не памятью: у
  // каждой правки переход к месту и снять/вернуть одной кнопкой. Снятые тоже
  // здесь, зачёркнутыми, — вернуть можно и их.

  function editLabel(edit) {
    const props = edit.props || {};
    if (edit.kind === 'point') { return POINTS[props.point] || 'Обстановка'; }
    if (edit.kind === 'area') { return AREAS[props.area] || 'Местность'; }
    if (edit.kind === 'geometry') { return className(props.cls) + (props.replace ? ' (поправлена)' : ''); }
    return (NAMES[edit.kind] || edit.kind) + (props.lanes ? ' · ' + props.lanes : '');
  }

  function ago(seconds) {
    const minutes = Math.max(0, Math.round((Date.now() / 1000 - seconds) / 60));
    if (minutes < 1) { return 'только что'; }
    if (minutes < 60) { return minutes + ' мин назад'; }
    const hours = Math.round(minutes / 60);
    if (hours < 24) { return hours + ' ч назад'; }
    return Math.round(hours / 24) + ' дн назад';
  }

  function reloadMine() {
    if (!els.minebox || !els.minebox.open) { return; }
    get('/api/edits/mine').then(function (data) {
      if (data && !data.aborted) { renderMine(data.edits || []); }
    });
  }

  function renderMine(list) {
    els.mine.innerHTML = '';
    if (els.minesum) { els.minesum.textContent = 'Мои правки' + (list.length ? ' · ' + list.length : ''); }
    if (!list.length) { els.mine.appendChild(node('div', 'Своих правок пока нет.', 'muted')); return; }
    list.forEach(function (edit) {
      const gone = edit.status === 3;
      const row = node('div', '', 'mine-row');
      const open = node('button', '#' + edit.id + ' · ' + editLabel(edit) + ' · ' + ago(edit.updated),
                        'todo-row' + (gone ? ' gone' : ''));
      open.title = gone ? 'Снята' : stateOf(edit).what;
      open.addEventListener('click', function () { showEdit(edit); });
      row.appendChild(open);
      row.appendChild(button(gone ? 'Вернуть' : 'Снять', 'act ghost', function () {
        if (gone) { restoreEdit(edit); } else { dropEdit(edit); }
      }));
      els.mine.appendChild(row);
    });
  }

  function showEdit(edit) {
    known[edit.id] = edit;
    const at = (edit.draw && edit.draw.point) || edit.raw;
    if (at) { map.jumpTo({ center: at, zoom: Math.max(map.getZoom(), 18) }); }
    if (edit.status === 3) { hint('#' + edit.id + ' снята. «Вернуть» — поставить её обратно.'); return; }
    setTimeout(function () { select(edit.id); }, 400);
  }

  function restoreEdit(edit) {
    post('/api/edit', Object.assign({}, edit, { status: ACCEPTED })).then(function (result) {
      if (result.error) { hint('Не вернулась: ' + result.error); return; }
      hint('#' + edit.id + ' возвращена.');
      offerUndo('Возвращена #' + edit.id, function () {
        return post('/api/edit/withdraw', { id: result.id, version: result.version });
      });
      reloadEdits();
    });
  }

  function dropEdit(edit) {
    post('/api/edit/withdraw', { id: edit.id, version: edit.version }).then(function (result) {
      if (result.error) { hint(result.error); return; }
      hint('#' + edit.id + ' снята. История не удаляется.');
      offerUndo('Снята #' + edit.id, function () {
        return post('/api/edit', Object.assign({}, edit, { version: edit.version + 1, status: ACCEPTED }));
      });
      if (current && current.id === edit.id) { closeCard(); }
      reloadEdits();
    });
  }

  // --- Очередь работы -----------------------------------------------------

  function renderTodoMessage(text) {
    if (!els.todo) { return; }
    queue = [];
    els.todo.innerHTML = '';
    els.todo.appendChild(node('div', text, 'muted'));
    if (els.worksum) { els.worksum.textContent = 'Здесь работать'; }
  }

  function reloadTodo(signal) {
    if (walking || !els.todo) { renderTodo(); return; }
    if (map.getZoom() < TODO_MIN_ZOOM) {
      renderTodoMessage('Очередь считается вблизи — приблизьте до улиц.');
      return;
    }
    get('/api/todo' + boxQuery(frameBox(0)), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      const drafts = (data.drafts || []).map(function (item) {
        return { title: 'Черновик #' + item.id + ' · ' + (NAMES[item.kind] || item.kind),
                 point: item.point, draft: true, id: item.id };
      });
      const lanes = (data.lanes || []).map(function (item) {
        return { title: (item.name || item.heading) + ' · класс ' + item.cls + ' · ' + item.meters + ' м',
                 point: item.point };
      });
      // Кривые перекрёстки — сразу за черновиками: клякса видна каждому
      // водителю, а недостающие полосы — только на подходе.
      const junctions = (data.junctions || []).map(function (item) {
        return { title: 'Перекрёсток · ' + item.why +
                        (item.legs ? ' · ' + item.legs + ' подходов' : '') +
                        (item.area ? ' · ' + item.area + ' м²' : ''),
                 point: item.point, junction: item };
      });
      queue = drafts.concat(junctions, lanes);
      queueAt = -1;
      renderTodo();
    });
  }

  function renderTodo() {
    if (!els.todo) { return; }
    els.todo.innerHTML = '';
    if (els.worksum) {
      els.worksum.textContent = queue.length
        ? 'Здесь работать · ' + queue.length + (coarse ? '' : '   ( ] дальше, [ назад )')
        : 'В этой рамке размечено всё';
    }
    if (!queue.length) {
      els.todo.appendChild(node('div', 'Отодвиньте карту — работа найдётся рядом.', 'muted'));
      return;
    }
    queue.slice(0, 12).forEach(function (item, index) {
      const row = node('button', item.title, 'todo-row' + (item.draft ? ' draft' : '') +
                                             (item.junction ? ' junction' : '') +
                                             (index === queueAt ? ' on' : ''));
      row.addEventListener('click', function () { goTo(index); });
      els.todo.appendChild(row);
    });
  }

  function goTo(index) {
    if (!queue.length) { return; }
    queueAt = (index + queue.length) % queue.length;
    const item = queue[queueAt];
    walking = true;
    clearTimeout(walkTimer);
    walkTimer = setTimeout(function () { walking = false; }, 1200);
    map.jumpTo({ center: item.point, zoom: Math.max(map.getZoom(), 18) });
    hint(item.title);
    renderTodo();
    if (coarse && els.work) { els.work.open = false; }
    if (item.draft) { setTimeout(function () { select(item.id); }, 500); }
    if (item.junction) { setTimeout(function () { showJunctionCard(item.junction); }, 500); }
  }

  // --- Перекрёсток: контур руками -------------------------------------------

  function showJunctionCard(spot) {
    openCard('Перекрёсток', spot.why + '. Если асфальт на карте кривой — обведите его заново: '
             + 'сборка поставит ваш контур вместо своего.');
    els.card.appendChild(button('Обвести контур', '', function () { startJunction(spot.point); }));
    els.card.appendChild(button('Нормальный', 'ghost', function () {
      post('/api/junction/review', { lat: spot.point[1], lon: spot.point[0] }).then(function (result) {
        if (result.error) { hint(result.error); return; }
        closeCard();
        hint('Отмечен как нормальный — из очереди ушёл.');
        queue = queue.filter(function (item) { return item.junction !== spot; });
        queueAt = Math.min(queueAt, queue.length - 1);
        renderTodo();
      });
    }));
    els.card.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  function startJunction(at) {
    clickTool('[data-area="' + JUNCTION_AREA + '"]');
    if (!takeJunction(map.project(at))) {
      hint('Контура на карте здесь нет — обведите асфальт щелчками, Enter — замкнуть.');
    }
  }

  // Контур узла с карты: рисованный сборкой асфальт под щелчком становится
  // вершинами, которые остаётся потянуть. Обводить развязку с нуля — минута,
  // поправить готовый контур — секунды.
  function takeJunction(point) {
    if (!drawing || drawing.area !== JUNCTION_AREA || drawing.points.length || !map.getLayer('radar-junction')) {
      return false;
    }
    const box = [[point.x - 10, point.y - 10], [point.x + 10, point.y + 10]];
    const at = map.unproject(point);
    let best = null, bestArea = 0;
    map.queryRenderedFeatures(box, { layers: ['radar-junction'] }).forEach(function (feature) {
      const polygons = feature.geometry.type === 'Polygon' ? [feature.geometry.coordinates]
                     : feature.geometry.type === 'MultiPolygon' ? feature.geometry.coordinates : [];
      polygons.forEach(function (polygon) {
        const ring = polygon[0];
        const size = ringArea(ring);
        const inside = pointInRing([at.lng, at.lat], ring);
        if ((inside ? size * 10 : size) > bestArea) { bestArea = inside ? size * 10 : size; best = ring; }
      });
    });
    if (!best) { return false; }
    let ring = best.slice(0, best.length - 1);
    let tolerance = 1.0;
    let simple = simplifyRing(ring, tolerance);
    while (simple.length > 40 && tolerance < 8) { tolerance *= 1.6; simple = simplifyRing(ring, tolerance); }
    drawing.points = simple;
    drawing.joins = simple.map(function () { return []; });
    renderDrawing();
    hint('Контур взят с карты: тяните вершины, середины — добавить, Delete — убрать, Enter — сохранить.');
    return true;
  }

  function ringArea(ring) {
    const k = Math.cos(ring[0][1] * Math.PI / 180) * 111320;
    let total = 0;
    for (let i = 0; i < ring.length; i++) {
      const a = ring[i], b = ring[(i + 1) % ring.length];
      total += a[0] * k * b[1] * 111320 - b[0] * k * a[1] * 111320;
    }
    return Math.abs(total / 2);
  }

  function pointInRing(p, ring) {
    let inside = false;
    for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
      const a = ring[i], b = ring[j];
      if ((a[1] > p[1]) !== (b[1] > p[1]) &&
          p[0] < (b[0] - a[0]) * (p[1] - a[1]) / (b[1] - a[1]) + a[0]) { inside = !inside; }
    }
    return inside;
  }

  // Упрощение по Дугласу — Пекеру в метрах: тайловый контур несёт вершину на
  // каждый метр дуги, а тянуть их по одной никто не станет.
  function simplifyRing(ring, meters) {
    if (ring.length <= 4) { return ring.slice(); }
    const k = Math.cos(ring[0][1] * Math.PI / 180);
    function gap(p, a, b) {
      const ax = a[0] * k, ay = a[1], bx = b[0] * k, by = b[1], px = p[0] * k, py = p[1];
      const dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
      const t = len ? Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len)) : 0;
      return Math.hypot(px - (ax + t * dx), py - (ay + t * dy)) * 111320;
    }
    function walk(points) {
      let far = 0, at = 0;
      for (let i = 1; i < points.length - 1; i++) {
        const d = gap(points[i], points[0], points[points.length - 1]);
        if (d > far) { far = d; at = i; }
      }
      if (far <= meters) { return [points[0], points[points.length - 1]]; }
      return walk(points.slice(0, at + 1)).slice(0, -1).concat(walk(points.slice(at)));
    }
    // Кольцо режем в самой дальней от первой вершине — иначе обе половины
    // начинались бы в одной точке и упрощение схлопнуло бы контур.
    let split = 1, far = 0;
    for (let i = 1; i < ring.length; i++) {
      const d = metersApart(ring[0], ring[i]);
      if (d > far) { far = d; split = i; }
    }
    const one = walk(ring.slice(0, split + 1));
    const two = walk(ring.slice(split).concat([ring[0]]));
    return one.slice(0, -1).concat(two.slice(0, -1));
  }

  function selfCrossing(ring) {
    function orient(a, b, c) {
      const v = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
      return v > 0 ? 1 : (v < 0 ? -1 : 0);
    }
    const n = ring.length;
    for (let i = 0; i < n; i++) {
      for (let j = i + 2; j < n; j++) {
        if (i === 0 && j === n - 1) { continue; }
        const a = ring[i], b = ring[(i + 1) % n], c = ring[j], d = ring[(j + 1) % n];
        if (orient(a, b, c) * orient(a, b, d) < 0 && orient(c, d, a) * orient(c, d, b) < 0) { return true; }
      }
    }
    return false;
  }

  // --- Магнит и выбор дороги ---------------------------------------------

  function snapAt(ll, extra) {
    return post('/api/snap', Object.assign({ lat: ll[1], lon: ll[0], touch: coarse }, extra || {}));
  }

  function signature(candidates) {
    return candidates.map(function (c) { return c.cls + ':' + c.name; }).join('|');
  }

  function clearPicks() {
    pickShown = false;
    setSource('rm-picks', []);
  }

  function place(ll, existing) {
    snapAt(ll).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { place(ll, existing); }); return; }
      const list = snap.candidates || [];
      if (!list.length) { hint('Вне дороги. Щёлкните по проезжей части.'); return; }
      if (kind === 'select' && !existing) {
        if (snap.ambiguous) { offerChoice(ll, list, snap, existing, signature(list)); return; }
        askReshape(list[0]);
        return;
      }
      if (!snap.ambiguous) { adopt(ll, list[0], snap, existing, null); return; }
      const key = signature(list);
      if (remembered[key] !== undefined && list[remembered[key]]) {
        adopt(ll, list[remembered[key]], snap, existing, 'память');
        return;
      }
      offerChoice(ll, list, snap, existing, key);
    });
  }

  // Обе дороги на карте разными цветами и выбор из двух-трёх строк: там, где
  // магнит не имеет права решать сам, отвечает человек.
  function offerChoice(ll, list, snap, existing, key) {
    const colours = ['#1a9fc0', '#e08a00', '#e5484d'];
    pickShown = true;
    setSource('rm-picks', list.map(function (candidate, index) {
      return { type: 'Feature', properties: { colour: colours[index], index: index },
               geometry: { type: 'LineString', coordinates: candidate.points } };
    }));
    openCard('Какая дорога?', 'Две проезжие части рядом. Магнит не выбирает за вас — '
             + 'выбор запомнится до конца сеанса.');
    list.forEach(function (candidate, index) {
      const pick = button((index + 1) + ' · класс ' + candidate.cls +
                          (candidate.name ? ' · ' + candidate.name : '') +
                          ' · ' + candidate.meters + ' м', 'pick', function () {
        remembered[key] = index;
        adopt(ll, candidate, snap, existing, 'выбор');
      });
      pick.style.borderColor = colours[index];
      els.card.appendChild(pick);
    });
    els.card.appendChild(button('Отмена', 'ghost', closeCard));
    pickShown = list;
    hint('Выберите дорогу: 1–' + list.length + ' или щелчок по цветной линии.');
    pickHandler = function (index) {
      remembered[key] = index;
      adopt(ll, list[index], snap, existing, 'выбор');
    };
  }
  let pickHandler = null;

  function adopt(ll, candidate, snap, existing, source) {
    clearPicks();
    if (kind === 'select' && !existing) { askReshape(candidate); return; }
    hint(source === 'память'
      ? 'Сторона выбрана как в прошлый раз. Esc — выбрать другую.'
      : 'Класс ' + candidate.cls + (candidate.name ? ' · ' + candidate.name : '') +
        ' · ' + candidate.meters + ' м от щелчка.');
    current = existing ? Object.assign({}, existing) : { kind: kind, props: {}, note: '' };
    current.raw = ll;
    current.geom = candidate.point;
    current.anchor = candidate.anchor;
    current.fingerprint = snap.fingerprint;
    setSource('rm-sel', [{ type: 'Feature', properties: {},
                           geometry: { type: 'LineString', coordinates: candidate.points } }]);
    showLanesCard(candidate.anchor, candidate);
    attachDragger();
  }

  // Перетаскивание выбранной правки: магнит работает так же, как при щелчке.
  function attachDragger() {
    if (dragger) { dragger.remove(); }
    const element = node('div', '', 'handle pin');
    element.title = 'Тянуть — переставить';
    dragger = new maplibregl.Marker({ element: element, draggable: true })
      .setLngLat(current.geom).addTo(map);
    dragger.on('dragend', function () {
      const at = dragger.getLngLat();
      place([at.lng, at.lat], current);
    });
  }

  // --- Карточка полос, направлений, разворота -----------------------------

  function showLanesCard(anchor, road) {
    const where = anchor
      ? 'Класс ' + anchor.cls + (anchor.name ? ' · ' + anchor.name : '') + ' · азимут ' + anchor.bearing + '°'
      : 'Вне дороги';
    openCard(NAMES[current.kind] || current.kind, where);
    if (road && road.lanes) {
      els.card.appendChild(node('div', 'Сейчас на карте: ' + road.lanes + ' полос · ' + road.width + ' м', 'muted'));
    }
    const lanes = field('Полос всего', 'number', (current.props && current.props.lanes) || '');
    els.card.appendChild(lanes.label);
    let turnPickers = [];
    const turnRow = node('div', '', 'turnrow');
    function drawTurns() {
      const count = Math.max(0, Math.min(8, parseInt(lanes.input.value, 10) || 0));
      const before = turnPickers.map(function (p) { return p.value; });
      const saved = ((current.props && current.props.turns) || '').split('|');
      turnRow.innerHTML = '';
      turnPickers = [];
      for (let i = 0; i < count; i += 1) {
        const pick = picker('', TURNS, before[i] || saved[i] || 'through').input;
        pick.title = 'Полоса ' + (i + 1) + ' слева';
        turnRow.appendChild(pick);
        turnPickers.push(pick);
      }
    }
    function turnsNow() {
      return current.kind === 'turn_lanes'
        ? turnPickers.map(function (p) { return p.value; }).join('|') : null;
    }
    if (current.kind === 'turn_lanes') {
      els.card.appendChild(node('div', 'Направления, слева направо по ходу', 'muted'));
      els.card.appendChild(turnRow);
      lanes.input.addEventListener('input', drawTurns);
      drawTurns();
    }
    const note = field('Почему', 'text', current.note || '');
    els.card.appendChild(note.label);
    function save() { commitLanes(parseInt(lanes.input.value, 10), note.input.value, turnsNow()); }
    // Enter в поле полос СОХРАНЯЕТ: число уже введено, других вопросов нет.
    [lanes.input, note.input].forEach(function (input) {
      input.addEventListener('keydown', function (e) {
        if (e.key === 'Enter') { e.preventDefault(); save(); }
      });
    });
    els.card.appendChild(button(current.id ? 'Сохранить' : 'Принять', '', save));
    // Полосы — свойство УЛИЦЫ, а не куска: сто длинных улиц — это 808 правок
    // поштучно и 100 целиком.
    if (!current.id && current.kind === 'lanes' && current.raw) {
      const whole = button('На всю улицу', 'ghost', function () {
        const count = parseInt(lanes.input.value, 10);
        if (!(count >= 1 && count <= 15)) { hint('Полос от 1 до 15.'); return; }
        whole.disabled = true;
        const at = current.raw;
        post('/api/edit/street', { lat: at[1], lon: at[0], lanes: count }).then(function (result) {
          whole.disabled = false;
          if (result.error) { problem('Улица НЕ размечена: ' + result.error, at, null); return; }
          closeCard();
          hint('«' + (result.name || 'улица') + '»: размечено кусков ' + result.made + ' из ' +
               result.pieces + (result.failed ? ' · не село ' + result.failed : '') +
               '. Публикует владелец со своей машины.');
          reloadEdits();
        });
      });
      els.card.appendChild(whole);
    }
    if (current.id) { els.card.appendChild(button('Снять', 'ghost', withdrawCurrent)); }
    els.card.appendChild(button('Отмена', 'ghost', closeCard));
    els.card.appendChild(node('div', current.id ? 'Enter — сохранить · Delete — снять · Esc — закрыть'
                                                : 'Введите число и Enter · Esc — закрыть', 'muted keys'));
    lanes.input.focus();
    lanes.input.select();
  }

  function commitLanes(lanes, note, turns) {
    if (!(lanes >= 1 && lanes <= 15)) { hint('Полос от 1 до 15.'); return; }
    const before = current.id ? known[current.id] : null;
    const props = { lanes: lanes };
    if (turns) { props.turns = turns; }
    const payload = { kind: current.kind, geom: current.geom, raw: current.raw,
                      anchor: current.anchor, fingerprint: current.fingerprint,
                      props: props, note: note || '', status: ACCEPTED };
    if (current.id) { payload.id = current.id; payload.version = current.version; }
    const at = current.geom;
    post('/api/edit', payload).then(function (result) {
      if (result.error) { problem('НЕ сохранено: ' + result.error, at, null); return; }
      closeCard();
      hint('Принято. Публикует владелец со своей машины.');
      walking = false;
      if (before) {
        offerUndo('Правка #' + result.id, function () {
          return post('/api/edit', Object.assign({}, before, { id: result.id, version: result.version,
                                                              status: before.status }));
        });
      } else {
        offerUndo(NAMES[payload.kind] + ' · ' + lanes, function () {
          return post('/api/edit/withdraw', { id: result.id, version: result.version });
        });
      }
      reloadEdits();
    });
  }

  function withdrawCurrent() {
    if (!current || !current.id) { return; }
    const snapshot = known[current.id];
    const id = current.id, version = current.version;
    post('/api/edit/withdraw', { id: id, version: version }).then(function (result) {
      if (result.error) { hint(result.error); return; }
      closeCard();
      cancelDrawing(true);
      hint('Снято. История не удаляется.');
      if (snapshot) {
        offerUndo('Снята правка #' + id, function () {
          return post('/api/edit', Object.assign({}, snapshot, { id: id, version: version + 1,
                                                                status: ACCEPTED }));
        });
      }
      reloadEdits();
    });
  }

  // --- Обстановка и размеченная область -----------------------------------

  function placePoint(ll, code) {
    snapAt(ll, { preferNode: code === 1 || code === 3 }).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { placePoint(ll, code); }); return; }
      if (!snap.onRoad) { hint('Вне дороги. Обстановка ставится на проезжей части.'); return; }
      post('/api/edit', { kind: 'point', geom: snap.point, raw: ll, anchor: snap.anchor,
                          fingerprint: snap.fingerprint, props: { point: code },
                          status: ACCEPTED }).then(function (result) {
        if (result.error) {
          problem(POINTS[code] + ' НЕ поставлен: ' + result.error, ll,
                  function () { placePoint(ll, code); });
          return;
        }
        hint(POINTS[code] + ' поставлен. Публикует владелец со своей машины.');
        offerUndo(POINTS[code], function () {
          return post('/api/edit/withdraw', { id: result.id, version: result.version });
        });
        walking = false;
        reloadEdits();
      });
    });
  }

  function markArea(ll) {
    post('/api/edit', { kind: 'lock', geom: ll, raw: ll, props: { radius: 120 },
                        status: ACCEPTED }).then(function (result) {
      if (result.error) { problem(result.error, ll, function () { markArea(ll); }); return; }
      hint('Область размечена: автоматика здесь больше ничего не двигает.');
      offerUndo('Размеченная область', function () {
        return post('/api/edit/withdraw', { id: result.id, version: result.version });
      });
      walking = false;
      reloadEdits();
    });
  }

  // --- Правки маршрута ----------------------------------------------------

  function placeRoute(ll) {
    current = { kind: kind, geom: ll, raw: ll, props: {}, note: '' };
    if (kind === 'turn_ban') {
      const pad = 0.0006;
      roadsAround([ll[1] - pad, ll[0] - pad, ll[1] + pad, ll[0] + pad]).then(function (roads) {
        const arms = armsAt(ll, roads);
        if (arms.length < 3) {
          hint('Щёлкните в центр перекрёстка: здесь видно меньше трёх ветвей.');
          current = null;
          return;
        }
        current.arms = arms;
        showRouteCard();
      });
      return;
    }
    if (kind === 'unbarrier') { showRouteCard(); return; }
    snapAt(ll).then(function (snap) {
      if (!snap.onRoad || !snap.anchor) {
        hint('Вне дороги или две дороги рядом — щёлкните точнее по нужной улице.');
        current = null;
        return;
      }
      current.geom = snap.point;
      current.anchor = snap.anchor;
      current.props = { bearing: snap.anchor.bearing };
      showRouteCard();
    });
  }

  function showRouteCard() {
    const props = current.props || {};
    openCard(NAMES[current.kind] || current.kind, 'В граф маршрутов, не в тайлы. Опору в OSM найдёт '
             + 'еженедельная сборка; неоднозначно — правка подождёт проверки.');
    let fields = {};
    if (current.kind === 'turn_ban') {
      const arms = current.arms || [];
      const options = arms.map(function (b) { return [Math.round(b), compass(b) + ' (' + Math.round(b) + '°)']; });
      const fromArm = props.from_bearing !== undefined ? Math.round((props.from_bearing + 180) % 360) : null;
      const from = picker('Откуда едут (ветвь подхода)', options.length ? options : [[fromArm, compass(fromArm)]], fromArm);
      const to = picker('Куда нельзя (ветвь выезда)',
                        options.length ? options : [[props.to_bearing, compass(props.to_bearing)]], props.to_bearing);
      const restriction = picker('Запрет', RESTRICTIONS, props.restriction || 'no_left_turn');
      function guess() {
        restriction.input.value = turnKind(Number(from.input.value), Number(to.input.value));
      }
      from.input.addEventListener('change', guess);
      to.input.addEventListener('change', guess);
      [from, to, restriction].forEach(function (f) { els.card.appendChild(f.label); });
      if (!current.id && arms.length > 1) { to.input.value = String(Math.round(arms[1])); guess(); }
      fields = { from: from, to: to, restriction: restriction };
    } else if (current.kind === 'no_entry' || current.kind === 'oneway') {
      const b = Math.round(props.bearing || 0);
      const back = (b + 180) % 360;
      fields.bearing = picker(current.kind === 'no_entry' ? 'Въезд запрещён в сторону' : 'Едут только в сторону',
                              [[b, compass(b) + ' (' + b + '°)'], [back, compass(back) + ' (' + back + '°)']], b);
      els.card.appendChild(fields.bearing.label);
      els.card.appendChild(node('div', current.kind === 'no_entry'
        ? 'Квартал от перекрёстка у знака до следующего станет односторонним — выезд остаётся.'
        : 'Квартал улицы до ближайших перекрёстков станет односторонним.', 'muted'));
    } else {
      els.card.appendChild(node('div', 'Ближайший барьер (до 15 м), который перекрывает проезд, '
        + 'будет снят в графе: бордюр на оси, «barrier=yes» посреди улицы.', 'muted'));
    }
    const evidence = picker('Чем проверено', EVIDENCE, props.evidence || 'survey');
    els.card.appendChild(evidence.label);
    els.card.appendChild(node('div', 'По Яндексу — только в наш граф: в OSM такую правку не отдают.', 'muted'));
    const note = field('Почему', 'text', current.note || '');
    els.card.appendChild(note.label);
    els.card.appendChild(button(current.id ? 'Сохранить' : 'Принять', '', function () {
      const out = { evidence: evidence.input.value };
      if (fields.from) {
        const fromArm = Number(fields.from.input.value), toArm = Number(fields.to.input.value);
        if (fromArm === toArm && fields.restriction.input.value !== 'no_u_turn') {
          hint('Подход и выезд — одна ветвь: это разворот.');
          return;
        }
        out.from_bearing = (fromArm + 180) % 360;
        out.to_bearing = toArm;
        out.restriction = fields.restriction.input.value;
      }
      if (fields.bearing) { out.bearing = Number(fields.bearing.input.value); }
      commitRoute(out, note.input.value);
    }));
    if (current.id) { els.card.appendChild(button('Снять', 'ghost', withdrawCurrent)); }
    els.card.appendChild(button('Отмена', 'ghost', closeCard));
  }

  function commitRoute(props, note) {
    const kept = current.props || {};
    if (kept.path) { props.path = kept.path; props.path_at = kept.path_at; props.junction = kept.junction; }
    const payload = { kind: current.kind, geom: current.geom, raw: current.raw,
                      anchor: current.anchor || null, props: props, note: note || '', status: ACCEPTED };
    if (current.id) { payload.id = current.id; payload.version = current.version; }
    post('/api/edit', payload).then(function (result) {
      if (result.error) { hint(result.error); return; }
      closeCard();
      hint('Принято. В граф маршрутов — со следующей еженедельной сборкой.');
      offerUndo(NAMES[payload.kind], function () {
        return post('/api/edit/withdraw', { id: result.id, version: result.version });
      });
      reloadEdits();
    });
  }

  // --- Взять улицу: поправить, назвать, убрать ---------------------------

  // Геометрия копируется в рисовалку как есть; при сохранении старая уходит —
  // поправивший улицу ждёт, что на карте останется ОДНА дорога, а не две.
  function askReshape(road) {
    const points = road.points.map(function (p) { return [p[0], p[1]]; });
    drawing = { points: points, cls: road.cls, replace: true, lanes: road.lanes,
                oneWay: road.oneWay, joined: {}, joins: points.map(function () { return []; }) };
    chosenVertex = -1;
    renderDrawing();
    // Соседи по узлам — отдельным запросом маленькой рамкой: за общий конец
    // держатся другие улицы, и сдвинуть узел без них значит разорвать
    // перекрёсток молча.
    roadsAround(boxAround(points, 0.0002)).then(function (roads) {
      if (!drawing || drawing.points !== points) { return; }
      drawing.joins = points.map(function (p) { return heldAt(p, road.points, roads); });
      renderDrawing();
      const nodes = drawing.joins.filter(function (j) { return j.length; }).length;
      hint('Тяни вершины · середину отрезка — добавить · Enter — сохранить'
           + (nodes ? ' · узлов ' + nodes + ': соседние улицы поедут вместе' : ''));
    });
    openCard('Дорога класса ' + road.cls, (road.name || 'без имени') + ' · ' + road.lanes +
             ' полос · ' + road.width + ' м');
    const why = picker('Если убрать — почему', REMOVE_WHYS.map(function (t) { return [t, t]; }), REMOVE_WHYS[0]);
    els.card.appendChild(why.label);
    const title = field('Название (пусто — не менять)', 'text', road.name || '');
    els.card.appendChild(title.label);
    els.card.appendChild(button('Назвать', '', function () {
      const text = title.input.value.trim();
      if (!text) { hint('Введите название.'); return; }
      post('/api/edit', { kind: 'name', geom: road.points[Math.floor(road.points.length / 2)],
                          raw: road.points[0], props: { name: text }, status: ACCEPTED })
        .then(function (result) {
          if (result.error) { hint(result.error); return; }
          cancelDrawing(true);
          closeCard();
          hint('Название сохранено: ' + text);
          offerUndo('Название · ' + text, function () {
            return post('/api/edit/withdraw', { id: result.id, version: result.version });
          });
          reloadEdits();
        });
    }));
    els.card.appendChild(button('Сохранить геометрию', '', finishDrawing));
    els.card.appendChild(button('Убрать дорогу', 'ghost', function () {
      post('/api/edit', { kind: 'remove', geom: road.points, raw: road.points[0],
                          props: { why: why.input.value, cls: road.cls }, status: ACCEPTED })
        .then(function (result) {
          if (result.error) { hint(result.error); return; }
          cancelDrawing(true);
          closeCard();
          hint('Дорога убрана. С карты она уйдёт после публикации.');
          offerUndo('Убрана дорога класса ' + road.cls, function () {
            return post('/api/edit/withdraw', { id: result.id, version: result.version });
          });
          reloadEdits();
        });
    }));
    els.card.appendChild(button('Отмена', 'ghost', function () { cancelDrawing(true); closeCard(); }));
  }

  function heldAt(point, own, roads) {
    const out = [];
    roads.forEach(function (road) {
      if (sameLine(road.points, own)) { return; }
      road.points.forEach(function (p, at) {
        if (metersApart(p, point) <= JOIN_METERS) { out.push({ road: road, at: at }); }
      });
    });
    return out;
  }

  function sameLine(a, b) {
    if (a.length !== b.length) { return false; }
    for (let i = 0; i < a.length; i++) {
      if (a[i][0] !== b[i][0] || a[i][1] !== b[i][1]) { return false; }
    }
    return true;
  }

  function heldCopy(road) {
    const key = road.points.map(function (p) { return p[0] + ',' + p[1]; }).join(';');
    if (!drawing.joined[key]) {
      drawing.joined[key] = { cls: road.cls, oneWay: road.oneWay, name: road.name,
                              points: road.points.map(function (p) { return [p[0], p[1]]; }) };
    }
    return drawing.joined[key];
  }

  // Подвинуть узел: вершина едет, и с ней ВСЕ, кто за неё держится.
  function weld(index, to) {
    (drawing.joins[index] || []).forEach(function (hold) {
      heldCopy(hold.road).points[hold.at] = [to[0], to[1]];
    });
    drawing.points[index] = [to[0], to[1]];
  }

  // --- Рисование дороги и контура ------------------------------------------

  function startDrawing(cls, areaCode) {
    closeCard();
    drawing = { points: [], cls: cls, area: areaCode || 0, joined: {}, joins: [] };
    hint(areaCode === JUNCTION_AREA
      ? 'Щелчок по перекрёстку — взять его контур с карты; по пустому месту — обводить с нуля.'
      : areaCode
      ? 'Обведите контур: щелчок — вершина, Enter — замкнуть, Esc — отменить.'
      : 'Щелчок — вершина, Enter — закончить, Backspace — снять последнюю, Esc — отменить.');
    renderDrawing();
  }

  // Инструмент НЕ сбрасывается после одного объекта: дома и улицы рисуют
  // подряд, и возвращаться к плитке за каждой следующей значит платить
  // щелчком за каждую. Без этого следующий щелчок уходил в «полосы».
  function keepTool(cls, area) {
    drawing = { points: [], cls: cls, area: area || 0, joined: {}, joins: [] };
  }

  function cancelDrawing(quiet) {
    drawing = null;
    chosenVertex = -1;
    lastAttach = null;
    renderDrawing();
    if (!quiet) { hint('Рисование отменено.'); }
  }

  function handle(cls, at, title) {
    const element = node('div', '', 'handle ' + cls);
    element.title = title;
    // Щелчок по ручке — не щелчок по карте: иначе каждая попытка взять
    // вершину ставила бы новую.
    element.addEventListener('click', function (e) { e.stopPropagation(); });
    const marker = new maplibregl.Marker({ element: element, draggable: true }).setLngLat(at).addTo(map);
    drawMarkers.push(marker);
    return marker;
  }

  function renderDrawing() {
    drawMarkers.forEach(function (marker) { marker.remove(); });
    drawMarkers = [];
    if (!map) { return; }
    if (!drawing || !drawing.points.length) {
      setSource('rm-draft', []);
      setSource('rm-held', []);
      return;
    }
    setSource('rm-held', Object.keys(drawing.joined || {}).map(function (key) {
      return { type: 'Feature', properties: {},
               geometry: { type: 'LineString', coordinates: drawing.joined[key].points } };
    }));
    const features = [];
    if (drawing.points.length >= 2) {
      if (drawing.area) {
        features.push({ type: 'Feature', properties: {},
                        geometry: { type: 'Polygon',
                                    coordinates: [drawing.points.concat([drawing.points[0]])] } });
      } else {
        features.push({ type: 'Feature', properties: { w: classWidth(drawing.cls, drawing.lanes) },
                        geometry: { type: 'LineString', coordinates: drawing.points } });
      }
    }
    setSource('rm-draft', features);

    // Вершины ТЯНУТСЯ: диалог «изменить точку №3» объяснять пришлось бы, а
    // перетаскивание — нет. Щелчок выбирает вершину, Delete её убирает.
    drawing.points.forEach(function (point, index) {
      const held = (drawing.joins[index] || []).length;
      const marker = handle((held ? 'node' : '') + (index === chosenVertex ? ' on' : ''), point,
        held ? 'Узел · за него держатся ещё ' + held + ' · поедут вместе'
             : 'Вершина ' + (index + 1) + ' · Delete — убрать');
      marker.getElement().addEventListener('click', function () {
        chosenVertex = index;
        hint('Вершина ' + (index + 1) + ' выбрана · Delete — убрать');
        renderDrawing();
      });
      marker.on('dragend', function () {
        const at = marker.getLngLat();
        weld(index, [at.lng, at.lat]);
        renderDrawing();
      });
    });
    // Середины отрезков: потянул — там появилась вершина.
    for (let i = 1; i < drawing.points.length; i++) {
      const a = drawing.points[i - 1], b = drawing.points[i];
      const marker = handle('mid', [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2], 'Потянуть — добавить вершину');
      marker.on('dragend', (function (at) {
        return function () {
          const to = marker.getLngLat();
          drawing.points.splice(at, 0, [to.lng, to.lat]);
          drawing.joins.splice(at, 0, []);
          renderDrawing();
        };
      })(i));
    }
    // Ручка переноса всей линии — отдельной точкой: таскать саму линию значило
    // бы отобрать у карты панораму, самое частое движение в работе.
    if (drawing.points.length >= 2) {
      const first = drawing.points[0], last = drawing.points[drawing.points.length - 1];
      const marker = handle('move', [(first[0] + last[0]) / 2, (first[1] + last[1]) / 2],
                            'Потянуть — перенести всю дорогу');
      let from = null;
      marker.on('dragstart', function () { const p = marker.getLngLat(); from = [p.lng, p.lat]; });
      marker.on('dragend', function () {
        const to = marker.getLngLat();
        const dLon = to.lng - from[0], dLat = to.lat - from[1];
        drawing.points.forEach(function (p, index) { weld(index, [p[0] + dLon, p[1] + dLat]); });
        renderDrawing();
      });
    }
    hint((drawing.area ? AREAS[drawing.area] : className(drawing.cls)) + ' · вершин ' +
         drawing.points.length + ' · ' + drawnMeters(drawing.points) + ' м · Enter — готово');
  }

  // Прилипают только КОНЦЫ линии: дорога, нарисованная рядом с существующей,
  // а не в неё, — тупик; середину притягивать нельзя — съезд не нарисовать.
  function attachEnd(ll) {
    return snapAt(ll).then(function (snap) {
      const near = (snap.candidates || [])[0];
      if (near && !snap.ambiguous && near.meters <= ATTACH_METERS) {
        lastAttach = { at: ll, to: near.point };
        hint('Конец примкнул к «' + (near.name || 'дороге класса ' + near.cls) + '», ' +
             near.meters + ' м · Ctrl+D — не примыкать');
        return near.point;
      }
      lastAttach = null;
      return ll;
    }, function () { lastAttach = null; return ll; });
  }

  function detachEnd() {
    if (!lastAttach || !drawing || !drawing.points.length) {
      hint('Нечего откреплять: последний конец никуда не примыкал.');
      return;
    }
    const stuck = lastAttach;
    for (let i = drawing.points.length - 1; i >= 0; i--) {
      const p = drawing.points[i];
      if (p[0] === stuck.to[0] && p[1] === stuck.to[1]) {
        drawing.points[i] = [stuck.at[0], stuck.at[1]];
        lastAttach = null;
        renderDrawing();
        hint('Конец откреплён и стоит там, где вы его поставили.');
        return;
      }
    }
    hint('Этот конец уже подвинули — откреплять нечего.');
  }

  function addVertex(ll) {
    if (drawing.points.length === 0 && !drawing.area) {
      attachEnd(ll).then(function (point) {
        if (!drawing) { return; }
        drawing.points.push(point);
        drawing.joins.push([]);
        renderDrawing();
      });
      return;
    }
    drawing.points.push(ll);
    drawing.joins.push([]);
    renderDrawing();
  }

  function finishDrawing() {
    if (drawing && drawing.area) {
      if (drawing.points.length < 3) { hint('Для контура нужно хотя бы три вершины.'); return; }
      if (selfCrossing(drawing.points)) {
        hint('Контур пересекает сам себя — переставьте вершины, потом Enter.');
        return;
      }
      const ring = drawing.points.slice();
      const code = drawing.area;
      cancelDrawing(true);
      keepTool(6, code);
      saveArea(ring, code, null);
      return;
    }
    if (!drawing || drawing.points.length < 2) { hint('Нужно хотя бы две вершины.'); return; }
    const cls = drawing.cls;
    const was = drawing;
    const last = drawing.points[drawing.points.length - 1];
    // Последнюю вершину притягиваем на выходе: пока рисуешь, неизвестно,
    // какая из них последняя.
    attachEnd(last).then(function (point) {
      const points = was.points.slice(0, -1).concat([point]);
      cancelDrawing(true);
      if (was.editId) {
        const edit = known[was.editId];
        current = { id: edit.id, version: edit.version, kind: 'geometry', geom: points,
                    raw: points[0], props: Object.assign({}, edit.props), note: edit.note || '' };
        saveRoad(points, edit.props.cls || cls, was, current.props);
        return;
      }
      if (!was.replace) { keepTool(cls, 0); }
      current = { kind: 'geometry', geom: points, raw: points[0], props: { cls: cls }, note: '' };
      // Сохраняем СРАЗУ: класс выбран в палитре, причина следует из ситуации,
      // полосы — по классу. Уточнение — после и по желанию.
      saveRoad(points, cls, was, { cls: cls, oneway: false, bridge: false,
                                   why: was.replace ? 'OSM неверен' : 'нет в OSM' });
    });
  }

  function saveArea(ring, code, existing) {
    const payload = { kind: 'area', geom: ring, raw: ring[0],
                      props: Object.assign({}, existing ? existing.props : {}, { area: code }),
                      status: ACCEPTED };
    if (existing) { payload.id = existing.id; payload.version = existing.version; }
    post('/api/edit', payload).then(function (result) {
      if (result.error) {
        problem(AREAS[code] + ' НЕ сохранён: ' + result.error, ring[0],
                function () { saveArea(ring, code, existing); });
        return;
      }
      hint(AREAS[code] + (existing ? ' поправлен.' : ' обведён. Публикует владелец со своей машины.'));
      if (code === HOUSE_AREA && !existing) {
        offerRefine(AREAS[code] + ' обведён · адрес?', function () { askAddress(result, ring); },
          function () { return post('/api/edit/withdraw', { id: result.id, version: result.version }); });
      } else if (!existing) {
        offerUndo(AREAS[code], function () {
          return post('/api/edit/withdraw', { id: result.id, version: result.version });
        });
      }
      walking = false;
      reloadEdits();
    });
  }

  // Адрес нарисованного дома едет в тот же адресный файл, что и адреса из OSM:
  // дом обязан находиться поиском так же, как пришедший из экстракта.
  function askAddress(made, ring, props) {
    openCard('Адрес дома', 'Без адреса дом всё равно будет на карте — просто его не найдёт поиск.');
    const street = field('Улица', 'text', (props && props.street) || '');
    const house = field('Номер', 'text', (props && props.house) || '');
    els.card.appendChild(street.label);
    els.card.appendChild(house.label);
    els.card.appendChild(button('Сохранить адрес', '', function () {
      const name = street.input.value.trim(), number = house.input.value.trim();
      if (!name || !number) { hint('Нужны и улица, и номер.'); return; }
      post('/api/edit', { id: made.id, version: made.version, kind: 'area', geom: ring, raw: ring[0],
                          props: Object.assign({}, props || {}, { area: HOUSE_AREA, street: name, house: number }),
                          status: ACCEPTED }).then(function (result) {
        if (result.error) { hint(result.error); return; }
        closeCard();
        hint('Адрес сохранён: ' + name + ', ' + number);
        reloadEdits();
      });
    }));
    els.card.appendChild(button('Без адреса', 'ghost', closeCard));
  }

  function saveRoad(points, cls, was, props) {
    const held = Object.keys((was && was.joined) || {});
    if (was && was.replace) { props.replace = true; }
    current.props = props;
    current.status = ACCEPTED;
    const payload = current;
    post('/api/edit', payload).then(function (result) {
      if (result.error) {
        // Геометрия стоила десятка щелчков — терять её из-за обрыва нельзя.
        problem('Дорога НЕ сохранена: ' + result.error, points[0],
                function () { current = payload; saveRoad(points, cls, was, props); });
        return;
      }
      const also = held.map(function (key) {
        const road = was.joined[key];
        return post('/api/edit', { kind: 'geometry', geom: road.points, raw: road.points[0],
                                   props: { cls: road.cls, oneway: !!road.oneWay, bridge: false,
                                            why: 'OSM неверен', replace: true },
                                   status: ACCEPTED });
      });
      Promise.all(also).then(function (results) {
        const made = [result].concat(results.filter(function (r) { return r && !r.error; }));
        const lost = results.filter(function (r) { return !r || r.error; });
        closeCard();
        hint(lost.length
          ? className(cls) + ' сохранён, но ' + lost.length + ' соседних по узлу не сохранились. Проверьте перекрёсток.'
          : className(cls) + ' · ' + drawnMeters(points) + ' м · сохранено' +
            (made.length > 1 ? ', с узлами: ' + made.length : '') + '. Публикует владелец со своей машины.');
        if (payload.id) { reloadEdits(); return; }
        offerRefine(className(cls) + ' · ' + drawnMeters(points) + ' м',
          function () { refineRoad(result, points, cls, props); },
          function () {
            return Promise.all(made.map(function (item) {
              return post('/api/edit/withdraw', { id: item.id, version: item.version });
            }));
          });
        walking = false;
        reloadEdits();
      });
    });
  }

  function refineRoad(result, points, cls, props) {
    current = { id: result.id, version: result.version, kind: 'geometry', geom: points,
                raw: points[0], props: props, note: '' };
    showRoadCard(points, cls, props);
  }

  function showRoadCard(points, cls, filled) {
    const known2 = filled || {};
    const reshaping = !!known2.replace;
    openCard(className(cls) + ' · уточнить',
             'Дорога уже сохранена. Здесь — то, что нужно редко: полосы, односторонняя, мост.');
    if (reshaping) { els.card.appendChild(node('div', 'Старая линия уйдёт с карты при публикации.', 'muted')); }
    els.card.appendChild(node('div', 'Вершин ' + points.length + ' · ' + drawnMeters(points) + ' м', 'muted'));
    const klass = picker('Класс дороги', CLASSES.map(function (c) { return [c.code, c.code + ' · ' + c.name]; }), cls);
    els.card.appendChild(klass.label);
    const lanes = field('Полос всего (пусто — по классу)', 'number', known2.lanes || '');
    els.card.appendChild(lanes.label);
    const oneway = check('Односторонняя', known2.oneway);
    const bridge = check('Мост', known2.bridge);
    els.card.appendChild(oneway.label);
    els.card.appendChild(bridge.label);
    const why = picker('Почему дорога своя', WHYS.map(function (t) { return [t, t]; }),
                       known2.why || (reshaping ? 'OSM неверен' : 'нет в OSM'));
    els.card.appendChild(why.label);
    els.card.appendChild(button('Сохранить уточнение', '', function () {
      const count = parseInt(lanes.input.value, 10);
      current.props = { cls: parseInt(klass.input.value, 10), oneway: oneway.input.checked,
                        bridge: bridge.input.checked, why: why.input.value };
      if (reshaping) { current.props.replace = true; }
      if (count >= 1 && count <= 15) { current.props.lanes = count; }
      current.status = ACCEPTED;
      const saved = className(current.props.cls);
      post('/api/edit', current).then(function (result) {
        if (result.error) { hint(result.error); return; }
        closeCard();
        hint(saved + ' уточнён.');
        reloadEdits();
      });
    }));
    if (current && current.id) {
      els.card.appendChild(button('Править вершины', 'ghost', function () {
        const id = current.id;
        closeCard();
        drawing = { points: points.map(function (p) { return [p[0], p[1]]; }), cls: cls,
                    lanes: known2.lanes, editId: id, joined: {},
                    joins: points.map(function () { return []; }) };
        renderDrawing();
      }));
      const give = node('a', 'Отправить в OSM (файл для JOSM)', 'muted');
      give.href = base + '/api/edit/' + current.id + '/osm';
      give.style.display = 'block';
      give.style.marginTop = '10px';
      els.card.appendChild(give);
      els.card.appendChild(button('Снять', 'ghost', withdrawCurrent));
    }
    els.card.appendChild(button('Отмена', 'ghost', closeCard));
  }

  // --- Выбор своей правки ---------------------------------------------------

  function select(id) {
    const edit = known[id];
    if (!edit) {
      // Правка за рамкой (поиск «#12», очередь): спросить у сервера по номеру.
      get('/api/edits?id=' + id).then(function (data) {
        const found = (data.edits || [])[0];
        if (!found) { hint('Правки #' + id + ' нет.'); return; }
        known[found.id] = found;
        select(found.id);
      });
      return;
    }
    cancelDrawing(true);
    current = { id: edit.id, version: edit.version, kind: edit.kind, geom: edit.geom,
                raw: edit.raw, anchor: edit.anchor, fingerprint: edit.fingerprint,
                props: edit.props || {}, note: edit.note || '' };
    const state = stateOf(edit).what;
    hint('Правка #' + id + ' · ' + state + '. Delete — снять, Esc — закрыть.');
    if (ROUTE[edit.kind]) {
      if (edit.kind === 'turn_ban') {
        const ll = edit.raw, pad = 0.0006;
        roadsAround([ll[1] - pad, ll[0] - pad, ll[1] + pad, ll[0] + pad]).then(function (roads) {
          if (!current || current.id !== edit.id) { return; }
          current.arms = armsAt(ll, roads);
          showRouteCard();
        });
        return;
      }
      showRouteCard();
      return;
    }
    if (edit.kind === 'geometry') { showRoadCard(edit.geom, (edit.props || {}).cls || 6, edit.props); return; }
    if (edit.kind === 'area') { showAreaCard(edit); return; }
    if (edit.kind === 'lanes' || edit.kind === 'turn_lanes' || edit.kind === 'u_turn') {
      showLanesCard(edit.anchor, null);
      attachDragger();
      return;
    }
    showInfoCard(edit);
  }

  function showAreaCard(edit) {
    const props = edit.props || {};
    openCard((AREAS[props.area] || 'Местность') + ' · #' + edit.id, stateOf(edit).what +
             (props.street ? ' · ' + props.street + ', ' + props.house : ''));
    if (props.area === HOUSE_AREA) {
      els.card.appendChild(button('Адрес', '', function () {
        const made = { id: edit.id, version: edit.version };
        askAddress(made, edit.geom, props);
      }));
    }
    els.card.appendChild(button('Править контур', 'ghost', function () {
      closeCard();
      drawing = { points: edit.geom.map(function (p) { return [p[0], p[1]]; }), cls: 6,
                  area: props.area || 2, joined: {}, joins: edit.geom.map(function () { return []; }),
                  areaEdit: edit };
      renderDrawing();
    }));
    els.card.appendChild(button('Снять', 'ghost', withdrawCurrent));
    els.card.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  function showInfoCard(edit) {
    const props = edit.props || {};
    let detail = stateOf(edit).what;
    if (edit.kind === 'point') { detail = (POINTS[props.point] || 'Обстановка') + ' · ' + detail; }
    if (edit.kind === 'name') { detail = '«' + (props.name || '') + '» · ' + detail; }
    if (edit.kind === 'remove') { detail = (props.why || '') + ' · ' + detail; }
    if (edit.kind === 'lock') { detail = 'радиус ' + (props.radius || 120) + ' м · ' + detail; }
    openCard((NAMES[edit.kind] || edit.kind) + ' · #' + edit.id, detail);
    if (edit.author) { els.card.appendChild(node('div', 'Автор: ' + edit.author, 'muted')); }
    els.card.appendChild(button('Снять', 'ghost', withdrawCurrent));
    els.card.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  // --- Поиск места --------------------------------------------------------

  const COORDS = /^\s*(-?\d{1,3}[.,]\d+)\s*[, ]\s*(-?\d{1,3}[.,]\d+)\s*$/;

  function showFound(items) {
    els.found.innerHTML = '';
    els.found.hidden = !items.length;
    items.slice(0, 6).forEach(function (item) {
      els.found.appendChild(button(item.title, '', function () {
        els.found.hidden = true;
        els.find.value = '';
        walking = false;
        map.jumpTo({ center: item.center, zoom: item.zoom || 18 });
        if (item.select) { setTimeout(function () { select(item.select); }, 500); }
      }));
    });
  }

  function search(text) {
    const query = (text || '').trim();
    if (!query) { return; }
    const byId = query.match(/^#?(\d{1,7})$/);
    if (byId && query.charAt(0) === '#') {
      get('/api/edits?id=' + byId[1]).then(function (data) {
        const edit = (data.edits || [])[0];
        if (!edit) { hint('Правки #' + byId[1] + ' нет.'); return; }
        known[edit.id] = edit;
        const at = (edit.draw && edit.draw.point) || edit.raw;
        showFound([{ title: 'Правка #' + edit.id + ' · ' + (NAMES[edit.kind] || edit.kind),
                     center: at, zoom: 19, select: edit.id }]);
      });
      return;
    }
    const point = query.match(COORDS);
    if (point) {
      const lat = parseFloat(point[1].replace(',', '.'));
      const lon = parseFloat(point[2].replace(',', '.'));
      if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) {
        showFound([{ title: lat.toFixed(5) + ', ' + lon.toFixed(5), center: [lon, lat], zoom: 19 }]);
        return;
      }
    }
    // Сначала СВОЙ адресный индекс: без ключа и без чужого сервиса. Геокодер
    // Яндекса — запасной; его ошибка — «ничего не нашлось», а не авария.
    const c = map.getCenter();
    function places(data) {
      return ((data && data.places) || []).map(function (place) {
        return { title: place.title, center: [place.lon, place.lat], zoom: 18 };
      });
    }
    get('/api/address?q=' + encodeURIComponent(query) + '&lat=' + c.lat.toFixed(5) +
        '&lon=' + c.lng.toFixed(5))
      .then(function (data) {
        const own = places(data);
        if (own.length) { showFound(own); return null; }
        const b = frameBox(0);
        return get('/api/geocode?q=' + encodeURIComponent(query) + '&' + boxQuery(b).slice(1));
      })
      .then(function (data) {
        if (data === null) { return; }
        const items = data && !data.error ? places(data) : [];
        if (!items.length) { hint('Ничего не нашлось.'); return; }
        showFound(items);
      }, function () { hint('Поиск недоступен — нет связи с сервером.'); });
  }

  // --- Щелчок по карте ----------------------------------------------------

  function featureAt(point, layers) {
    const present = layers.filter(function (id) { return map.getLayer(id); });
    if (!present.length) { return null; }
    const box = [[point.x - 6, point.y - 6], [point.x + 6, point.y + 6]];
    return map.queryRenderedFeatures(box, { layers: present })[0] || null;
  }

  function acceptCandidate(house) {
    const ring = house.points.slice();
    post('/api/edit', { kind: 'area', geom: ring, raw: ring[0],
                        props: { area: HOUSE_AREA, source: 'ml' }, status: ACCEPTED })
      .then(function (result) {
        if (result.error) { hint(result.error); return; }
        candidatesInFrame = candidatesInFrame.filter(function (other) { return other !== house; });
        renderCandidates();
        offerRefine('Дом принят · адрес?', function () { askAddress(result, ring); },
          function () { return post('/api/edit/withdraw', { id: result.id, version: result.version }); });
        reloadEdits();
      });
  }

  function onMapClick(e) {
    const ll = [e.lngLat.lng, e.lngLat.lat];
    if (drawing) {
      if (drawing.area === JUNCTION_AREA && !drawing.points.length && takeJunction(e.point)) { return; }
      // Правка готового контура — только вершинами; новая вершина в конец
      // замкнутого кольца легла бы не туда.
      if (!drawing.areaEdit) { addVertex(ll); }
      return;
    }
    if (pickShown && pickHandler) {
      const pick = featureAt(e.point, ['rm-picks-line']);
      if (pick) { pickHandler(pick.properties.index); return; }
    }
    if (candidatesOn && !markingArea && !pointCode) {
      const cand = featureAt(e.point, ['rm-cands-fill']);
      if (cand && candidatesInFrame[cand.properties.index]) {
        acceptCandidate(candidatesInFrame[cand.properties.index]);
        return;
      }
    }
    // Своя правка под курсором берётся раньше дороги: её правят чаще, чем
    // ставят рядом вторую.
    if (kind === 'select' || (!pointCode && !markingArea && !ROUTE[kind])) {
      const mine = featureAt(e.point, ['rm-handles', 'rm-lines-body', 'rm-lines-removed', 'rm-areas-fill']);
      if (mine && mine.properties && mine.properties.id) { select(mine.properties.id); return; }
    }
    if (markingArea) { markArea(ll); return; }
    if (pointCode) { placePoint(ll, pointCode); return; }
    if (ROUTE[kind]) { placeRoute(ll); return; }
    if (current && current.id) { closeCard(); return; }
    place(ll, null);
  }

  // Контур местности правят вершинами, как дорогу; Enter сохраняет ту же
  // правку, а не заводит вторую.
  function finishAreaEdit() {
    const edit = drawing.areaEdit;
    if (drawing.points.length < 3) { hint('Для контура нужно хотя бы три вершины.'); return; }
    if (selfCrossing(drawing.points)) {
      hint('Контур пересекает сам себя — переставьте вершины, потом Enter.');
      return;
    }
    const ring = drawing.points.slice();
    cancelDrawing(true);
    saveArea(ring, (edit.props || {}).area || 2, edit);
  }

  // --- Палитра и клавиши ----------------------------------------------------

  function setupTools() {
    const buttons = Array.prototype.slice.call(document.querySelectorAll('.tool'));
    const LAST_TOOL = 'radarmap.tool';
    buttons.forEach(function (b) {
      b.dataset.tool = [b.getAttribute('data-kind'), b.getAttribute('data-cls'),
                        b.getAttribute('data-area'), b.getAttribute('data-point')]
                       .filter(Boolean).join(':');
      b.addEventListener('click', function () {
        try { window.localStorage.setItem(LAST_TOOL, b.dataset.tool); } catch (e) { /* приватное окно */ }
        buttons.forEach(function (other) { other.classList.remove('on'); });
        b.classList.add('on');
        kind = b.getAttribute('data-kind');
        const cls = b.getAttribute('data-cls');
        const area = b.getAttribute('data-area');
        const code = b.getAttribute('data-point');
        pointCode = code ? parseInt(code, 10) : 0;
        markingArea = kind === 'lock';
        closeCard();
        if (area) { startDrawing(6, parseInt(area, 10)); return; }
        if (cls) { startDrawing(parseInt(cls, 10)); return; }
        cancelDrawing(true);
        if (markingArea) { hint('Щелчок — разметить область: автоматика здесь перестанет двигать.'); }
        else if (pointCode) { hint('Щелчок по дороге — ' + POINTS[pointCode] + '.'); }
        else if (ROUTE[kind]) {
          hint({ turn_ban: 'Щелчок в центр перекрёстка — откуда и куда нельзя.',
                 no_entry: 'Щелчок по улице у знака «въезд запрещён».',
                 oneway: 'Щелчок по кварталу одностороннего движения.',
                 unbarrier: 'Щелчок у барьера, которого на деле нет.' }[kind]);
        } else if (kind === 'select') { hint('Щелчок по улице — взять её: тянуть, назвать, убрать.'); }
        else { hint('Щелчок по дороге — ' + (NAMES[kind] || kind).toLowerCase() + '.'); }
      });
    });
    let want = '';
    try { want = window.localStorage.getItem(LAST_TOOL) || ''; } catch (e) { want = ''; }
    const found = buttons.filter(function (b) { return b.dataset.tool === want; })[0];
    // Рисование не возвращаем само: открыть страницу посреди новой линии —
    // не то, чего ждут.
    if (found && want !== 'select' && !found.getAttribute('data-cls') && !found.getAttribute('data-area')) {
      found.click();
    }
  }

  function clickTool(selector) {
    const b = document.querySelector(selector);
    if (b) { b.click(); }
  }

  function onKey(e) {
    if (e.metaKey || e.ctrlKey) {
      if (e.key === 'z' || e.key === 'я') { e.preventDefault(); undo(); }
      if (e.key === 'd' || e.key === 'в') { e.preventDefault(); detachEnd(); }
      return;
    }
    const tag = e.target && e.target.tagName;
    const inField = tag === 'INPUT' || tag === 'SELECT' || tag === 'TEXTAREA';
    if (pickShown && /^[1-9]$/.test(e.key) && pickHandler) {
      const picks = document.querySelectorAll('#card .pick');
      if (picks[Number(e.key) - 1]) { picks[Number(e.key) - 1].click(); }
      return;
    }
    if (e.key === 'Escape') {
      if (drawing) {
        cancelDrawing();
        // Рисование отменено — и инструмент тоже: иначе следующий щелчок
        // по карте ушёл бы мимо, в выбор дороги под чужим видом правки.
        if (kind === 'geometry' || kind === 'area') { clickTool('[data-kind="select"]'); }
      } else { closeCard(); }
      return;
    }
    if (drawing && e.key === 'Enter' && !inField) {
      e.preventDefault();
      if (drawing.areaEdit) { finishAreaEdit(); } else { finishDrawing(); }
      return;
    }
    if (drawing && e.key === 'Backspace' && !inField) {
      e.preventDefault();
      drawing.points.pop();
      drawing.joins.pop();
      chosenVertex = -1;
      renderDrawing();
      return;
    }
    if (drawing && e.key === 'Delete' && !inField) {
      e.preventDefault();
      if (chosenVertex < 0) { hint('Сначала щёлкните по вершине.'); return; }
      if (drawing.points.length <= (drawing.area ? 3 : 2)) {
        hint('Вершин останется слишком мало.');
        return;
      }
      if ((drawing.joins[chosenVertex] || []).length) {
        hint('Это узел: за него держатся другие улицы. Сдвинуть можно, убрать — нет.');
        return;
      }
      drawing.points.splice(chosenVertex, 1);
      drawing.joins.splice(chosenVertex, 1);
      chosenVertex = -1;
      renderDrawing();
      return;
    }
    if (inField) { return; }
    if ((e.key === 'Delete' || e.key === 'Backspace') && current && current.id) {
      e.preventDefault();
      withdrawCurrent();
      return;
    }
    const key = e.key.toLowerCase();
    if (key === '?' || key === '/' || key === ',') { e.preventDefault(); toggleKeys(); return; }
    if (key === '\\' || key === 'ё') { openID(); return; }
    if (key === ']' || key === 'ъ') { goTo(queueAt + 1); return; }
    if (key === '[' || key === 'х') { goTo(queueAt - 1); return; }
    if (key === 'y' || key === 'н') { toggleDay(); return; }
    const letters = { q: 3, й: 3, w: 4, ц: 4, e: 6, у: 6, r: 7, к: 7 };
    if (letters[key]) { clickTool('.draw [data-cls="' + letters[key] + '"]'); return; }
    if (key === 'h' || key === 'р') { clickTool('[data-area="6"]'); return; }
    if (key === 'i' || key === 'ш') { clickTool('[data-area="9"]'); return; }
    if (key === 'j' || key === 'о') { clickTool('[data-area="' + JUNCTION_AREA + '"]'); return; }
    if (key === 'c' || key === 'с') {
      candidatesOn = !candidatesOn;
      if (!candidatesOn) { candidatesInFrame = []; }
      renderCandidates();
      hint(candidatesOn ? 'Кандидаты нейросети включены (видны с 16-го масштаба).' : 'Кандидаты выключены.');
      reloadEdits();
      return;
    }
    if (key === 'z' || key === 'я') { clickTool('[data-kind="lock"]'); return; }
    const marks = { a: 1, ф: 1, s: 5, ы: 5, d: 3, в: 3, f: 4, а: 4, g: 2, п: 2 };
    if (marks[key]) { clickTool('[data-point="' + marks[key] + '"]'); return; }
    const kinds = { '1': 'lanes', '2': 'turn_lanes', '3': 'u_turn', v: 'select', м: 'select' };
    if (kinds[key]) { clickTool('[data-kind="' + kinds[key] + '"]'); }
  }

  const KEYS = [
    ['Инструменты', [['V', 'взять улицу'], ['1', 'полосы'], ['2', 'направления полос'],
                     ['3', 'разворот'], ['Z', 'разметить область']]],
    ['Нарисовать', [['Q', 'проспект'], ['W', 'улица'], ['E', 'жилая'], ['R', 'проезд'],
                    ['H', 'обвести дом'], ['I', 'островок'], ['J', 'контур перекрёстка']]],
    ['Обстановка', [['A', 'светофор'], ['S', 'пешеходный переход'], ['D', 'стоп-линия'],
                    ['F', 'разворот'], ['G', 'лежачий полицейский']]],
    ['Во время рисования', [['Enter', 'закончить'], ['Esc', 'отменить'],
                            ['Backspace', 'убрать последнюю вершину'],
                            ['Delete', 'убрать выбранную вершину'], ['Ctrl+D', 'не примыкать концом']]],
    ['Прочее', [['\\', 'снимок в iD'], ['Y', 'день и ночь'], ['C', 'кандидаты нейросети'],
                ['[ ]', 'по очереди работы'], ['Ctrl+Z', 'отменить последнее'], ['?', 'этот список']]],
  ];

  function toggleKeys() {
    if (!els.card.hidden && els.card.dataset.keys === '1') {
      els.card.dataset.keys = '';
      closeCard();
      return;
    }
    openCard('Горячие клавиши', 'Буквы работают и в русской раскладке.');
    els.card.dataset.keys = '1';
    KEYS.forEach(function (group) {
      els.card.appendChild(node('div', group[0], 'muted'));
      group[1].forEach(function (pair) {
        const row = node('div');
        row.style.display = 'flex';
        row.style.justifyContent = 'space-between';
        row.appendChild(node('b', pair[0]));
        row.appendChild(node('span', pair[1], 'muted'));
        els.card.appendChild(row);
      });
    });
  }

  // Снимок — только в iD: обводить по спутнику Яндекса для своей карты нельзя
  // (их условия), а в iD снимки Bing и Esri разрешены для правок OSM.
  function openID() {
    const c = map.getCenter();
    const zoom = Math.max(17, Math.round(map.getZoom()));
    window.open('https://www.openstreetmap.org/edit?editor=id#map=' + zoom + '/' +
                c.lat.toFixed(6) + '/' + c.lng.toFixed(6), '_blank', 'noopener');
    hint('Снимок открыт в iD (Bing/Esri): правка уходит в OSM и вернётся воскресной сборкой.');
  }

  function markDay() {
    if (els.viewDay) { els.viewDay.textContent = daylight() ? 'Ночь' : 'День'; }
    document.getElementById('map').style.background = daylight() ? '#e9ebee' : '#16181c';
  }

  function toggleDay() {
    setDaylight(!daylight());
    markDay();
    fetchStyle().then(function (style) {
      map.setStyle(style, { diff: false });
    }, function (error) { hint('Карта не переключилась: ' + error.message); });
  }

  // --- Запуск -------------------------------------------------------------

  if (els.cover) {
    els.cover.textContent = 'Своё поверх карты: серым — черновик, жёлтым — ждёт публикации, '
      + 'зелёным — уже у водителей. Карта — та же, что в приложении.';
  }
  markDay();
  hint('Загружаю карту…');
  fetchStyle().then(function (style) {
    const start = placeFromHash() || { center: [69.280, 41.311], zoom: 17 };
    map = new maplibregl.Map({
      container: 'map', style: style, center: start.center, zoom: start.zoom,
      maxZoom: 21, minZoom: 5, dragRotate: false, pitchWithRotate: false,
      attributionControl: { compact: true },
    });
    map.touchZoomRotate.disableRotation();
    // Двойной щелчок НЕ приближает: контур обводят быстрыми щелчками подряд,
    // и приближение съедало бы каждую вторую вершину.
    map.doubleClickZoom.disable();
    map.addControl(new maplibregl.NavigationControl({ showCompass: false }), 'bottom-right');
    map.addControl(new maplibregl.ScaleControl({ unit: 'metric' }), 'bottom-left');
    // Значки приложения (свой светофор и прочее) ставятся в телефоне кодом;
    // здесь вместо них — пустое место, а не красная строка в консоли.
    map.on('styleimagemissing', function (e) {
      if (!map.hasImage(e.id)) { map.addImage(e.id, { width: 1, height: 1, data: new Uint8Array(4) }); }
    });
    map.on('style.load', addOverlay);
    map.on('error', function (e) {
      const message = e && e.error && e.error.message;
      // Пустые клетки выпуска (вне страны) — норма, а не беда.
      if (message && !/404|AJAXError/.test(message)) { hint('Карта: ' + message); }
    });
    map.on('click', onMapClick);
    map.on('dblclick', function (e) {
      if (drawing) { e.preventDefault(); if (drawing.areaEdit) { finishAreaEdit(); } else { finishDrawing(); } }
    });
    map.on('moveend', function () { writeHash(); scheduleLoad(); });
    // Работа грузится, как только стиль готов, а не по «load»: тот ждёт все
    // тайлы, спрайт и шрифты первого кадра, и на медленной сети очередь и
    // правки появлялись бы через полминуты.
    map.once('style.load', function () {
      hint('Щелчок по улице — взять её · своя правка — открыть · ? — клавиши. Панель ничего не публикует.');
      writeHash();
      reloadEdits();
    });
    // Пока тянут правку, курсор — «рука» над своим, чтобы было видно, что
    // это можно взять.
    ['rm-handles', 'rm-lines-body', 'rm-areas-fill', 'rm-cands-fill', 'rm-picks-line'].forEach(function (id) {
      map.on('mouseenter', id, function () { map.getCanvas().style.cursor = 'pointer'; });
      map.on('mouseleave', id, function () { map.getCanvas().style.cursor = ''; });
    });
    window.addEventListener('hashchange', function () {
      const target = placeFromHash();
      if (target) { map.jumpTo(target); }
    });
  }, function (error) {
    hint('Карта не загрузилась: ' + error.message + '. Старый конструктор — кнопка «Старый».');
  });

  setupTools();
  if (els.minebox) { els.minebox.addEventListener('toggle', reloadMine); }
  if (els.viewDay) { els.viewDay.addEventListener('click', toggleDay); }
  if (els.viewSat) { els.viewSat.addEventListener('click', openID); }
  els.find.addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { e.preventDefault(); search(els.find.value); }
    if (e.key === 'Escape') { els.find.value = ''; els.found.hidden = true; els.find.blur(); }
    e.stopPropagation();
  });
  document.addEventListener('keydown', onKey);
})();
