// Конструктор карты на MapLibre — на той же карте, что у водителя.
//
// Устроен вокруг ОБЪЕКТОВ (владелец, 14.12: «где сохранить, нет передвигания
// и скрытия»). Щелчок по любому светофору, переходу, камере или своей правке
// открывает справа его свойства: сдвинуть, скрыть, поменять тип. Правки
// копятся черновиком на этой странице и уходят на сервер кнопкой
// «Сохранить (N)» — как в iD и JOSM; Ctrl+Z снимает несохранённое по шагу.
//
// Подложка — стиль приложения и тайлы текущего выпуска (/api/style): что
// видно здесь, то увидит телефон после публикации. Своя работа лежит поверх:
// синим — не сохранено, жёлтым — ждёт публикации, зелёным — у водителей.
//
// Контракт с сервером: /api/snap, /api/edit, /api/edit/withdraw,
// /api/edit/street, /api/edits, /api/edits/mine, /api/todo, /api/junction/review,
// /api/cameras, /api/camera/<id>, /api/move, /api/undo, /api/camera/act.
(function () {
  'use strict';
  const topbar = document.querySelector('.topbar');
  if (!topbar || typeof maplibregl === 'undefined') { return; }
  const base = topbar.getAttribute('data-base') || '';
  const coarse = !!(window.matchMedia && window.matchMedia('(pointer: coarse)').matches);
  const who = topbar.getAttribute('data-who') || '';

  // --- Словари -------------------------------------------------------------

  const NAMES = { lanes: 'Полосы', turn_lanes: 'Направления полос',
                  u_turn: 'Разворот', geometry: 'Своя дорога',
                  point: 'Обстановка', remove: 'Убрана дорога',
                  lock: 'Не менять автоматически', name: 'Название',
                  area: 'Местность', turn_ban: 'Запрет поворота',
                  no_entry: 'Кирпич', oneway: 'Одностороннее',
                  unbarrier: 'Убран барьер', point_hide: 'Скрыта точка',
                  maxspeed: 'Ограничение скорости',
                  road_attrs: 'Свойства дороги', lane_layout: 'Разметка полос',
                  hide_generated: 'Скрыто нарисованное', area_hide: 'Скрыт контур',
                  address: 'Адрес дома', venue: 'Место',
                  street_alias: 'Название улицы для поиска' };
  const CLASSES = [
    { code: 1, name: 'Магистраль' }, { code: 2, name: 'Скоростная' },
    { code: 3, name: 'Проспект' },   { code: 4, name: 'Улица' },
    { code: 5, name: 'Второстепенная' }, { code: 6, name: 'Жилая' },
    { code: 7, name: 'Проезд, двор' },
  ];
  function className(cls) {
    const found = CLASSES.filter(function (item) { return item.code === cls; })[0];
    return found ? found.name : 'Дорога';
  }
  // Совпадают с LANE_METERS и DEFAULT_LANES в map_edits.py.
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
  const JUNCTION_AREA = 8;
  const AREA_FILL = { 9: '#c9d1bf', 2: '#9fd39a', 1: '#8cc3ee', 4: '#d9d3c7', 6: '#cfc8bd',
                      8: '#7d8190' };
  const POINTS = { 1: 'Светофор', 2: 'Лежачий полицейский', 3: 'Стоп-линия',
                   4: 'Разворот', 5: 'Пешеходный переход', 6: 'Стрелки полос', 7: 'Шлагбаум' };
  // Что из этого можно поставить вместо другого («Заменить на…»).
  const SWAPPABLE = [1, 5, 3, 2, 4, 7];
  const ACCEPTED = 1;
  const TURNS = [['left', '↰ налево'], ['slight_left', '↖ левее'], ['through', '↑ прямо'],
                 ['slight_right', '↗ правее'], ['right', '↱ направо'],
                 ['left;through', '↰↑ налево и прямо'], ['through;right', '↑↱ прямо и направо'],
                 ['left;through;right', '↰↑↱ все'], ['reverse', '↶ разворот'],
                 ['left;reverse', '↶↰ разворот и налево'], ['none', '— без стрелки']];
  const STATES = {
    0: { colour: '#8b5cf6', what: 'ждёт второго модератора' },
    1: { colour: '#ffb020', what: 'ждёт публикации' },
    2: { colour: '#2fb36b', what: 'у водителей' },
    3: { colour: '#9aa0a6', what: 'правка отменена' },
  };
  const PENDING_COLOUR = '#3b82f6';

  // Значки точек на карте — те же образы, что видит водитель: светофор —
  // корпус с тремя огнями, переход — зебра, шлагбаум — стойка с полосатой
  // стрелой. Кружок с подписью вместо значка не говорит, ЧТО стоит на дороге.
  const ICON_SVG = {
    1: '<rect x="9" y="1.5" width="10" height="25" rx="3.2" fill="#23262d" stroke="#fff" stroke-width="1.6"/>' +
       '<circle cx="14" cy="7.5" r="2.7" fill="#ff4d4f"/><circle cx="14" cy="14" r="2.7" fill="#ffb020"/>' +
       '<circle cx="14" cy="20.5" r="2.7" fill="#38e58c"/>',
    5: '<rect x="2" y="2" width="24" height="24" rx="5" fill="#0b62d0" stroke="#fff" stroke-width="1.6"/>' +
       '<path d="M7 7h3v14H7zM12.5 7h3v14h-3zM18 7h3v14h-3z" fill="#fff"/>',
    3: '<rect x="2" y="2" width="24" height="24" rx="5" fill="#23262d" stroke="#fff" stroke-width="1.6"/>' +
       '<rect x="5" y="12" width="18" height="4" rx="1" fill="#fff"/>',
    2: '<rect x="2" y="2" width="24" height="24" rx="5" fill="#ffd43b" stroke="#fff" stroke-width="1.6"/>' +
       '<path d="M5 19 Q14 6 23 19z" fill="#23262d"/>',
    4: '<circle cx="14" cy="14" r="12" fill="#0b62d0" stroke="#fff" stroke-width="1.6"/>' +
       '<path d="M10 21V12a4 4 0 0 1 8 0v4" fill="none" stroke="#fff" stroke-width="2.4" stroke-linecap="round"/>' +
       '<path d="M15 14.5l3 3.5 3-3.5" fill="none" stroke="#fff" stroke-width="2.4" stroke-linecap="round"/>',
    6: '<rect x="2" y="2" width="24" height="24" rx="5" fill="#23262d" stroke="#fff" stroke-width="1.6"/>' +
       '<path d="M9 22V9M6 12l3-3 3 3M19 22V9M16 12l3-3 3 3" fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round"/>',
    7: '<rect x="2" y="2" width="24" height="24" rx="5" fill="#ffffff" stroke="#23262d" stroke-width="1.4"/>' +
       '<rect x="5" y="8" width="3.4" height="15" rx="1" fill="#23262d"/>' +
       '<rect x="7" y="10" width="17" height="4.4" rx="2" fill="#fff" stroke="#c62828" stroke-width="1"/>' +
       '<path d="M11 10v4.4M16 10v4.4M21 10v4.4" stroke="#c62828" stroke-width="2.4"/>',
    hide: '<circle cx="14" cy="14" r="12" fill="#ffffff" stroke="#c62828" stroke-width="2.4"/>' +
          '<path d="M6 22L22 6" stroke="#c62828" stroke-width="2.6"/>',
  };

  // Камера — диск с белым кольцом и камерой внутри, как на карте приложения.
  // Цвет — состояние в панели; синий — перенос в черновике; серый
  // полупрозрачный — где камера стояла до переноса.
  function cameraSvg(fill, extra, opacity) {
    return '<g opacity="' + (opacity || 1) + '"><circle cx="14" cy="14" r="12" fill="' + fill + '" stroke="#fff" stroke-width="2"/>' +
           '<rect x="7.5" y="10" width="10" height="8" rx="1.6" fill="#fff"/><path d="M17.5 12.5l4-2.2v7.4l-4-2.2z" fill="#fff"/></g>' +
           (extra || '');
  }
  const SLASH = '<path d="M5 23L23 5" stroke="#c62828" stroke-width="3" stroke-linecap="round"/>';

  // Тип камеры — как в приложении: стационарные красные (#D93025), тренога и
  // передвижной радар — графитовый ромб (#3D4652), пост — фиолетовый. Внутри —
  // свой рисунок, чтобы радар не путали с камерой.
  const CAM_RED = '#D93025', CAM_GRAPHITE = '#3D4652', CAM_POST = '#7A2FB0';
  const GLYPH = {
    c: '<rect x="7.5" y="10" width="10" height="8" rx="1.6" fill="#fff"/><path d="M17.5 12.5l4-2.2v7.4l-4-2.2z" fill="#fff"/>',
    r: '<circle cx="9.5" cy="14" r="2" fill="#fff"/><path d="M13 10.2a5.4 5.4 0 0 1 0 7.6M16.2 7.6a9.2 9.2 0 0 1 0 12.8" ' +
       'fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round"/>',
    i: '<rect x="6.5" y="11.5" width="9" height="7" rx="1.4" fill="#fff"/><path d="M15.5 13.6l3.4-1.9v6.4l-3.4-1.9z" fill="#fff"/>' +
       '<path d="M9 8.8a5 5 0 0 1 6 0M10.8 6.4a8.4 8.4 0 0 1 2.4 0" fill="none" stroke="#fff" stroke-width="1.6" stroke-linecap="round"/>',
    t: '<path d="M14 8.5v5M14 13.5l-4.2 6.5M14 13.5l4.2 6.5M14 13.5v6.5" stroke="#fff" stroke-width="1.9" stroke-linecap="round"/>' +
       '<rect x="11" y="6.2" width="6" height="3.8" rx="1" fill="#fff"/>',
    post: '<path d="M14 7l5.5 2.2v4.3c0 3.6-2.3 6-5.5 7.3-3.2-1.3-5.5-3.7-5.5-7.3V9.2z" fill="#fff"/>',
  };
  function discSvg(fill, glyph, opacity) {
    return '<g opacity="' + (opacity || 1) + '"><circle cx="14" cy="14" r="12" fill="' + fill +
           '" stroke="#fff" stroke-width="2"/>' + glyph + '</g>';
  }
  function diamondSvg(fill, glyph, opacity) {
    return '<g opacity="' + (opacity || 1) + '"><rect x="5" y="5" width="18" height="18" rx="3.5" transform="rotate(45 14 14)" ' +
           'fill="' + fill + '" stroke="#fff" stroke-width="2"/>' + glyph + '</g>';
  }

  function registerIcons() {
    ['c', 'r', 'i'].forEach(function (k) { ICON_SVG['cam-' + k] = discSvg(CAM_RED, GLYPH[k]); });
    ICON_SVG['cam-t'] = diamondSvg(CAM_GRAPHITE, GLYPH.t);
    ICON_SVG['cam-ghost'] = cameraSvg('#9aa0a6', '', 0.45);
    ICON_SVG['cam-x'] = cameraSvg('#9aa0a6', SLASH, 0.8);
    // Стрелка «куда едут машины, которых снимает камера»: смотрит вверх,
    // поворачивается на азимут слоем.
    ICON_SVG['dirarrow'] = '<path d="M14 2l8 10h-5v14h-6V12H6z" fill="#0b62d0" stroke="#fff" stroke-width="1.6" stroke-linejoin="round"/>';
    ICON_SVG['mark-tripod'] = diamondSvg(CAM_GRAPHITE, GLYPH.t);
    ICON_SVG['mark-radar'] = diamondSvg(CAM_GRAPHITE, GLYPH.r);
    ICON_SVG['mark-post'] = discSvg(CAM_POST, GLYPH.post);
    ICON_SVG['mark-tripod-p'] = diamondSvg(PENDING_COLOUR, GLYPH.t);
    ICON_SVG['mark-radar-p'] = diamondSvg(PENDING_COLOUR, GLYPH.r);
    ICON_SVG['mark-post-p'] = discSvg(PENDING_COLOUR, GLYPH.post);
    // Правки, которых в тайлах нет никогда (маршрут, лимиты): свой знак на
    // карте редактора, а не безликий кружок. Стрелки смотрят вверх и
    // поворачиваются на азимут слоем.
    const RING = '<circle cx="14" cy="14" r="12" fill="#fff" stroke="#d93025" stroke-width="3"/>';
    ICON_SVG['k-turn_ban'] = RING + '<path d="M16 21v-8h-5l2.5-3M11 13l2.5 3" fill="none" stroke="#1d2026" ' +
      'stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>' +
      '<path d="M6.5 21.5L21.5 6.5" stroke="#d93025" stroke-width="2.6"/>';
    ICON_SVG['k-no_entry'] = '<circle cx="14" cy="14" r="12" fill="#d93025" stroke="#fff" stroke-width="1.6"/>' +
      '<rect x="6.5" y="11.8" width="15" height="4.4" rx="1" fill="#fff"/>';
    ICON_SVG['k-oneway'] = '<rect x="3" y="3" width="22" height="22" rx="4" fill="#0b62d0" stroke="#fff" stroke-width="1.6"/>' +
      '<path d="M14 6l6 7h-4v9h-4v-9H8z" fill="#fff"/>';
    ICON_SVG['k-unbarrier'] = '<rect x="3" y="11" width="22" height="6" rx="2" fill="#fff" stroke="#1d2026" stroke-width="1.4"/>' +
      '<path d="M8 11v6M14 11v6M20 11v6" stroke="#d93025" stroke-width="2"/>' +
      '<path d="M4 24L24 4" stroke="#2fb36b" stroke-width="2.6"/>';
    ICON_SVG['k-maxspeed'] = RING;
    Object.keys(ICON_SVG).forEach(function (key) {
      const id = 'rm-pt-' + key;
      if (map.hasImage(id)) { return; }
      const image = new Image(56, 56);
      image.onload = function () {
        if (!map.hasImage(id)) { map.addImage(id, image, { pixelRatio: 2 }); }
      };
      image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(
        '<svg xmlns="http://www.w3.org/2000/svg" width="56" height="56" viewBox="0 0 28 28">' + ICON_SVG[key] + '</svg>');
    });
  }
  function stateOf(edit) { return STATES[edit.status] || STATES[1]; }

  // Путь правки до водителя: черновик → сохранено → собрано → у водителей.
  // Статусы — по факту, а не по календарю: «Собрано» ставит отчёт сборки
  // (built_at про ЭТУ версию правки), «У водителей» — публикация карты. Правка,
  // которую сборка не положила на дорогу, остаётся «Сохранено» с причиной.
  const NEXT_BUILD = parseInt(document.querySelector('.topbar').getAttribute('data-next-build') || '0', 10);
  const STAGE_NAMES = ['Черновик', 'Сохранено', 'Собрано', 'У водителей'];
  const ROUTE_KIND = { turn_ban: true, no_entry: true, oneway: true, unbarrier: true };
  const SEARCH_KIND = { address: true, venue: true, street_alias: true };

  function builtNow(edit) {
    return !!(edit && edit.built_at && edit.built_version === edit.version);
  }

  function notLaid(edit) {
    return builtNow(edit) && !!edit.build_reason && edit.status === 1;
  }

  function stageOf(edit) {
    if (!edit || edit.unsaved) { return 0; }
    if (edit.status === 2) { return 3; }
    if (edit.status === 3) { return -1; }
    if (edit.status === 1 && builtNow(edit) && !edit.build_reason && edit.kind !== 'maxspeed' &&
        !ROUTE_KIND[edit.kind]) { return 2; }
    return 1;
  }
  // --- Фильтры ----------------------------------------------------------------
  //
  // Что из правок показывать на карте и какие задачи в очереди. Черновик
  // (несохранённое) виден всегда — фильтр не должен прятать то, что вы только
  // что сделали. Выбор запоминается между заходами.
  const KIND_GROUP = { lanes: 'lanes', turn_lanes: 'lanes', lane_layout: 'lanes', u_turn: 'lanes',
                       point: 'points', point_hide: 'points', hide_generated: 'points',
                       geometry: 'roads', remove: 'roads', road_attrs: 'roads', name: 'roads', lock: 'roads',
                       area: 'areas', area_hide: 'areas',
                       turn_ban: 'route', no_entry: 'route', oneway: 'route', unbarrier: 'route', maxspeed: 'route',
                       address: 'search', venue: 'search', street_alias: 'search' };
  const FILTER_KEY = 'radarmap.editor.filters.v1:' + base;
  const filters = (function () {
    let saved = null;
    try { saved = JSON.parse(window.localStorage.getItem(FILTER_KEY) || 'null'); } catch (error) { saved = null; }
    return Object.assign({ edits: 'all', kinds: {}, roadsOnly: false, todo: 'all' }, saved || {});
  }());

  function saveFilters() {
    try { window.localStorage.setItem(FILTER_KEY, JSON.stringify(filters)); } catch (error) { /* ничего */ }
  }

  function kindShown(kind) {
    return filters.kinds[KIND_GROUP[kind] || 'roads'] !== false;
  }

  function editShown(edit) {
    if (!kindShown(edit.kind)) { return false; }
    const stage = stageOf(edit);
    if (filters.edits === 'mine') { return !who || edit.author === who; }
    if (filters.edits === 'waiting') { return stage === 1 || stage === 2; }
    if (filters.edits === 'live') { return stage === 3; }
    if (filters.edits === 'failed') { return notLaid(edit); }
    return true;
  }

  // «Только дороги»: подложка без домов, деревьев, заведений и подписей мест —
  // для работы с полосами и разметкой.
  const NOT_ROADS = /^(building|poi-|radar-poi|housenumber|radar-tree|trees$|radar-parking|landcover|landuse|place-|airport-label|water-name|waterway-name)/;

  function applyRoadsOnly() {
    if (!map || !map.getStyle()) { return; }
    map.getStyle().layers.forEach(function (layer) {
      if (!NOT_ROADS.test(layer.id)) { return; }
      map.setLayoutProperty(layer.id, 'visibility', filters.roadsOnly ? 'none' : 'visible');
    });
  }

  function syncFilterControls() {
    if (els.editFilter) { els.editFilter.value = filters.edits; }
    if (els.roadsOnly) { els.roadsOnly.checked = !!filters.roadsOnly; }
    if (els.todoFilter) { els.todoFilter.value = filters.todo; }
    if (els.kindChips) {
      [].forEach.call(els.kindChips.querySelectorAll('input[data-kind]'), function (box) {
        box.checked = filters.kinds[box.getAttribute('data-kind')] !== false;
      });
    }
  }


  function buildDate(ts) {
    const d = new Date(ts * 1000);
    return d.toLocaleDateString('ru-RU', { day: 'numeric', month: 'long' }) + ', ' +
           d.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });
  }

  function stageNote(edit, stage) {
    if (stage === 0) { return 'Не сохранено — нажмите «Сохранить» вверху справа (Ctrl+S).'; }
    if (stage === 3) { return 'Уже у водителей.'; }
    if (stage === 2) { return 'Собрано в карту (' + buildDate(edit.built_at) + '). Ждёт подписи и публикации владельцем — после неё у водителей.'; }
    if (notLaid(edit)) {
      return 'Не легла на карту: сборка не нашла для правки места на дороге (причина: ' + edit.build_reason +
             '). Сдвиньте правку на проезжую часть или отмените её.';
    }
    if (edit.status === 0) { return 'Ждёт подтверждения второго модератора, потом — сборки.'; }
    if (edit.kind === 'maxspeed') { return 'Войдёт в сборку лимитов 2-го числа, затем подпись владельцем.'; }
    if (ROUTE_KIND[edit.kind]) { return 'Войдёт в сборку маршрутов — она идёт раз в месяц (в первый понедельник), затем подпись владельцем.'; }
    if (SEARCH_KIND[edit.kind]) { return 'Дойдёт до водителей с обновлением поиска — в течение нескольких часов, без сборки карты.'; }
    return 'Войдёт в сборку карты: по кнопке «Выкатить» (около 4 часов) или в воскресной сборке' +
           (NEXT_BUILD ? ' ' + buildDate(NEXT_BUILD) : '') +
           '. Как это будет у водителя, видно уже сейчас: участок с правкой перерисовывается на карте сам.';
  }

  function pipeline(edit) {
    const stage = stageOf(edit);
    const box = node('div');
    if (stage < 0) { box.appendChild(node('div', 'Правка отменена — к водителям не пойдёт. «Вернуть правку» — в «Моих правках».', 'pipe-note')); return box; }
    const row = node('div', '', 'pipe');
    STAGE_NAMES.forEach(function (name, index) {
      row.appendChild(node('span', name, index < stage ? 'done' : (index === stage ? 'now' : '')));
    });
    box.appendChild(row);
    box.appendChild(node('div', stageNote(edit, stage), 'pipe-note' + (notLaid(edit) ? ' bad' : '')));
    if (edit && edit.release_id) {
      const link = node('a', 'Выпуск №' + edit.release_id + ' →');
      link.href = base + '/release#rel-' + edit.release_id;
      link.className = 'pipe-link';
      box.appendChild(link);
    }
    return box;
  }

  // Этап одним словом — для подписи при наведении и заголовка меню.
  function stageWord(edit) {
    if (edit.status === 3) { return 'правка отменена'; }
    if (edit.status === 0) { return 'ждёт второго модератора'; }
    return STAGE_NAMES[Math.max(0, stageOf(edit))].toLowerCase();
  }

  function addPipeline(edit) {
    if (!edit) { return; }
    const after = els.card.querySelector('.sub');
    const block = pipeline(edit);
    if (after && after.nextSibling) { els.card.insertBefore(block, after.nextSibling); }
    else { els.card.appendChild(block); }
  }

  const ROUTE = { turn_ban: true, no_entry: true, oneway: true, unbarrier: true };
  const RESTRICTIONS = [['no_left_turn', 'налево нельзя'], ['no_right_turn', 'направо нельзя'],
                        ['no_straight_on', 'прямо нельзя'], ['no_u_turn', 'разворот нельзя']];
  const EVIDENCE = [['survey', 'был на месте'], ['dashcam', 'регистратор'],
                    ['imagery', 'снимок Bing/Esri'], ['mapillary', 'Mapillary'],
                    ['yandex', 'панорама Яндекса']];
  const COMPASS = ['север', 'северо-восток', 'восток', 'юго-восток', 'юг', 'юго-запад',
                   'запад', 'северо-запад'];
  const ARM_METERS = 30;
  const ATTACH_METERS = 12;
  const JOIN_METERS = 2;
  const EDITS_MIN_ZOOM = 13;
  const TODO_MIN_ZOOM = 15;
  const CAMERA_MAX_MOVE = 500;
  // Слои карты приложения, по которым щелчок берёт точку из OSM → код точки.
  const BASE_POINT_LAYERS = {
    'radar-signal-icon': function () { return 1; },
    'radar-speed-bump': function () { return 2; },
    'radar-crossing': function () { return 5; },
    'radar-zebra': function () { return 5; },
    'radar-stop-line': function (f) { return f.properties.kind === 1 ? 1 : 3; },
  };
  const CAMERA_STATE = { 4: ['скрыта, ждёт выпуска', '#9aa0a6'], 5: ['сдвинута, ждёт выпуска', '#ffb020'],
                         6: ['изменена, ждёт выпуска базы', '#ffb020'],
                         0: ['обычная', '#6b7280'], 1: ['место под вопросом', '#d39a00'],
                         2: ['жалоба «стоит не там»', '#e5484d'], 3: ['решение принято', '#2fb36b'] };

  const els = {
    hint: document.getElementById('hint'),
    card: document.getElementById('card'),
    side: document.getElementById('side'),
    toast: document.getElementById('toast'),
    net: document.getElementById('netbanner'),
    find: document.getElementById('find'),
    found: document.getElementById('found'),
    todo: document.getElementById('todo'),
    mine: document.getElementById('mine'),
    worksum: document.getElementById('worksum'),
    minesum: document.getElementById('minesum'),
    viewDay: document.getElementById('viewday'),
    viewSat: document.getElementById('viewsat'),
    viewOld: document.getElementById('viewold'),
    savebar: document.getElementById('savebar'),
    pendingText: document.getElementById('pendingtext'),
    save: document.getElementById('save'),
    discard: document.getElementById('discard'),
    lyrCams: document.getElementById('lyr-cams'),
    camFilter: document.getElementById('camfilter'),
    lyrMine: document.getElementById('lyr-mine'),
    editFilter: document.getElementById('editfilter'),
    kindChips: document.getElementById('kindchips'),
    roadsOnly: document.getElementById('lyr-roadsonly'),
    todoFilter: document.getElementById('todofilter'),
    lyrCand: document.getElementById('lyr-cand'),
    live: document.getElementById('livestate'),
    lyrCover: document.getElementById('lyr-cover'),
    coverSum: document.getElementById('coversum'),
    lyrPlaces: document.getElementById('lyr-places'),
    lyrHints: document.getElementById('lyr-hints'),
    lyrDens: document.getElementById('lyr-dens'),
    densSum: document.getElementById('denssum'),
    progress: document.getElementById('progress'),
  };

  // --- Состояние ----------------------------------------------------------

  let map = null;
  let tool = 'select';     // 'select', 'point:N', 'geometry', 'area', 'lanes', …
  let current = null;      // что открыто справа
  let known = {};          // id → правка, как её знает сервер
  let editsInFrame = [];
  let dragger = null;      // ручка выбранного объекта
  let pickHandler = null;  // выбор из нескольких дорог
  let drawing = null;      // { points, cls, area, lanes, replace, editId, areaEdit, joins, joined }
  let chosenVertex = -1;
  let lastAttach = null;
  let drawMarkers = [];
  let candidatesInFrame = [];
  let camerasAll = [];     // [id, lat, lon, state]
  let queue = [];
  let queueAt = -1;
  let walking = false;
  let walkTimer = null;
  let loadTimer = null;
  let loadFlight = null;
  let toastTimer = null;
  let sideTab = 'work';
  let radarTiles = null;     // адреса тайлов выпуска — вернуть после предпросмотра
  let suggestions = [];     // подсказки полос в кадре
  let suggestionsOn = true;
  const remembered = {};

  // Несохранённое: { label, at, preview, hides, camera, run: () => Promise, revert: (result) => Promise }.
  let pending = [];
  // Сохранённые пачки — «Вернуть» после сохранения откатывает последнюю.
  const saved = [];

  // --- Сеть ---------------------------------------------------------------

  function answer(response) {
    return response.json().catch(function () { return {}; }).then(function (body) {
      if (response.ok) { return body; }
      if (response.status === 401) { return { error: 'Сессия кончилась. Откройте панель заново.' }; }
      if (response.status === 429) { return { error: 'Слишком много запросов подряд — подождите секунду.' }; }
      if (response.status >= 500) {
        return { error: body.error || ('Сервер не ответил (' + response.status + '). Повторите.') };
      }
      return { error: body.error || ('Сервер ответил ' + response.status + '.') };
    });
  }

  function offline() { return { error: 'Нет связи с сервером.' }; }

  function post(url, body) {
    return fetch(base + url, {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      credentials: 'same-origin', body: JSON.stringify(body),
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
        if (body && body.error) { hint(body.error); netFail(url, body.error); return {}; }
        netOk(url);
        return body;
      });
  }

  // Отказ сервера не должен выглядеть как «ничего нет»: пустой список без
  // объяснения читается как «работы нет» и «правок нет». Плашка остаётся,
  // пока запрос не пройдёт, и умеет повторить.
  const failures = {};
  const FAIL_NAMES = { '/api/edits': 'правки', '/api/edits/mine': 'ваши правки', '/api/todo': 'очередь работы',
                       '/api/cameras': 'камеры', '/api/roads': 'дороги', '/api/areas': 'местность',
                       '/api/places': 'названия мест', '/api/marks': 'метки на сегодня',
                       '/api/camera/additions': 'новые камеры', '/api/lanes/suggest': 'подсказки полос',
                       '/api/candidates': 'дома нейросети', '/api/points': 'точки' };

  function failKey(url) { return url.split('?')[0].replace(/\/[0-9a-f]{12,}$/, ''); }

  function netFail(url, text) {
    // Опрос предпросмотра сообщает о себе сам (кнопка и подсказка) — плашка тут лишняя.
    if (failKey(url) === '/api/preview') { return; }
    failures[failKey(url)] = text;
    showNetBanner();
  }

  function netOk(url) {
    const key = failKey(url);
    if (failures[key] !== undefined) { delete failures[key]; showNetBanner(); }
  }

  function showNetBanner() {
    if (!els.net) { return; }
    const keys = Object.keys(failures);
    els.net.innerHTML = '';
    els.net.hidden = !keys.length;
    if (!keys.length) { return; }
    const names = keys.map(function (key) { return FAIL_NAMES[key] || key; });
    els.net.appendChild(node('span', 'Не загрузилось: ' + names.join(', ') + ' — ' + failures[keys[0]]));
    els.net.appendChild(button('Повторить', '', retryFailed));
  }

  function retryFailed() {
    Object.keys(failures).forEach(function (key) { delete failures[key]; });
    showNetBanner();
    reloadEdits();
    loadCameras();
    if (sideTab === 'mine') { reloadMine(); }
  }

  // --- Мелочи интерфейса --------------------------------------------------

  let hintTimer = null;
  function hint(text, keep) {
    if (!els.hint) { return; }
    els.hint.textContent = text || '';
    clearTimeout(hintTimer);
    if (text && !keep) { hintTimer = setTimeout(function () { els.hint.textContent = ''; }, 7000); }
  }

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

  // Карточка справа: заголовок, подпись и ряд действий снизу.
  function openCard(title, subtitle) {
    els.card.hidden = false;
    els.side.hidden = true;
    els.card.innerHTML = '';
    els.card.appendChild(node('h3', title));
    if (subtitle) { els.card.appendChild(node('div', subtitle, 'sub')); }
  }

  function actions() {
    const row = node('div', '', 'acts');
    els.card.appendChild(row);
    return row;
  }

  function closeCard() {
    roadCard = null;
    els.card.hidden = true;
    els.card.innerHTML = '';
    els.side.hidden = false;
    current = null;
    setMovable(null);
    if (camForm) { camForm.destroy(); camForm = null; }
    if (camDraft) { camDraft = null; renderAdds(); }
    clearPicks();
    clearCardMarkers();
    if (dragger) { dragger.remove(); dragger = null; }
    setSource('rm-sel', []);
  }

  function showToast(text, items) {
    els.toast.innerHTML = '';
    els.toast.appendChild(node('span', text));
    items.forEach(function (item) { els.toast.appendChild(button(item[0], '', item[1])); });
    els.toast.classList.add('on');
  }

  function hideToast() { els.toast.classList.remove('on'); }

  // Беда — рядом с объектом и с повтором: обрыв связи частая причина.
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

  // --- Черновик и сохранение ------------------------------------------------
  //
  // Каждое действие — шаг черновика: на карте он синий, в строке сверху —
  // счётчик. «Сохранить» отправляет шаги по порядку; упавший шаг и всё после
  // него остаются в черновике с объяснением, сделанное не теряется.

  function stage(step) {
    step.stagedAt = Date.now();
    pending.push(step);
    renderPending();
    hint(step.label + ' — в черновике. Сохранить: Ctrl+S или кнопка сверху.');
  }

  // Автопроверка: правка, которая почти наверняка ошибочна, не уходит в
  // черновик молча — карточка называет, что не так, и даёт решить. Не запрет:
  // модератор бывает прав и против правила, но узнать о нём он должен ДО
  // публикации, а не из жалобы водителя.
  function stageChecked(step, warnings) {
    const list = (warnings || []).filter(Boolean);
    if (!list.length) { stage(step); return; }
    openCard('Проверьте перед добавлением', step.label);
    const ul = node('ul', '', 'muted');
    ul.style.margin = '8px 0 0 18px';
    ul.style.lineHeight = '1.6';
    list.forEach(function (text) { ul.appendChild(node('li', text)); });
    els.card.appendChild(ul);
    const row = actions();
    row.appendChild(button('Добавить всё равно', 'primary', function () { closeCard(); stage(step); }));
    row.appendChild(button('Отмена', 'ghost', closeCard));
  }

  // Наибольшее число полос по классу — то же, что MAX_LANES_BY_CLASS в map_edits.py.
  const MAX_LANES = { 1: 15, 2: 15, 3: 12, 4: 8, 5: 8, 6: 4, 7: 2 };

  function editStep(label, payload, before) {
    return {
      spec: { t: 'edit', label: label, payload: payload, before: before || null },
      label: label, at: pointOf(payload.geom), preview: previewOf(payload),
      run: function () { return post('/api/edit', payload); },
      revert: function (result) {
        if (before) {
          return post('/api/edit', Object.assign({}, before, { id: result.id, version: result.version,
                                                              status: before.status }));
        }
        return post('/api/edit/withdraw', { id: result.id, version: result.version });
      },
    };
  }

  function withdrawStep(edit) {
    return {
      spec: { t: 'withdraw', edit: edit },
      label: 'Отменить правку #' + edit.id + ' · ' + editLabel(edit), at: pointOf(edit.geom),
      preview: null, hides: edit.id,
      run: function () { return post('/api/edit/withdraw', { id: edit.id, version: edit.version }); },
      revert: function () {
        return post('/api/edit', Object.assign({}, edit, { version: edit.version + 1, status: ACCEPTED }));
      },
    };
  }

  // Несколько правок одним шагом: «сдвинуть» — это «скрыть здесь» и
  // «поставить там». Отменяются и возвращаются тоже вместе.
  function chain(label, steps) {
    return {
      spec: steps.every(function (x) { return x.spec; })
        ? { t: 'chain', label: label, steps: steps.map(function (x) { return x.spec; }) } : null,
      label: label, at: steps[0].at,
      trace: [].concat.apply([], steps.map(function (s) { return s.trace || []; })),
      marks: [].concat.apply([], steps.map(function (s) { return s.marks || []; })),
      adds: [].concat.apply([], steps.map(function (s) { return s.adds || []; })),
      cams: [].concat.apply([], steps.map(function (s) { return s.cams || []; })),
      camera: steps.some(function (s) { return s.camera; }),
      hides: [].concat.apply([], steps.map(function (s) { return s.hides || []; })),
      preview: steps.map(function (s) { return s.preview; }).filter(Boolean),
      run: function () {
        const results = [];
        return steps.reduce(function (promise, s) {
          return promise.then(function (prev) {
            if (prev && prev.error) { return prev; }
            return s.run().then(function (r) { if (!(r && r.error)) { results.push(r); } return r; });
          });
        }, Promise.resolve(null)).then(function (last) {
          if (last && last.error) {
            // Половина цепочки не должна остаться на сервере молча.
            return Promise.all(results.map(function (r, i) { return steps[i].revert(r); }))
              .then(function () { return last; });
          }
          return { results: results };
        });
      },
      revert: function (result) {
        return Promise.all(steps.map(function (s, i) { return s.revert(result.results[i]); }));
      },
    };
  }

  // --- Черновик переживает закрытую вкладку -----------------------------------
  //
  // Шаги, собранные из данных (правки, снятия, цепочки), хранятся в браузере и
  // предлагаются при следующем открытии. Шаги с камерами и метками на сегодня
  // собираются из замыканий и не восстанавливаются — об этом говорит вопрос.
  const DRAFT_KEY = 'radarmap.editor.draft.v1:' + base;
  // Пока черновик прошлого раза не принят или выброшен, пустой экран его не
  // стирает: запись удерживается с самой загрузки страницы.
  let draftOffer = (function () {
    try { return !!window.localStorage.getItem(DRAFT_KEY); } catch (error) { return false; }
  }());

  function persistDraft() {
    if (draftOffer) { return; }
    try {
      const specs = pending.map(function (step) { return step.spec; }).filter(Boolean);
      if (!specs.length) { window.localStorage.removeItem(DRAFT_KEY); return; }
      window.localStorage.setItem(DRAFT_KEY, JSON.stringify({ at: Date.now(), n: pending.length, steps: specs }));
    } catch (error) { /* хранилище закрыто — черновик живёт до закрытия вкладки */ }
  }

  function rebuildStep(spec) {
    if (spec.t === 'edit') { return editStep(spec.label, spec.payload, spec.before); }
    if (spec.t === 'withdraw') { return withdrawStep(spec.edit); }
    if (spec.t === 'chain') { return chain(spec.label, spec.steps.map(rebuildStep)); }
    if (spec.t === 'spread') {
      const restored = spreadStep(spec.label, spec.payload);
      if (spec.dry) { restored.spec.dry = spec.dry; }
      return restored;
    }
    return null;
  }

  function offerDraft() {
    let saved = null;
    try { saved = JSON.parse(window.localStorage.getItem(DRAFT_KEY) || 'null'); } catch (error) { saved = null; }
    if (!saved || !Array.isArray(saved.steps) || !saved.steps.length || pending.length) {
      draftOffer = false;
      persistDraft();
      return;
    }
    draftOffer = true;
    const when = new Date(saved.at).toLocaleString('ru-RU', { day: 'numeric', month: 'long', hour: '2-digit', minute: '2-digit' });
    const lost = saved.n > saved.steps.length ? ' (ещё ' + (saved.n - saved.steps.length) + ' шагов с камерами и метками не восстановить)' : '';
    showToast('Остался несохранённый черновик от ' + when + ': шагов ' + saved.steps.length + lost,
              [['Восстановить', function () {
                draftOffer = false;
                hideToast();
                const steps = saved.steps.map(rebuildStep).filter(Boolean);
                steps.forEach(function (step) { pending.push(step); });
                renderPending();
                if (steps[0] && steps[0].at) { map.jumpTo({ center: steps[0].at, zoom: Math.max(map.getZoom(), 17) }); }
                hint('Черновик восстановлен — проверьте и нажмите «Сохранить».');
              }], ['Выбросить', function () {
                draftOffer = false;
                hideToast();
                try { window.localStorage.removeItem(DRAFT_KEY); } catch (error) { /* ничего */ }
              }]]);
  }

  function renderPending() {
    const n = pending.length;
    els.pendingText.innerHTML = '';
    if (n) {
      els.pendingText.appendChild(document.createTextNode('Не сохранено: '));
      els.pendingText.appendChild(node('b', String(n)));
      els.pendingText.title = pending.map(function (s, i) { return (i + 1) + '. ' + s.label; }).join('\n');
    } else {
      els.pendingText.textContent = 'Всё сохранено';
      els.pendingText.title = '';
    }
    els.save.disabled = !n;
    els.save.textContent = n ? 'Сохранить (' + n + ')' : 'Сохранить';
    els.discard.hidden = !n;
    els.savebar.classList.toggle('dirty', !!n);
    renderEdits();
    renderCameras();
    renderMarks();
    renderAdds();
    renderTraces();
    persistDraft();
    liveSync(live.saving);
    if (sideTab === 'mine') { reloadMine(); }
  }

  function saveAll() {
    if (!pending.length) { return; }
    live.saving = true;
    els.save.disabled = true;
    els.save.textContent = 'Сохраняю…';
    const done = [];
    function next() {
      if (!pending.length) { return Promise.resolve(null); }
      const step = pending[0];
      return step.run().then(function (result) {
        if (result && result.error) { return { step: step, error: result.error }; }
        done.push({ step: step, result: result });
        pending.shift();
        return next();
      });
    }
    next().then(function (failed) {
      renderPending();
      live.saving = false;
      // Что сервер сделал при сохранении сам («на всю улицу», вторая рука),
      // в тайл с черновиком не попало — эти места перерисовываем.
      const after = [];
      done.forEach(function (d) {
        [].concat(d.result && d.result.results ? d.result.results : d.result).forEach(function (r) {
          if (r && r.approval) { after.push(d.step.at); }
          ((r && r.made) || []).forEach(function (m) { after.push(m.geom || d.step.at); });
        });
      });
      liveMark(after.filter(Boolean));
      if (done.length) {
        saved.push(done);
        const second = done.filter(function (d) {
          return [].concat(d.result && d.result.results ? d.result.results : d.result)
            .some(function (r) { return r && r.approval; });
        }).length;
        const pieces = done.reduce(function (n, d) {
          return [].concat(d.result && d.result.results ? d.result.results : d.result)
            .reduce(function (m, r) { return m + ((r && Array.isArray(r.made)) ? r.made.length : 0); }, n);
        }, 0);
        savedText = 'Сохранено: ' + done.length + (pieces ? ' · участков: ' + pieces : '') +
                    (second ? ' · ждут второго модератора: ' + second : '') +
                    (failed ? ' · остальное в черновике' : '');
        showToast(savedText, [['Вернуть', undoSaved]]);
        clearTimeout(toastTimer);
        toastTimer = setTimeout(hideToast, 9000);
      }
      if (failed) {
        problem('Не сохранилось «' + failed.step.label + '»: ' + failed.error, failed.step.at, saveAll);
      } else {
        hint('Сохранено. На карте у водителей — после публикации владельцем.');
      }
      walking = false;
      reloadEdits();
      if (!failed) { runAfterSave().then(offerSegmentDone); }
      if (done.some(function (d) { return d.step.camera; })) { loadCameras(); }
    });
  }

  function undoSaved() {
    const batch = saved.pop();
    hideToast();
    if (!batch) { hint('Возвращать нечего.'); return; }
    liveMark(batch.map(function (d) {
      const sink = { drafts: [], hidden: [], geoms: [] };
      liveWalk(d.step.spec, sink);
      return sink.geoms.length ? sink.geoms : [d.step.at];
    }).reduce(function (all, list) { return all.concat(list); }, []).filter(Boolean));
    Promise.all(batch.slice().reverse().map(function (d) { return d.step.revert(d.result); }))
      .then(function (results) {
        const flat = [];
        results.forEach(function (r) { [].concat(r || []).forEach(function (x) { flat.push(x); }); });
        const failed = flat.filter(function (r) { return r && r.error; })[0];
        hint(failed ? 'Вернулось не всё: ' + failed.error : 'Вернул сохранённое: ' + batch.length + '.');
        reloadEdits();
        loadCameras();
      });
  }

  function undo() {
    if (drawing && drawing.points.length) {
      drawing.points.pop();
      drawing.joins.pop();
      renderDrawing();
      return;
    }
    if (pending.length) {
      const step = pending.pop();
      renderPending();
      hint('Убрано из черновика: ' + step.label + '.');
      return;
    }
    if (saved.length) { undoSaved(); return; }
    hint('Отменять нечего.');
  }

  function discardAll() {
    if (!pending.length) { return; }
    if (!window.confirm('Убрать из черновика всё несохранённое (' + pending.length + ')?')) { return; }
    pending = [];
    renderPending();
    hint('Черновик очищен.');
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

  function headingWords(degrees) {
    return 'направление: ' + compass(degrees) + ' (' + Math.round(degrees) + '°)';
  }

  function turnKind(fromArm, toArm) {
    const angle = ((toArm - (fromArm + 180) + 540) % 360) - 180;
    if (Math.abs(angle) >= 150) { return 'no_u_turn'; }
    if (angle <= -30) { return 'no_left_turn'; }
    if (angle >= 30) { return 'no_right_turn'; }
    return 'no_straight_on';
  }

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

  function pointOf(geom) {
    if (!Array.isArray(geom) || !geom.length) { return null; }
    return Array.isArray(geom[0]) ? geom[0] : geom;
  }

  function centroid(ring) {
    let x = 0, y = 0;
    ring.forEach(function (p) { x += p[0]; y += p[1]; });
    return [x / ring.length, y / ring.length];
  }

  function boxAround(points, pad) {
    let south = 90, west = 180, north = -90, east = -180;
    points.forEach(function (p) {
      south = Math.min(south, p[1]); north = Math.max(north, p[1]);
      west = Math.min(west, p[0]); east = Math.max(east, p[0]);
    });
    return [south - pad, west - pad, north + pad, east + pad];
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

  // Упрощение по Дугласу — Пекеру в метрах: контур из тайла несёт вершину на
  // каждый метр дуги, тянуть их по одной никто не станет.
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

  // --- Карта --------------------------------------------------------------

  const DAY_KEY = 'rm.editor.day';
  function daylight() {
    try { return window.localStorage.getItem(DAY_KEY) !== '0'; } catch (e) { return true; }
  }
  function setDaylight(on) {
    try { window.localStorage.setItem(DAY_KEY, on ? '1' : '0'); } catch (e) { /* приватное окно */ }
  }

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
        ['center', 'zoom', 'bearing', 'pitch'].forEach(function (key) { delete style[key]; });
        if (style.sources.radar) { radarTiles = style.sources.radar.tiles.slice(); }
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

  // Что последним ушло в источник. Перерисовка пачки трогает все слои, но
  // setData заставляет карту заново резать и рисовать источник — поэтому
  // неизменившийся слой не переписываем.
  const lastData = {};

  function setSource(id, features) {
    if (!map || !map.getSource(id)) { return; }
    const key = JSON.stringify(features);
    if (lastData[id] === key) { return; }
    lastData[id] = key;
    map.getSource(id).setData({ type: 'FeatureCollection', features: features });
  }

  // Метры → пиксели на широте Ташкента (512-пиксельные тайлы): 58 807 м на
  // пиксель при зуме 0. Своя дорога — той же ширины, что соседняя.
  // Сдвиг линии в метрах → пиксели на зуме (как metersWide, без запаса).
  function metersOffset(property) {
    return ['interpolate', ['exponential', 2], ['zoom'],
            12, ['*', ['get', property], 4096 / 58807],
            22, ['*', ['get', property], 4194304 / 58807]];
  }

  function metersWide(property, extra) {
    return ['interpolate', ['exponential', 2], ['zoom'],
            12, ['+', extra + 1, ['*', ['get', property], 4096 / 58807]],
            22, ['+', extra, ['*', ['get', property], 4194304 / 58807]]];
  }

  function addOverlay() {
    registerIcons();
    const empty = { type: 'geojson', data: { type: 'FeatureCollection', features: [] } };
    ['rm-locks', 'rm-areas', 'rm-lines', 'rm-handles', 'rm-cands', 'rm-picks', 'rm-cams',
     'rm-held', 'rm-draft', 'rm-sel', 'rm-sugg', 'rm-move', 'rm-trace', 'rm-ghost', 'rm-live', 'rm-adds',
     'rm-cones', 'rm-cover', 'rm-venues', 'rm-houses', 'rm-hints', 'rm-hintlines', 'rm-dens', 'rm-sketch'].forEach(function (id) {
      if (!map.getSource(id)) { map.addSource(id, JSON.parse(JSON.stringify(empty))); delete lastData[id]; }
    });
    const font = ['Noto Sans Regular'];
    const day = daylight();
    const ink = day ? '#1d2026' : '#e6e9ee', halo = day ? '#ffffff' : '#16181c';
    const layers = [
      // «Где ездят»: плотность проездов за 30 дней — синяя подложка под правками.
      { id: 'rm-dens-heat', type: 'heatmap', source: 'rm-dens', minzoom: 15,
        paint: { 'heatmap-weight': ['interpolate', ['linear'], ['get', 'w'], 0, 0.15, 10, 0.6, 40, 1],
                 'heatmap-intensity': ['interpolate', ['linear'], ['zoom'], 15, 0.8, 20, 2.2],
                 'heatmap-radius': ['interpolate', ['linear'], ['zoom'], 15, 5, 18, 14, 21, 38],
                 'heatmap-opacity': 0.75,
                 'heatmap-color': ['interpolate', ['linear'], ['heatmap-density'], 0, 'rgba(59,130,246,0)',
                                   0.2, 'rgba(96,165,250,0.45)', 0.5, 'rgba(37,99,235,0.7)',
                                   0.8, 'rgba(124,58,237,0.85)', 1, 'rgba(192,38,211,0.95)'] } },
      { id: 'rm-locks-fill', type: 'fill', source: 'rm-locks',
        paint: { 'fill-color': '#64748b', 'fill-opacity': 0.10 } },
      { id: 'rm-locks-line', type: 'line', source: 'rm-locks',
        paint: { 'line-color': '#64748b', 'line-width': 2, 'line-dasharray': [3, 2] } },
      { id: 'rm-cands-fill', type: 'fill', source: 'rm-cands',
        paint: { 'fill-color': '#3cdcff', 'fill-opacity': 0.18 } },
      { id: 'rm-cands-line', type: 'line', source: 'rm-cands',
        paint: { 'line-color': '#1a9fc0', 'line-width': 1.5, 'line-dasharray': [2, 1] } },
      { id: 'rm-areas-fill', type: 'fill', source: 'rm-areas',
        paint: { 'fill-color': ['get', 'fill'], 'fill-opacity': 0.55 } },
      { id: 'rm-areas-line', type: 'line', source: 'rm-areas',
        paint: { 'line-color': ['get', 'colour'], 'line-width': 2, 'line-dasharray': [3, 2] } },
      // Покрытие участков — своими цветами, не цветами правок: бирюзовая кайма —
      // проверен, индиго — в работе, оранжевая — изменился после проверки.
      { id: 'rm-cover-glow', type: 'line', source: 'rm-cover', layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': ['get', 'colour'], 'line-opacity': 0.28,
                 'line-width': ['interpolate', ['linear'], ['zoom'], 14, 7, 19, 26] } },
      { id: 'rm-cover-line', type: 'line', source: 'rm-cover', layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': ['get', 'colour'], 'line-opacity': 0.9,
                 'line-width': ['interpolate', ['linear'], ['zoom'], 14, 2, 19, 4], 'line-offset': 0 } },
      { id: 'rm-lines-attrs', type: 'line', source: 'rm-lines', filter: ['==', ['get', 'what'], 'attrs'],
        layout: { 'line-cap': 'round' },
        paint: { 'line-color': ['get', 'colour'], 'line-width': 3, 'line-dasharray': [1.2, 2], 'line-opacity': 0.9 } },
      { id: 'rm-lines-case', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'road'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': day ? '#8b8f96' : '#5b6069', 'line-width': metersWide('w', 3) } },
      { id: 'rm-lines-body', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'road'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': day ? '#ffffff' : '#3b3f46', 'line-width': metersWide('w', 0) } },
      { id: 'rm-lines-state', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'road'],
        paint: { 'line-color': ['get', 'colour'], 'line-width': 3, 'line-dasharray': [4, 2] } },
      { id: 'rm-lines-removed', type: 'line', source: 'rm-lines',
        filter: ['==', ['get', 'what'], 'removed'],
        paint: { 'line-color': '#e5484d', 'line-width': 4, 'line-dasharray': [2, 1.5],
                 'line-opacity': 0.9 } },
      { id: 'rm-move-line', type: 'line', source: 'rm-move', filter: ['==', ['geometry-type'], 'LineString'],
        paint: { 'line-color': ['case', ['==', ['get', 'bad'], 1], '#d93025', '#0b62d0'], 'line-width': 2.5,
                 'line-dasharray': [2, 1.5] } },
      { id: 'rm-move-dot', type: 'circle', source: 'rm-move', filter: ['==', ['geometry-type'], 'Point'],
        paint: { 'circle-radius': ['case', ['has', 'start'], 5, 9],
                 'circle-color': ['case', ['has', 'start'], '#ffffff', ['==', ['get', 'bad'], 1], '#d93025', '#0b62d0'],
                 'circle-opacity': ['case', ['has', 'start'], 1, 0.35],
                 'circle-stroke-color': ['case', ['==', ['get', 'bad'], 1], '#d93025', '#0b62d0'],
                 'circle-stroke-width': 2.5 } },
      { id: 'rm-sel-line', type: 'line', source: 'rm-sel',
        paint: { 'line-color': '#0b62d0', 'line-width': 7, 'line-opacity': 0.35 } },
      { id: 'rm-picks-line', type: 'line', source: 'rm-picks', layout: { 'line-cap': 'round' },
        paint: { 'line-color': ['get', 'colour'], 'line-width': 7, 'line-opacity': 0.8 } },
      { id: 'rm-held-line', type: 'line', source: 'rm-held',
        paint: { 'line-color': PENDING_COLOUR, 'line-width': 3, 'line-opacity': 0.7,
                 'line-dasharray': [2, 1.5] } },
      { id: 'rm-draft-fill', type: 'fill', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'Polygon'],
        paint: { 'fill-color': PENDING_COLOUR, 'fill-opacity': 0.18 } },
      { id: 'rm-draft-ring', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'Polygon'],
        paint: { 'line-color': PENDING_COLOUR, 'line-width': 3 } },
      { id: 'rm-draft-case', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'LineString'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': day ? '#8b8f96' : '#5b6069', 'line-width': metersWide('w', 3) } },
      { id: 'rm-draft-body', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'LineString'],
        layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': day ? '#ffffff' : '#3b3f46', 'line-width': metersWide('w', 0) } },
      { id: 'rm-draft-dash', type: 'line', source: 'rm-draft',
        filter: ['==', ['geometry-type'], 'LineString'],
        paint: { 'line-color': PENDING_COLOUR, 'line-width': 2, 'line-dasharray': [3, 2] } },
      // Издали — точка цвета типа; вблизи — значок, а под ним ореол состояния
      // (жалоба, под вопросом, решение, перенос в черновике). Обычная камера
      // ореола не имеет: ей нечего сообщать.
      { id: 'rm-cams', type: 'circle', source: 'rm-cams', minzoom: 11,
        paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 11, 3, 15, 9, 18, 19],
                 'circle-color': ['step', ['zoom'], ['get', 'colour'], 15, ['get', 'halo']],
                 'circle-opacity': ['step', ['zoom'], 1, 15, ['case', ['get', 'haloOn'], 0.45, 0.01]],
                 'circle-stroke-color': '#ffffff',
                 'circle-stroke-width': ['interpolate', ['linear'], ['zoom'], 14, 2, 15, 0] } },
      { id: 'rm-cams-icon', type: 'symbol', source: 'rm-cams', minzoom: 15,
        layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                  'icon-size': ['interpolate', ['linear'], ['zoom'], 15, 0.6, 18, 0.95] } },
      // Новые камеры из конструктора: ореол — где они на пути к водителям
      // (синий — не сохранено, жёлтый — ждёт выпуска базы, зелёный — в базе).
      { id: 'rm-adds-halo', type: 'circle', source: 'rm-adds', minzoom: 12,
        filter: ['==', ['geometry-type'], 'Point'],
        paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 12, 7, 18, 19],
                 'circle-color': ['get', 'halo'], 'circle-opacity': 0.45 } },
      // Сектор обзора: куда смотрит камера. Синий — то, что ставится сейчас,
      // жёлтый — новая камера ждёт выпуска базы, серый — сторона, известная
      // базе у существующих камер.
      { id: 'rm-cones-fill', type: 'fill', source: 'rm-cones', minzoom: 13,
        paint: { 'fill-color': ['get', 'colour'], 'fill-opacity': ['case', ['get', 'live'], 0.28, 0.16] } },
      { id: 'rm-cones-line', type: 'line', source: 'rm-cones', minzoom: 13,
        paint: { 'line-color': ['get', 'colour'], 'line-width': ['case', ['get', 'live'], 2, 1],
                 'line-opacity': 0.8 } },
      { id: 'rm-adds-icon', type: 'symbol', source: 'rm-adds', minzoom: 12,
        layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                  'icon-size': ['interpolate', ['linear'], ['zoom'], 12, 0.55, 18, 0.95] } },
      { id: 'rm-live-icon', type: 'symbol', source: 'rm-live', minzoom: 12,
        layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                  'icon-size': ['interpolate', ['linear'], ['zoom'], 12, 0.5, 18, 1],
                  'text-field': ['get', 'left'], 'text-font': font, 'text-size': 10,
                  'text-offset': [0, 1.6], 'text-anchor': 'top', 'text-optional': true },
        paint: { 'icon-opacity': ['case', ['get', 'confirmed'], 1, 0.55],
                 'text-color': ink, 'text-halo-color': halo, 'text-halo-width': 1.5 } },
      { id: 'rm-trace-line', type: 'line', source: 'rm-trace', filter: ['==', ['geometry-type'], 'LineString'],
        paint: { 'line-color': '#5f6670', 'line-width': 1.6, 'line-dasharray': [2, 2] } },
      { id: 'rm-trace-label', type: 'symbol', source: 'rm-trace', filter: ['==', ['geometry-type'], 'LineString'],
        layout: { 'symbol-placement': 'line-center', 'text-field': ['get', 'label'], 'text-font': font,
                  'text-size': 11, 'text-offset': [0, -0.8] },
        paint: { 'text-color': ink, 'text-halo-color': halo, 'text-halo-width': 1.5 } },
      { id: 'rm-trace-icon', type: 'symbol', source: 'rm-trace', filter: ['==', ['geometry-type'], 'Point'],
        layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                  'icon-size': ['interpolate', ['linear'], ['zoom'], 13, 0.55, 18, 0.95] } },
      { id: 'rm-ghost', type: 'symbol', source: 'rm-ghost',
        layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                  'icon-size': 0.95 },
        paint: { 'icon-opacity': 0.85 } },
      { id: 'rm-cams-label', type: 'symbol', source: 'rm-cams', minzoom: 16,
        layout: { 'text-field': ['get', 'label'], 'text-font': font, 'text-size': 11,
                  'text-offset': [0, 1.2], 'text-anchor': 'top', 'text-optional': true },
        paint: { 'text-color': ink, 'text-halo-color': halo, 'text-halo-width': 1.5 } },
      { id: 'rm-hintlines-line', type: 'line', source: 'rm-hintlines', minzoom: 14,
        layout: { 'line-cap': 'round' },
        paint: { 'line-color': ['get', 'colour'], 'line-width': 3, 'line-dasharray': [1.5, 1.5], 'line-opacity': 0.85 } },
      { id: 'rm-houses-label', type: 'symbol', source: 'rm-houses', minzoom: 18,
        layout: { 'text-field': ['get', 'label'], 'text-font': font, 'text-size': 11, 'text-allow-overlap': false },
        paint: { 'text-color': '#4b5563', 'text-halo-color': halo, 'text-halo-width': 1.4 } },
      { id: 'rm-venues-dot', type: 'circle', source: 'rm-venues', minzoom: 16,
        paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 16, 4, 19, 8], 'circle-color': '#7c3aed',
                 'circle-stroke-color': '#ffffff', 'circle-stroke-width': 2 } },
      { id: 'rm-venues-label', type: 'symbol', source: 'rm-venues', minzoom: 17,
        layout: { 'text-field': ['get', 'label'], 'text-font': font, 'text-size': 11, 'text-offset': [0, 1.2],
                  'text-anchor': 'top', 'text-optional': true },
        paint: { 'text-color': '#6d28d9', 'text-halo-color': halo, 'text-halo-width': 1.5 } },
      { id: 'rm-hints-dot', type: 'circle', source: 'rm-hints', minzoom: 14,
        paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 14, 6, 19, 11], 'circle-color': ['get', 'colour'],
                 'circle-opacity': 0.9, 'circle-stroke-color': '#ffffff', 'circle-stroke-width': 2 } },
      { id: 'rm-hints-label', type: 'symbol', source: 'rm-hints', minzoom: 16,
        layout: { 'text-field': ['get', 'label'], 'text-font': font, 'text-size': 11, 'text-offset': [0, 1.5],
                  'text-anchor': 'top', 'text-optional': true },
        paint: { 'text-color': ink, 'text-halo-color': halo, 'text-halo-width': 1.5 } },
      { id: 'rm-sugg', type: 'circle', source: 'rm-sugg', minzoom: 14,
        paint: { 'circle-radius': 10, 'circle-color': '#ffffff', 'circle-stroke-color': '#7c3aed',
                 'circle-stroke-width': 2, 'circle-opacity': 0.95 } },
      { id: 'rm-sugg-label', type: 'symbol', source: 'rm-sugg', minzoom: 14,
        layout: { 'text-field': ['get', 'label'], 'text-font': ['Noto Sans Bold'], 'text-size': 11,
                  'text-allow-overlap': true },
        paint: { 'text-color': '#7c3aed' } },
      // У точки со значком кружок — цветной ореол состояния под значком:
      // синий — не сохранено, жёлтый — ждёт публикации, зелёный — у водителей.
      { id: 'rm-handles', type: 'circle', source: 'rm-handles',
        paint: { 'circle-radius': ['case', ['has', 'icon'], ['interpolate', ['linear'], ['zoom'], 13, 8, 18, 17],
                                   ['interpolate', ['linear'], ['zoom'], 13, 3, 18, 7]],
                 'circle-color': ['get', 'colour'],
                 'circle-opacity': ['case', ['has', 'icon'], 0.55, 1],
                 'circle-stroke-color': '#ffffff', 'circle-stroke-width': ['case', ['has', 'icon'], 0, 2] } },
      { id: 'rm-icons', type: 'symbol', source: 'rm-handles', filter: ['has', 'icon'],
        layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                  'icon-rotate': ['coalesce', ['get', 'rot'], 0], 'icon-rotation-alignment': 'map',
                  'icon-size': ['interpolate', ['linear'], ['zoom'], 13, 0.55, 18, 1] } },
      // У значка подписи нет: что это, говорит сам рисунок и подсказка при наведении.
      { id: 'rm-icons-limit', type: 'symbol', source: 'rm-handles', filter: ['has', 'limit'],
        layout: { 'text-field': ['get', 'limit'], 'text-font': font, 'text-allow-overlap': true,
                  'text-ignore-placement': true,
                  'text-size': ['interpolate', ['linear'], ['zoom'], 13, 7, 18, 12] },
        paint: { 'text-color': '#1d2026' } },
      { id: 'rm-sketch-ribbon', type: 'line', source: 'rm-sketch', filter: ['==', ['get', 'what'], 'ribbon'],
        layout: { 'line-cap': 'butt', 'line-join': 'round' },
        paint: { 'line-color': day ? '#c9ccd2' : '#4a4f58', 'line-opacity': 0.85, 'line-width': metersWide('w', 0),
                 'line-offset': metersOffset('off') } },
      { id: 'rm-sketch-lines', type: 'line', source: 'rm-sketch',
        filter: ['in', ['get', 'what'], ['literal', ['divider', 'centre']]],
        paint: { 'line-color': ['case', ['==', ['get', 'what'], 'centre'], '#ffb020', '#ffffff'],
                 'line-width': 1.6, 'line-dasharray': ['literal', [3, 3]], 'line-offset': metersOffset('off') } },
      { id: 'rm-sketch-label', type: 'symbol', source: 'rm-sketch', filter: ['==', ['get', 'what'], 'label'],
        layout: { 'text-field': ['get', 'text'], 'text-font': font, 'text-size': 13, 'text-allow-overlap': true,
                  'text-ignore-placement': true },
        paint: { 'text-color': PENDING_COLOUR, 'text-halo-color': halo, 'text-halo-width': 2 } },
      { id: 'rm-handles-label', type: 'symbol', source: 'rm-handles', minzoom: 17, filter: ['!', ['has', 'icon']],
        layout: { 'text-field': ['get', 'label'], 'text-font': font, 'text-size': 11,
                  'text-offset': [0, 1.3], 'text-anchor': 'top', 'text-optional': true },
        paint: { 'text-color': ink, 'text-halo-color': halo, 'text-halo-width': 1.5 } },
    ];
    layers.forEach(function (layer) { if (!map.getLayer(layer.id)) { map.addLayer(layer); } });
    applyLayerToggles();
    applyRoadsOnly();
    renderEdits();
    renderCameras();
    renderCandidates();
    renderSuggestions();
    renderDrawing();
    renderCoverage();
    renderPlaces();
    renderHints();
    renderDensity();
  }

  // --- Умные полосы --------------------------------------------------------
  //
  // Сервер предлагает число полос куску улицы без полос — по соседним кускам
  // той же улицы, где полосы размечены. На карте — фиолетовые кружки «4?».

  function renderSuggestions() {
    setSource('rm-sugg', suggestionsOn ? suggestions.map(function (item, index) {
      return { type: 'Feature', properties: { index: index, label: item.lanes + '?' },
               geometry: { type: 'Point', coordinates: item.point } };
    }) : []);
  }

  function suggestionStep(item) {
    return editStep('Полосы ' + item.lanes + ' · ' + item.name,
                    { kind: 'lanes', geom: item.point, raw: item.raw, anchor: item.anchor,
                      fingerprint: item.fingerprint, props: { lanes: item.lanes },
                      note: 'подсказка: как у соседних кусков улицы', status: ACCEPTED }, null);
  }

  function acceptAllSuggestions() {
    if (!suggestions.length) { return; }
    suggestions.slice(0, 30).forEach(function (item) { rememberSpot(item.raw || item.point); });
    stage(chain('Полосы по подсказкам · ' + suggestions.length, suggestions.map(suggestionStep)));
    suggestions = [];
    renderSuggestions();
    renderTodo();
  }

  function showSuggestion(index) {
    const item = suggestions[index];
    if (!item) { return; }
    closeCard();
    current = { kind: 'lanes', geom: item.point, raw: item.raw, anchor: item.anchor,
                fingerprint: item.fingerprint, props: { lanes: item.lanes }, note: '' };
    showLanesCard(item.anchor, null);
    els.card.insertBefore(node('div', 'Подсказка: у соседних кусков «' + item.name + '» — ' + item.lanes +
                               ' полос. Проверьте и нажмите Enter.', 'muted'), els.card.children[2] || null);
    suggestions.splice(index, 1);
    renderSuggestions();
  }

  function applyLayerToggles() {
    if (!map) { return; }
    const camsOn = !els.lyrCams || els.lyrCams.checked;
    const mineOn = !els.lyrMine || els.lyrMine.checked;
    ['rm-cams', 'rm-cams-icon', 'rm-cams-label', 'rm-live-icon', 'rm-adds-halo', 'rm-adds-icon', 'rm-cones-fill',
     'rm-cones-line']
      .forEach(function (id) {
      if (map.getLayer(id)) { map.setLayoutProperty(id, 'visibility', camsOn ? 'visible' : 'none'); }
    });
    ['rm-locks-fill', 'rm-locks-line', 'rm-areas-fill', 'rm-areas-line', 'rm-lines-case',
     'rm-lines-body', 'rm-lines-state', 'rm-lines-removed', 'rm-lines-attrs', 'rm-handles', 'rm-icons', 'rm-handles-label']
      .forEach(function (id) {
        if (map.getLayer(id)) { map.setLayoutProperty(id, 'visibility', mineOn ? 'visible' : 'none'); }
      });
  }

  // --- Своя работа на карте ------------------------------------------------

  function editLabel(edit) {
    const props = edit.props || {};
    if (edit.kind === 'point') { return POINTS[props.point] || 'Обстановка'; }
    if (edit.kind === 'point_hide') { return 'Скрыт: ' + (POINTS[props.point] || 'объект'); }
    if (edit.kind === 'area') { return AREAS[props.area] || 'Местность'; }
    if (edit.kind === 'maxspeed') { return 'Ограничение ' + (props.limit || '?') + (props.both === false ? ' (в одну сторону)' : ''); }
    if (edit.kind === 'geometry') { return 'Своя дорога · ' + className(props.cls).toLowerCase() + (props.replace ? ' (поправлена)' : ''); }
    if (edit.kind === 'lane_layout') { return 'Разметка полос · ' + layoutSummary({ fwd: props.fwd || [], bwd: props.bwd || [] }); }
    if (edit.kind === 'road_attrs') { return 'Свойства дороги · ' + attrNames(props); }
    if (edit.kind === 'hide_generated') { return 'Скрыто: ' + (GENERATED_NAMES[props.what] || 'нарисованное сборкой').toLowerCase(); }
    if (edit.kind === 'area_hide') { return 'Скрыт ' + (props.what === 'island' ? 'островок' : 'дом') + ' OSM'; }
    if (edit.kind === 'address') { return 'Адрес · ' + (props.street || '') + ' ' + (props.number || ''); }
    if (edit.kind === 'venue') { return (VENUE_OPS[props.op] || 'Место') + ' · ' + (props.name || kindWord(props.kind)); }
    if (edit.kind === 'street_alias') { return (props.old ? 'Бывшее название' : 'Другое название') + ' · ' + (props.alias || ''); }
    return (NAMES[edit.kind] || edit.kind) + (props.lanes ? ' · ' + props.lanes : '');
  }

  // Как правка выглядит, пока она в черновике: те же фигуры, синим.
  function previewOf(payload) {
    return { kind: payload.kind, geom: payload.geom, props: payload.props || {},
             label: editLabel(payload) };
  }

  function featuresOf(item, colour, id, label) {
    const out = { areas: [], lines: [], handles: [], locks: [] };
    const geom = item.geom, props = item.props || {};
    if (item.kind === 'lock' && Array.isArray(geom) && !Array.isArray(geom[0])) {
      out.locks.push({ type: 'Feature', properties: { id: id },
                       geometry: { type: 'Polygon', coordinates: [circle(geom, props.radius || 120)] } });
      return out;
    }
    if (item.kind === 'area' && Array.isArray(geom) && geom.length >= 3) {
      out.areas.push({ type: 'Feature', properties: { id: id, colour: colour,
                                                      fill: AREA_FILL[props.area] || '#cfc8bd' },
                       geometry: { type: 'Polygon', coordinates: [geom.concat([geom[0]])] } });
    } else if ((item.kind === 'road_attrs' || item.kind === 'lane_layout' || item.kind === 'street_alias') &&
               Array.isArray(geom) && geom.length >= 2 && Array.isArray(geom[0])) {
      out.lines.push({ type: 'Feature', properties: { id: id, colour: colour, what: 'attrs' },
                       geometry: { type: 'LineString', coordinates: geom } });
    } else if ((item.kind === 'geometry' || item.kind === 'remove') && Array.isArray(geom) && geom.length >= 2) {
      out.lines.push({ type: 'Feature',
                       properties: { id: id, colour: colour,
                                     what: item.kind === 'geometry' ? 'road' : 'removed',
                                     w: classWidth(props.cls || 6, props.lanes) },
                       geometry: { type: 'LineString', coordinates: geom } });
    }
    const at = Array.isArray(geom) && Array.isArray(geom[0])
      ? (item.kind === 'area' ? centroid(geom) : geom[0]) : geom;
    if (item.kind === 'address' && Array.isArray(props.entrance) && props.entrance.length === 2 &&
        Array.isArray(geom) && !Array.isArray(geom[0])) {
      out.handles.push({ type: 'Feature', properties: { id: id, colour: colour, label: '↳ вход' },
                         geometry: { type: 'Point', coordinates: [props.entrance[1], props.entrance[0]] } });
    }
    if (at && isFinite(at[0])) {
      const properties = { id: id, colour: colour, label: label };
      if (item.kind === 'point' && ICON_SVG[props.point]) { properties.icon = 'rm-pt-' + props.point; }
      if (item.kind === 'point_hide' || item.kind === 'hide_generated' || item.kind === 'area_hide') { properties.icon = 'rm-pt-hide'; }
      if (ICON_SVG['k-' + item.kind]) {
        properties.icon = 'rm-pt-k-' + item.kind;
        // Поворачивается только стрелка одностороннего: знак — это знак.
        if (item.kind === 'oneway' && isFinite(props.bearing)) { properties.rot = Number(props.bearing); }
        if (item.kind === 'maxspeed' && props.limit) { properties.limit = String(props.limit); }
      }
      out.handles.push({ type: 'Feature', properties: properties,
                         geometry: { type: 'Point', coordinates: at } });
    }
    return out;
  }

  function renderEdits() {
    const all = { areas: [], lines: [], handles: [], locks: [] };
    const hidden = {};
    pending.forEach(function (step) { [].concat(step.hides || []).forEach(function (id) { hidden[id] = true; }); });
    function add(parts) { Object.keys(all).forEach(function (k) { all[k] = all[k].concat(parts[k]); }); }
    editsInFrame.forEach(function (edit) {
      if (hidden[edit.id] || !editShown(edit)) { return; }
      add(featuresOf(edit, stateOf(edit).colour, edit.id, editLabel(edit)));
    });
    pending.forEach(function (step) {
      [].concat(step.preview || []).forEach(function (p) {
        if (p) { add(featuresOf(p, PENDING_COLOUR, 0, p.label + ' · не сохранено')); }
      });
    });
    setSource('rm-locks', all.locks);
    setSource('rm-areas', all.areas);
    setSource('rm-lines', all.lines);
    setSource('rm-handles', all.handles);
    renderSketch();
  }

  function renderCandidates() {
    const on = els.lyrCand && els.lyrCand.checked;
    setSource('rm-cands', on ? candidatesInFrame.map(function (house, index) {
      return { type: 'Feature', properties: { index: index },
               geometry: { type: 'Polygon', coordinates: [house.points.concat([house.points[0]])] } };
    }) : []);
  }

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
      renderEdits();
      hintsInFrame = [];
      venuesInFrame = [];
      housesInFrame = [];
      renderHints();
      renderPlaces();
      renderTodoMessage('Приблизьте карту — работа и правки видны с района.');
      return Promise.resolve();
    }
    const box = frameBox(0.3);
    loadMarks(box, signal);
    loadAdds(box, signal);
    const edits = get('/api/edits' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      editsInFrame = data.edits || [];
      editsInFrame.forEach(function (edit) { known[edit.id] = edit; });
      renderEdits();
      if (sideTab === 'mine') { reloadMine(); }
    });
    if (els.lyrCand && els.lyrCand.checked && map.getZoom() >= 16) {
      get('/api/candidates' + boxQuery(box), signal).then(function (data) {
        if (!data || data.aborted) { return; }
        candidatesInFrame = data.houses || [];
        renderCandidates();
      });
    }
    loadPlaces(box, signal);
    loadHints(box, signal);
    loadDensity(box, signal);
    reloadTodo(signal);
    reloadCoverage();
    return edits;
  }

  // --- Камеры -------------------------------------------------------------

  const CAMERA_KIND = { c: 'Камера', r: 'Радар', i: 'Интеллектуальная камера', t: 'Тренога (в базе)' };
  const MARK_NAMES = { tripod: 'Тренога', radar: 'Передвижной радар', post: 'Пост ДПС' };
  let marksInFrame = [];

  // Живые метки: водителей и модераторов. Несохранённая метка из черновика —
  // синим ромбом на своём месте.
  function renderMarks() {
    const out = marksInFrame.map(function (m) {
      const h = Math.floor(m.minutes / 60), min = m.minutes % 60;
      return { type: 'Feature',
               properties: { id: m.id, mtype: m.type, icon: 'rm-pt-mark-' + m.type, confirmed: !!m.confirmed,
                             left: 'ещё ' + (h ? h + ' ч ' : '') + (min ? min + ' мин' : '') },
               geometry: { type: 'Point', coordinates: m.point } };
    });
    pending.forEach(function (step) {
      [].concat(step.marks || []).forEach(function (m) {
        out.push({ type: 'Feature',
                   properties: { id: 0, mtype: m.type, icon: 'rm-pt-mark-' + m.type + '-p', confirmed: true,
                                 left: 'не сохранено' },
                   geometry: { type: 'Point', coordinates: m.point } });
      });
    });
    setSource('rm-live', out);
  }

  function loadMarks(box, signal) {
    return get('/api/marks' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      marksInFrame = data.marks || [];
      renderMarks();
    });
  }

  // Поставить метку на сегодня. Тренога стоит у дороги: точка должна быть
  // рядом с проезжей частью, иначе говорим почему — у курсора.
  function placeMark(ll, type) {
    snapAt(ll).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { placeMark(ll, type); }); return; }
      // Треноге не нужна одна ось: на проспекте с двумя проезжими частями
      // сервер не выбирает между ними (ambiguous), но дорога рядом — этого и
      // достаточно. Отказ — только когда дорог поблизости нет вовсе.
      if (!snap.onRoad && !(snap.candidates || []).length) {
        hint(MARK_NAMES[type] + ' ставится у дороги — щёлкните ближе к проезжей части.');
        cursorNote('Далеко от дороги — щёлкните ближе к проезжей части', true);
        return;
      }
      const at = ll;
      stage({ label: MARK_NAMES[type] + ' на сегодня (3 ч)', at: at, preview: null,
              marks: [{ point: at, type: type }],
              run: function () { return post('/api/mobile/place', { lat: at[1], lon: at[0], type: type, hours: 3 }); },
              revert: function (result) {
                return result && result.id && !result.merged
                  ? post('/api/mobile/act', { id: result.id, action: 'kill' }) : Promise.resolve({});
              } });
      cursorNote(MARK_NAMES[type] + ' поставлена — сохраните, и водители увидят её через 1–2 мин');
    });
  }

  function markAction(id, action, text) {
    post('/api/mobile/act', { id: id, action: action }).then(function (r) {
      if (r && r.error) { hint(r.error); return; }
      hint(text);
      loadMarks(frameBox(0.3));
    });
  }

  // --- Новая камера ---------------------------------------------------------

  const NEW_TYPES = [['r', 'Радар', 'стационарный радар скорости'],
                     ['c', 'Камера', 'фиксирует нарушения, без радара'],
                     ['i', 'Интеллект.', 'камера + радар, новое поколение']];
  const ADD_STATUS = { added: ['#ffb020', 'ждёт выпуска базы'], released: ['#2fb36b', 'в базе'] };
  let addsInFrame = [];

  const CONE_SPREAD = 26;
  // Длина сектора — постоянная на экране (~110 px), а не в метрах: на крупном
  // масштабе 55 м уезжали под панель, и ручку было не достать.
  function coneMeters(scale) {
    if (!map) { return 55; }
    const c = map.getCenter();
    const perPixel = 78271.517 * Math.cos(c.lat * Math.PI / 180) / Math.pow(2, map.getZoom());
    return Math.max(12, Math.min(400, 110 * perPixel * (scale || 1)));
  }

  function offsetPoint(point, bearing, meters) {
    const rad = bearing * Math.PI / 180;
    const k = Math.cos(point[1] * Math.PI / 180);
    return [point[0] + Math.sin(rad) * meters / (111320 * k), point[1] + Math.cos(rad) * meters / 111320];
  }

  // Сектор от камеры в сторону, куда она смотрит (навстречу снимаемым машинам).
  function conePolygon(point, facing, meters) {
    const ring = [point];
    for (let a = -CONE_SPREAD; a <= CONE_SPREAD; a += 6.5) { ring.push(offsetPoint(point, facing + a, meters || coneMeters())); }
    ring.push(point);
    return ring;
  }

  function coneFeature(point, facing, colour, live, meters) {
    return { type: 'Feature', properties: { colour: colour, live: !!live },
             geometry: { type: 'Polygon', coordinates: [conePolygon(point, facing, meters)] } };
  }

  // dir в базе — куда едут снимаемые машины; камера смотрит им навстречу.
  function facingOf(dir) { return (dir + 180) % 360; }

  function sideWords(dir) {
    return 'Смотрит на ' + compass(facingOf(dir)) + ' — снимает машины, которые едут на ' + compass(dir) + '.';
  }

  function pushCones(out, point, specs, colour, live, baseScale) {
    specs.forEach(function (spec) {
      out.push(coneFeature(point, spec.facing, colour, live && !spec.pale, coneMeters((baseScale || 1) * spec.scale)));
      if (spec.pale) { out[out.length - 1].properties.pale = true; }
    });
  }

  function renderCones() {
    const out = [];
    camerasAll.forEach(function (c) {
      if (camDraft && camDraft.base === c[0]) { return; }
      if (c[5] !== null && c[5] !== undefined && map && map.getZoom() >= 13) {
        pushCones(out, [c[2], c[1]], RMCamForm.coneSpecsOf(c[5], c[6]), '#6b7280', false, 0.7);
      }
    });
    addsInFrame.forEach(function (a) {
      if (a.dir !== null && a.dir !== undefined && !(camDraft && camDraft.id === a.id)) {
        pushCones(out, a.point, RMCamForm.coneSpecsOf(a.dir, a.covers), '#d39a00', false, 1);
      }
    });
    pending.forEach(function (step) {
      [].concat(step.adds || []).forEach(function (a) {
        if (a.dir !== null && a.dir !== undefined && !a.gone) { pushCones(out, a.point, RMCamForm.coneSpecsOf(a.dir, a.covers), PENDING_COLOUR, false, 1); }
      });
    });
    if (camDraft) { pushCones(out, camDraft.point, RMCamForm.coneSpecs(camDraft), PENDING_COLOUR, true, 1); }
    setSource('rm-cones', out);
    placeConeHandle();
  }

  // Ручка на конце сектора: тянут — камера поворачивается, у оси дороги
  // прилипает к ней (камера снимает вдоль дороги, а не поперёк).
  let coneHandle = null;
  function placeConeHandle() {
    if (draggingCone) { return; }
    const want = camDraft && camDraft.dir !== null && camDraft.dir !== undefined;
    if (!want) {
      if (coneHandle) { coneHandle.remove(); coneHandle = null; }
      return;
    }
    const tip = offsetPoint(camDraft.point, facingOf(camDraft.dir), coneMeters());
    if (!coneHandle) {
      const element = node('div', '↻', 'conehandle');
      element.title = 'Тяните — повернуть камеру. R — развернуть.';
      coneHandle = new maplibregl.Marker({ element: element, draggable: true }).setLngLat(tip).addTo(map);
      coneHandle.on('drag', function () {
        const p = coneHandle.getLngLat();
        let facing = bearingOf(camDraft.point, [p.lng, p.lat]);
        // Прилипание к оси дороги, если повернули почти вдоль неё.
        [camDraft.axis, (camDraft.axis + 180) % 360].forEach(function (axisDir) {
          const diff = Math.abs(((facing - axisDir + 540) % 360) - 180);
          if (diff < 30) { facing = axisDir; }
        });
        camDraft.dir = Math.round(facingOf(facing)) % 360;
        camDraft.bearing = camDraft.dir;
        camDraft.lensSet = true;
        renderAddsOnly();
        renderConesOnly();
        if (camDraft.onTurn) { camDraft.onTurn(); }
      });
      coneHandle.on('dragend', function () { placeConeHandle(); });
    } else {
      coneHandle.setLngLat(tip);
    }
  }
  let draggingCone = false;
  function renderConesOnly() {
    draggingCone = true;
    renderCones();
    draggingCone = false;
  }

  function renderAdds() {
    renderAddsOnly();
    renderCones();
    if (lastEditingBase !== (camDraft && camDraft.base)) {
      lastEditingBase = camDraft && camDraft.base;
      renderCameras();
    }
  }
  var lastEditingBase = null;   // var: renderAdds может позваться до этой строки при запуске

  function renderAddsOnly() {
    const out = [];
    function push(point, props) {
      out.push({ type: 'Feature', properties: props, geometry: { type: 'Point', coordinates: point } });
    }
    const editing = {};
    pending.forEach(function (step) { [].concat(step.adds || []).forEach(function (a) { if (a.id) { editing[a.id] = true; } }); });
    addsInFrame.forEach(function (a) {
      if (editing[a.id] || (camDraft && camDraft.id === a.id)) { return; }
      const look = ADD_STATUS[a.status] || ADD_STATUS.added;
      const props = { id: a.id, icon: 'rm-pt-cam-' + a.type, halo: look[0] };
      push(a.point, props);
    });
    pending.forEach(function (step) {
      [].concat(step.adds || []).forEach(function (a) {
        push(a.point, { id: 0, icon: 'rm-pt-cam-' + a.type, halo: PENDING_COLOUR });
      });
    });
    if (camDraft) {
      push(camDraft.point, { id: -1, icon: 'rm-pt-cam-' + camDraft.type, halo: PENDING_COLOUR });
    }
    setSource('rm-adds', out);
  }

  function loadAdds(box, signal) {
    return get('/api/camera/additions' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      addsInFrame = data.additions || [];
      renderAdds();
    });
  }

  let camDraft = null;   // карточка новой камеры открыта: что выбрано сейчас

  function flipDraft() {
    if (!camDraft || camDraft.dir === null || camDraft.dir === undefined) { return false; }
    camDraft.dir = (camDraft.dir + 180) % 360;
    camDraft.bearing = camDraft.dir;
    camDraft.lensSet = true;
    renderAdds();
    if (camDraft.onTurn) { camDraft.onTurn(); }
    return true;
  }

  function segmented(options, value, onPick) {
    const row = node('div', '', 'seg');
    options.forEach(function (o) {
      const b = button('', value === o[0] ? 'on' : '', function () {
        row.querySelectorAll('button').forEach(function (x) { x.classList.remove('on'); });
        b.classList.add('on');
        onPick(o[0]);
      });
      b.appendChild(node('b', o[1]));
      if (o[2]) { b.appendChild(node('span', o[2])); }
      row.appendChild(b);
    });
    return row;
  }

  // Новая камера: щелчок по дороге → карточка: тип, в какую сторону снимает,
  // лимит. Стрелка на карте показывает направление сразу, до сохранения.
  function placeCamera(ll) {
    snapAt(ll).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { placeCamera(ll); }); return; }
      const roads = snap.candidates || [];
      if (!roads.length) {
        hint('Камера ставится на дорогу — щёлкните по проезжей части.');
        cursorNote('Здесь нет дороги — щёлкните по проезжей части', true);
        return;
      }
      // У проезжей части разделённого проспекта имени в данных бывает нет —
      // берём имя у соседней линии той же улицы.
      const named = roads.filter(function (r) { return r.name; })[0];
      openCameraCard(ll, named && !roads[0].name ? Object.assign({}, roads[0], { name: named.name }) : roads[0], null);
    });
  }

  var camForm = null;    // общая карточка вида камеры (camera_form.js); var — closeCard зовут до этой строки

  function closeCamForm() {
    if (camForm) { camForm.destroy(); camForm = null; }
  }

  function typeWord(code) { return { r: 'радар', c: 'камера', i: 'интеллектуальная' }[code]; }

  function cardWords(draft, form) {
    const parts = [];
    if (draft.checks.length) { parts.push(RMCamForm.words(draft.checks)); } else { parts.push(typeWord(draft.type)); }
    parts.push(draft.covers === 'both' ? 'обе стороны' : 'одна сторона');
    return parts.join(', ');
  }

  function openCameraCard(ll, road, existing, base) {
    closeCard();
    closeCamForm();
    const bearing = road && road.anchor ? road.anchor.bearing : (existing && existing.dir) || 0;
    const known = existing && existing.dir !== null && existing.dir !== undefined;
    camDraft = { id: existing ? existing.id : 0, point: existing ? existing.point : ll, type: existing ? existing.type : 'r',
                 dir: known ? existing.dir : Math.round(bearing) % 360, bearing: bearing,
                 covers: existing ? (existing.covers || (known ? 'own' : 'both')) : 'both', lensSet: !!known,
                 checks: existing && existing.checks ? existing.checks.slice() : [],
                 zone: existing && existing.zone ? existing.zone : null, hours: existing && existing.hours ? existing.hours : null,
                 limit: existing ? existing.speedLimit : null };
    if (known) { camDraft.bearing = existing.dir; }
    if (existing && !known && existing.axis !== null && existing.axis !== undefined) { camDraft.bearing = existing.axis; camDraft.dir = Math.round(existing.axis) % 360; }
    if (base) {
      const lens = base.lens !== null && base.lens !== undefined ? base.lens : null;
      camDraft = { base: base.id, id: -base.id, point: ll, type: base.type, limit: base.limit, clearLimit: !!base.clearLimit,
                   covers: base.covers || 'both', lensSet: lens !== null,
                   dir: lens !== null ? lens : (base.axis !== null && base.axis !== undefined ? Math.round(base.axis) % 360 : 0),
                   bearing: lens !== null ? lens : (base.axis !== null && base.axis !== undefined ? base.axis : 0),
                   checks: base.checks ? base.checks.slice() : [], zone: base.zone || null, hours: base.hours || null };
    }
    camDraft.axis = Math.round(camDraft.bearing) % 360;
    renderAdds();
    const street = base ? base.title : existing ? existing.street : (road && road.name) || '';
    openCard(base ? 'Камера #' + base.id : existing ? 'Новая камера · №' + existing.id : 'Новая камера',
             street ? street + (road && road.cls ? ' · ' + className(road.cls).toLowerCase() : '') : 'улица без названия');
    if (!base) {
      els.card.appendChild(node('div', 'Сдвинуть: потяните саму камеру на карте (синий кружок).', 'facing small'));
    }
    if (existing) {
      const look = ADD_STATUS[existing.status] || ADD_STATUS.added;
      els.card.appendChild(node('div', 'Сейчас: ' + look[1] + (existing.baseId ? ' (#' + existing.baseId + ', база камер, выпуск ' +
                                existing.baseVersion + ')' : ''), 'sub'));
    }
    els.card.appendChild(node('div', 'Тип', 'fieldcap'));
    els.card.appendChild(segmented(NEW_TYPES, camDraft.type, function (value) {
      camDraft.type = value; renderAdds(); if (camForm) { camForm.refresh(); }
    }));
    const limit = picker('Ограничение скорости у камеры', [['', 'не знаю']].concat(LIMITS.map(function (v) {
      return [v, v + ' км/ч'];
    })), camDraft.limit);
    const limitHolder = node('div', '');
    limitHolder.appendChild(limit.label);
    camForm = RMCamForm.mount({
      map: map, draft: camDraft, base: base || null, redraw: renderAdds, get: get, post: post,
      editorUrl: function (p) { return base + '/editor#' + p[1].toFixed(5) + ',' + p[0].toFixed(5) + ',19'; },
      onLimit: function (visible) { limitHolder.hidden = !visible; },
    });
    camForm.nodes.forEach(function (n) { els.card.appendChild(n); });
    els.card.appendChild(limitHolder);
    if (!existing && !(base && camDraft.limit)) {
      get('/api/limit?lat=' + camDraft.point[1].toFixed(6) + '&lon=' + camDraft.point[0].toFixed(6) +
          '&bearing=' + Math.round(bearing)).then(function (now) {
        if (now && now.limit && !limit.input.value) {
          limit.input.value = String(now.limit);
          camDraft.limit = now.limit;
          limit.label.appendChild(node('div', 'Подставлено со знака на этой дороге — поправьте, если на месте другой.', 'muted'));
          if (camForm) { camForm.refresh(); }
        }
      });
    }
    limit.input.addEventListener('change', function () {
      camDraft.limit = limit.input.value ? parseInt(limit.input.value, 10) : null; camDraft.clearLimit = false;
      if (camForm) { camForm.refresh(); }
    });
    if (base && (base.hadLimit || base.limit)) {
      limitHolder.appendChild(button('Снять лимит (' + (base.hadLimit || base.limit) + ')', 'ghost', function () {
        limit.input.value = '';
        camDraft.limit = null;
        camDraft.clearLimit = true;
        hint('Лимит будет снят с камеры: водитель перестанет слышать число, которого на дороге нет. Нажмите «Готово».');
      }));
    }
    els.card.appendChild(node('div', existing || base
      ? 'Всё, кроме типа, дойдёт до водителей со следующим выпуском базы камер, смена типа — быстрее, решением (телефоны берут за ~3 ч). Подписывает владелец.'
      : 'Камера попадёт к водителям со следующим выпуском базы камер (его подписывает владелец).', 'muted'));
    current = base ? { camera: base.id } : { addition: existing ? existing.id : 0 };
    const row = actions();
    row.appendChild(button(existing || base ? 'Готово' : 'Добавить камеру', 'primary', function () {
      const draft = camDraft;
      const fault = camForm.problem();
      if (fault) { hint(fault); return; }
      const card = camForm.payload();
      const wantLimit = camForm.limitVisible();
      if (base) {
        const label = 'Камера #' + base.id + ': ' + cardWords(draft) + (draft.clearLimit && wantLimit ? ', лимит снят' : '');
        stage({ label: label, at: draft.point, camera: true, preview: null,
                run: function () {
                  return post('/api/camera/edit', Object.assign({ id: base.id, type: draft.type,
                    speedLimit: wantLimit ? draft.limit : null, clearLimit: wantLimit && !!draft.clearLimit }, card));
                },
                revert: function () { return post('/api/camera/edit/cancel', { id: base.id }); } });
        camDraft = null;
        closeCamForm();
        closeCard();
        return;
      }
      const side = cardWords(draft);
      const body = Object.assign({ lat: draft.point[1], lon: draft.point[0], type: draft.type,
                     speedLimit: wantLimit ? draft.limit : null, street: street,
                     cls: road ? road.cls : null, lanes: road ? road.lanes : null,
                     axis: road && road.anchor ? Math.round(road.anchor.bearing) % 180 : null }, card);
      const addDir = card.dir;
      if (existing) {
        stage({ label: 'Камера №' + existing.id + ': ' + side, at: draft.point, preview: null,
                adds: [{ id: existing.id, point: draft.point, type: draft.type, dir: addDir, covers: card.covers }],
                run: function () { return post('/api/camera/addition/act', Object.assign({ id: existing.id, action: 'update' }, body)); },
                revert: function () {
                  return post('/api/camera/addition/act', { id: existing.id, action: 'update', type: existing.type,
                                                            dir: existing.dir, speedLimit: existing.speedLimit,
                                                            covers: existing.covers, checks: existing.checks || [],
                                                            zone: existing.zone || [], hours: existing.hours || {},
                                                            lat: existing.point[1], lon: existing.point[0] });
                } });
      } else {
        stage({ label: 'Новая камера: ' + side, at: draft.point, preview: null,
                adds: [{ point: draft.point, type: draft.type, dir: addDir, covers: card.covers }],
                run: function () { return post('/api/camera/add', body); },
                revert: function (result) {
                  return result && result.id ? post('/api/camera/addition/act', { id: result.id, action: 'withdraw' })
                                             : Promise.resolve({});
                } });
      }
      camDraft = null;
      closeCamForm();
      closeCard();
    }));
    if (existing && existing.status !== 'released') {
      row.appendChild(button('Отменить правку', 'danger', function () {
        stage({ label: 'Отменить правку: новая камера №' + existing.id, at: existing.point, preview: null,
                adds: [{ id: existing.id, point: existing.point, type: existing.type, dir: existing.dir, covers: existing.covers, gone: true }],
                run: function () { return post('/api/camera/addition/act', { id: existing.id, action: 'withdraw' }); },
                revert: function () { return post('/api/camera/addition/act', { id: existing.id, action: 'restore' }); } });
        camDraft = null;
        closeCamForm();
        closeCard();
      }));
    }
    if (base && base.edit) {
      row.appendChild(button('Как в базе', 'ghost', function () {
        stage({ label: 'Камера #' + base.id + ': отменить правку', at: ll, camera: true, preview: null,
                run: function () { return post('/api/camera/edit/cancel', { id: base.id }); },
                revert: function () { return Promise.resolve({}); } });
        camDraft = null;
        closeCamForm();
        closeCard();
      }));
    }
    row.appendChild(button('Отмена', 'ghost', function () { camDraft = null; closeCamForm(); closeCard(); renderAdds(); }));
  }

  // Вблизи камеры грузятся по кадру (с запасом), а не вся страна: 3 467 камер
  // на каждом открытии — лишний вес, когда видна улица. Дальше — все сразу,
  // это обзор.
  const CAM_BOX_ZOOM = 13;
  let camBox = null;      // null — загружены все камеры
  let camerasRev = 0;
  let lastCamKey = '';

  function loadCameras() {
    let url = '/api/cameras';
    camBox = null;
    if (map && map.getZoom() >= CAM_BOX_ZOOM) {
      camBox = frameBox(0.8);
      url += boxQuery(camBox);
    }
    return get(url).then(function (data) {
      if (!data || data.aborted || !data.cameras) {
        if (!data || data.cameras === undefined) { camBox = null; camerasRev = -1; }
        return;
      }
      camerasAll = data.cameras;
      camerasRev += 1;
      renderCameras();
      renderCones();
    });
  }

  // Камеры в кадре есть, пока он не вышел за загруженную рамку.
  function ensureCameras() {
    if (!map) { return; }
    const near = map.getZoom() >= CAM_BOX_ZOOM;
    if (!near && camBox !== null) { loadCameras(); return; }
    if (near && camBox !== null) {
      const b = frameBox(0);
      if (b[0] < camBox[0] || b[1] < camBox[1] || b[2] > camBox[2] || b[3] > camBox[3]) { loadCameras(); }
    }
  }

  function renderCameras() {
    // Несохранённый перенос и скрытие видны сразу: камера уже стоит на новом
    // месте синей, а старое место — серым следом.
    const moved = {}, hidden = {};
    pending.forEach(function (step) {
      [].concat(step.cams || []).forEach(function (c) {
        if (c.to) { moved[c.id] = c.to; } else { hidden[c.id] = true; }
      });
    });
    const filter = els.camFilter ? els.camFilter.value : 'all';
    const show = {
      all: function () { return true; },
      attention: function (c) { return c[3] === 1 || c[3] === 2; },
      changed: function (c) { return c[3] >= 3 || moved[c[0]] || hidden[c[0]]; },
      hidden: function (c) { return c[3] === 4 || hidden[c[0]]; },
    }[filter] || function () { return true; };
    // Камера в карточке правки — одна: её значок из базы прячем, пока правят.
    const editingBase = camDraft && camDraft.base;
    // Те же камеры, фильтр и переносы — слой не пересобираем.
    const camKey = camerasRev + '|' + filter + '|' + editingBase + '|' + JSON.stringify(moved) + '|' + JSON.stringify(hidden);
    if (camKey === lastCamKey && lastData['rm-cams'] !== undefined) { return; }
    lastCamKey = camKey;
    setSource('rm-cams', camerasAll.filter(function (c) { return show(c) && c[0] !== editingBase; }).map(function (c) {
      const look = CAMERA_STATE[c[3]] || CAMERA_STATE[0];
      const to = moved[c[0]];
      const kind = c[4] || 'c';
      return { type: 'Feature',
               properties: { id: c[0], kind: kind,
                             colour: kind === 't' ? CAM_GRAPHITE : CAM_RED,
                             halo: to ? PENDING_COLOUR : look[1], haloOn: !!to || (c[3] || 0) > 0,
                             icon: hidden[c[0]] || c[3] === 4 ? 'rm-pt-cam-x' : 'rm-pt-cam-' + kind,
                             label: CAMERA_KIND[kind] + ' #' + c[0] + (to ? ' · сдвинута' : hidden[c[0]] ? ' · скрыта'
                                    : c[3] >= 3 ? ' · ' + look[0] : '') },
               geometry: { type: 'Point', coordinates: to || [c[2], c[1]] } };
    }));
  }

  // След переноса: откуда → куда, пунктиром, с метрами.
  function renderTraces() {
    const out = [];
    pending.forEach(function (step) {
      [].concat(step.trace || []).forEach(function (t) {
        out.push({ type: 'Feature', properties: { label: Math.round(metersApart(t.from, t.to)) + ' м' },
                   geometry: { type: 'LineString', coordinates: [t.from, t.to] } });
        if (t.ghost) {
          out.push({ type: 'Feature', properties: { icon: t.ghost }, geometry: { type: 'Point', coordinates: t.from } });
        }
      });
    });
    setSource('rm-trace', out);
  }

  // Перенос камеры: лимит — тот же, что примут телефоны.
  function cameraMove(cam) {
    const limit = cam.maxMeters || CAMERA_MAX_MOVE;
    const origin = [cam.origin[1], cam.origin[0]];
    const at = cam.moved ? [cam.moved[1], cam.moved[0]] : origin;
    return {
      what: 'камеру #' + cam.id, from: at, origin: origin, limit: limit, icon: 'rm-pt-cam-p',
      drop: function (raw, free) {
        // Камера в базе стоит на оси своей проезжей части; перенос сажаем туда
        // же, если ось рядом. С Alt — ровно куда отпустили.
        (free ? Promise.resolve({}) : snapAt(raw)).then(function (snap) {
          const to = snap && snap.onRoad && metersApart(raw, snap.point) < 15 ? snap.point : raw;
          const far = metersApart(origin, to);
          if (far > limit) {
            refuse(at, 'Дальше ' + limit + ' м от места в базе телефоны перенос не примут — камера осталась на месте.');
            return;
          }
          stageChecked({ label: 'Перенести камеру #' + cam.id + ' на ' + Math.round(metersApart(at, to)) + ' м', at: to,
                         camera: true, preview: null,
                         cams: [{ id: cam.id, to: to }],
                         trace: [{ from: at, to: to, ghost: 'rm-pt-cam-ghost' }],
                         run: function () { return post('/api/move', { id: cam.id, lat: to[1], lon: to[0] }); },
                         revert: function () { return post('/api/undo', { id: cam.id }); } },
                       far > 150 ? ['Перенос на ' + Math.round(far) + ' м — это уже другой квартал. Точно та же камера?'] : []);
          closeCard();
          hint('Камера #' + cam.id + ' сдвинута на ' + Math.round(metersApart(at, to)) + ' м' +
               (to !== raw ? ' (на ось дороги)' : '') + ' — в черновике. Сохранить: Ctrl+S.');
        });
      },
    };
  }

  function hideCamera(id, at) {
    if (!window.confirm('Скрыть камеру #' + id + ' у всех водителей? Она перестанет предупреждать.')) { return; }
    stage({ label: 'Скрыть камеру #' + id, at: at, camera: true, preview: null, cams: [{ id: id }],
            run: function () { return post('/api/camera/act', { id: id, action: 'hide' }); },
            revert: function () { return post('/api/camera/act', { id: id, action: 'restore' }); } });
  }

  // Объект, с которым работают, должен быть на экране: если он за краем или
  // под панелью, карта плавно подводит его (с запасом под сектор обзора).
  function bringIntoView(point) {
    if (!map) { return; }
    const p = map.project(point);
    const canvas = map.getCanvas();
    const w = canvas.clientWidth, h = canvas.clientHeight;
    const margin = 120;
    if (p.x < 240 + margin || p.x > w - margin || p.y < margin || p.y > h - margin) {
      map.easeTo({ center: point, zoom: Math.max(map.getZoom(), 17.5), duration: 450,
                   offset: [120, 0] });
    }
  }

  // Что камера снимает — одной фразой: правка, ждущая выпуска, или то, что знает база.
  function sideLine(cam) {
    const edit = cam.edit;
    const covers = edit ? edit.covers : cam.covers;
    const dir = edit && edit.dir !== null && edit.dir !== undefined ? edit.dir : cam.lens;
    const sure = edit ? true : cam.lensSure;
    const both = covers === 'both' ? ' Снимает обе стороны.' : ' Снимает только эту сторону.';
    const known = dir !== null && dir !== undefined;
    const prefix = edit ? 'Есть правка, ждёт выпуска базы: ' : '';
    if (!known) { return prefix + (covers === 'both' ? 'Обе стороны, объектив не отмечен — приложение предупреждает в обе.'
                                                      : 'Сторона неизвестна.'); }
    return prefix + sideWords(dir) + both + (sure ? '' : ' (направление — по оси дороги, не проверено)');
  }

  function showCamera(id) {
    get('/api/camera/' + id).then(function (cam) {
      if (!cam || !cam.id) { hint('Камеры #' + id + ' нет.'); return; }
      closeCard();
      const limit = cam.maxMeters || CAMERA_MAX_MOVE;
      const origin = [cam.origin[1], cam.origin[0]];
      const at = cam.moved ? [cam.moved[1], cam.moved[0]] : origin;
      const state = cam.hidden ? 'скрыта, ждёт публикации' : cam.moved ? 'перенесена, ждёт публикации'
                  : cam.complaints ? 'жалоб «стоит не там»: ' + cam.complaints : 'на месте';
      openCard('Камера #' + cam.id, cam.title);
      els.card.appendChild(node('div', 'Состояние: ' + state, 'sub'));
      if (/куска дороги нет|профиля дороги нет/.test(cam.profile || '')) {
        els.card.appendChild(node('div', 'Дорога у камеры не измерена — направление берётся по оси улицы.', 'muted'));
      }
      els.card.appendChild(node('div', sideLine(cam), 'facing'));
      const kinds = cam.edit ? cam.edit.checks : cam.checks;
      if (kinds && kinds.length) { els.card.appendChild(node('div', 'Фиксирует: ' + RMCamForm.words(kinds) + '.', 'sub')); }
      const note = node('div', 'Сдвинуть: потяните сам значок камеры или нажмите «Сдвинуть» и щёлкните, куда. '
                        + 'До ' + limit + ' м. После переноса камера теряет измеренный профиль дороги '
                        + 'и начнёт предупреждать в обе стороны.', 'muted');
      note.style.marginTop = '8px';
      els.card.appendChild(note);
      current = { camera: cam.id };
      setMovable(cameraMove(cam));
      bringIntoView(at);
      if (dragger) { dragger.remove(); dragger = null; }
      setSource('rm-sel', [{ type: 'Feature', properties: {},
                             geometry: { type: 'LineString', coordinates: circle(at, 9) } }]);
      const row = actions();
      row.appendChild(button('Вид, сторона, лимит…', 'primary', function () {
        const edit = cam.edit;
        const lens = edit && edit.dir !== null && edit.dir !== undefined ? edit.dir : cam.lens;
        openCameraCard(at, null, null, { id: cam.id, title: cam.title, edit: edit,
                                         type: (edit && edit.type) || cam.kind || 'c',
                                         covers: edit ? edit.covers : cam.covers,
                                         lens: lens === undefined ? null : lens,
                                         axis: cam.axis !== null && cam.axis !== undefined ? cam.axis : 0,
                                         checks: edit && edit.checks ? edit.checks : cam.checks,
                                         zone: edit && edit.zone ? edit.zone : cam.zone,
                                         hours: edit && edit.hours ? edit.hours : cam.hours,
                                         limit: edit && edit.clearLimit ? null : ((edit && edit.speedLimit) || cam.speedLimit || null),
                                         hadLimit: cam.speedLimit || null, clearLimit: !!(edit && edit.clearLimit) });
      }));
      row.appendChild(button('Сдвинуть', '', function () { beginMove(cameraMove(cam), false); }));
      if (!cam.hidden) {
        row.appendChild(button('Скрыть у водителей', 'danger', function () { hideCamera(cam.id, at); closeCard(); }));
      }
      if (cam.hidden || cam.moved) {
        row.appendChild(button('Вернуть как в базе', '', function () {
          stage({ label: 'Вернуть камеру #' + cam.id, at: origin, camera: true, preview: null,
                  run: function () { return post('/api/camera/act', { id: cam.id, action: 'restore' }); },
                  revert: function () { return Promise.resolve({}); } });
          closeCard();
        }));
      }
      if (cam.complaints) {
        row.appendChild(button('Жалобы не подтверждаю', 'ghost', function () {
          stage({ label: 'Отклонить жалобы на #' + cam.id, at: at, camera: true, preview: null,
                  run: function () { return post('/api/camera/act', { id: cam.id, action: 'reject' }); },
                  revert: function () { return Promise.resolve({}); } });
          closeCard();
        }));
      }
      row.appendChild(button('Закрыть', 'ghost', closeCard));
    });
  }

  // --- Очередь работы и «Мои правки» ---------------------------------------

  function renderTodoMessage(text) {
    queue = [];
    els.todo.innerHTML = '';
    els.todo.appendChild(node('div', text, 'muted'));
    els.worksum.textContent = 'Что поправить';
  }

  function reloadTodo(signal) {
    if (walking) { renderTodo(); return; }
    if (map.getZoom() < TODO_MIN_ZOOM) {
      renderTodoMessage('Очередь считается вблизи — приблизьте до улиц.');
      return;
    }
    get('/api/todo' + boxQuery(frameBox(0)), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      // Каждая строка — простыми словами: что не так и что сделать.
      const drafts = (data.drafts || []).map(function (item) {
        return { group: 'draft', title: (NAMES[item.kind] || item.kind) + ' · №' + item.id,
                 help: 'не дописана — откройте и допишите или отмените', point: item.point, draft: true, id: item.id };
      });
      // Сборка не нашла для правки места: работа молча пропала бы, поэтому
      // она первой строкой, с причиной и кнопкой «Показать».
      const failed = (data.failed || []).filter(function (item) { return item.point; }).map(function (item) {
        return { group: 'failed', title: '#' + item.id + ' · ' + (NAMES[item.kind] || item.kind),
                 help: 'сборка не нашла правке места на дороге · не легла на карту: ' + item.reason,
                 point: item.point, draft: true, id: item.id, show: true };
      });
      const waiting = (data.waiting || []).filter(function (item) { return item.point; }).map(function (item) {
        return { group: 'waiting', title: '#' + item.id + ' · ' + (NAMES[item.kind] || item.kind),
                 help: 'ждёт подтверждения второго модератора (' + (item.author || 'другой модератор') + ')',
                 point: item.point, draft: true, id: item.id };
      });
      const JUNCTION_WHY = { 'клякса по сборке': 'нарисован пятном', 'узел рассыпался': 'асфальт с разрывами',
                             'крупный узел': 'большой — проверьте форму' };
      const junctions = (data.junctions || []).map(function (item) {
        return { group: 'junction', title: 'Перекрёсток' + (item.legs ? ', ' + item.legs + ' дорог' : '') +
                        (item.area ? ', ~' + Math.round(item.area / 100) * 100 + ' м²' : ''),
                 help: JUNCTION_WHY[item.why] || item.why, point: item.point, junction: item };
      });
      const lanes = (data.lanes || []).map(function (item) {
        return { group: 'lanes', title: item.name || 'Улица без названия',
                 help: 'участок ' + item.meters + ' м — сколько полос?', point: item.point, lanes: true };
      });
      const limits = (data.limits || []).map(function (item) {
        return { group: 'limit', title: 'Знак ' + item.limit + ' км/ч',
                 help: 'а машины свободно едут ' + item.observed + ' — знак точно такой?',
                 point: item.point, limit: item };
      });
      const segData = data.segments || { items: [] };
      const segments = (segData.items || []).map(function (item) {
        const help = (item.state === 'changed' ? 'изменился после проверки · ' : item.state === 'taken' ? 'в работе у вас · ' : '') +
                     className(item.cls).toLowerCase() + ', ' + item.meters + ' м' + (item.heading ? ', ' + item.heading : '');
        return { group: 'segment', title: item.name || 'Улица без названия', help: help, point: item.point, segment: item };
      });
      segmentsLeft = segData.left || segments.length;
      segmentsOthers = segData.others || 0;
      // Подходы без стрелок: пара вопросов — модель раскладывает (lane_ml).
      const arrows = (data.arrows || []).map(function (item) {
        return { group: 'arrows', title: (item.name || 'Подход без названия') + (item.signal ? ' · светофор' : ''),
                 help: className(item.cls).toLowerCase() + ', ' + compass(item.heading) +
                       ' · предложено: ' + laneGlyphs(item.layout.map(function (l) { return { turns: lanesToOsm(l) }; })),
                 point: item.at, arrows: item };
      });
      // Сборка сама нашла: число полос спорит со стрелками turn:lanes.
      const conflicts = (data.conflicts || []).map(function (item) {
        return { group: 'conflict',
                 title: 'Полос ' + item.marked + ', а стрелок ' + item.turns_count +
                        (item.bearing != null ? ' · ' + compass(item.bearing) : ''),
                 help: 'по ширине асфальта (' + item.width + ' м) вернее ' + item.suggest +
                       (item.turns && item.turns.length ? ' · стрелки: ' + item.turns.join(', ') : ''),
                 point: item.point, conflict: item };
      });
      const hintRows = (data.hints || []).map(function (h) {
        return { group: 'hint', title: h.text, help: HINT_NAMES[h.kind] + ' Нажмите — откроется карточка.', point: h.point, hint: h };
      });
      queue = failed.concat(drafts, waiting, arrows, segments, conflicts, hintRows, missRows(data.misses), limits, junctions, lanes);
      queueAt = -1;
      renderTodo();
    });
    get('/api/lanes/suggest' + boxQuery(frameBox(0.1)), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      suggestions = data.suggestions || [];
      renderSuggestions();
      renderTodo();
    });
  }

  const TODO_GROUPS = [
    ['arrows', 'Стрелки на подходах', 'Здесь нет стрелок полос. Ответьте на пару вопросов — модель разложит стрелки, '
               + 'проверьте и нажмите «Готово» (Enter). Сначала магистрали со светофором.'],
    ['conflict', 'Полосы спорят со стрелками', 'Сборка нашла: в OSM полос одно число, а стрелок другое, и ряд стрелок '
                 + 'не рисуется. Нажмите — откроются полосы этого места; «Так и есть» убирает пункт.'],
    ['failed', 'Не легли на карту', 'Сборка не нашла для этих правок места на дороге — их нет в картинке водителя. '
               + 'Нажмите «Показать», сдвиньте правку на проезжую часть или отмените её.'],
    ['draft', 'Не дописаны', 'Начаты, но не отправлены: откройте и допишите или отмените.'],
    ['waiting', 'Ждут второго модератора', 'Чужие правки: убрать дорогу может только второй человек. '
                + 'Откройте, проверьте и подтвердите на странице «Подтверждения».'],
    ['segment', 'Участки не проверены', 'От главных дорог к мелким. Нажмите участок — откроется карточка дороги с чек-листом: '
                + 'полосы, стрелки, автобусная полоса, светофоры, переходы, лимит, камеры.'],
    ['hint', 'Подсказки по трекам', 'Машина заметила по анонимным трекам водителей. Нажмите — откроется готовая карточка; '
             + 'если подсказка ошибочна, «Не предлагать» убирает её навсегда.'],
    ['miss', 'Адреса: искали и не нашли', 'Водители искали это в поиске и ничего не нашли (текст запроса и город, без людей и точек). '
             + 'Нажмите — «Найти точку» и добавьте дом или место одним щелчком.'],
    ['limit', 'Проверить знак ограничения', 'По данным водителей поток здесь едет заметно быстрее знака. '
              + 'Посмотрите знак на месте или на панораме и поправьте, если он другой.'],
    ['junction', 'Проверить форму перекрёстка', 'Большие перекрёстки сборка иногда рисует кривым пятном. '
                 + 'Если асфальт ровный — «Нормальный», если кривой — «Обвести контур».'],
    ['lanes', 'Указать число полос', 'Без числа полос в навигаторе нет стрелок и подсказок полос. '
              + 'Нажмите улицу и укажите, сколько полос всего — считая обе стороны вместе.'],
  ];

  let segmentsLeft = 0;
  let segmentsOthers = 0;

  function renderTodo() {
    els.todo.innerHTML = '';
    els.worksum.textContent = queue.length ? 'Что поправить · ' + queue.length : 'Что поправить';
    if (!queue.length && !suggestions.length) {
      els.todo.appendChild(node('div', 'Здесь всё в порядке. Сдвиньте карту — список обновится для нового места.', 'muted'));
      return;
    }
    els.todo.appendChild(node('div', 'Список по видимой части карты. Нажмите строку — карта переедет к месту, '
                              + 'справа появится, что сделать.', 'muted todo-lead'));
    if (suggestions.length && (filters.todo === 'all' || filters.todo === 'lanes')) {
      const box = node('div', '', 'todo-group');
      box.appendChild(node('div', 'Предлагаем число полос · ' + suggestions.length, 'todo-head'));
      box.appendChild(node('div', 'Фиолетовые кружки «4?» на карте — число полос, как у соседних участков той же '
                           + 'улицы. Нажмите кружок, чтобы проверить один, или примите все сразу.', 'muted'));
      const row = node('div', '', 'acts');
      row.appendChild(button('Принять все ' + suggestions.length, 'primary', acceptAllSuggestions));
      row.appendChild(button(suggestionsOn ? 'Скрыть кружки' : 'Показать кружки', 'ghost', function () {
        suggestionsOn = !suggestionsOn;
        renderSuggestions();
        renderTodo();
      }));
      box.appendChild(row);
      els.todo.appendChild(box);
    }
    let shown = 0;
    TODO_GROUPS.forEach(function (group) {
      if (filters.todo !== 'all' && group[0] !== filters.todo) { return; }
      const items = [];
      queue.forEach(function (item, index) { if (item.group === group[0]) { items.push([item, index]); } });
      if (!items.length || shown >= 24) { return; }
      const box = node('div', '', 'todo-group');
      const count = group[0] === 'segment' ? Math.max(items.length, segmentsLeft) : items.length;
      box.appendChild(node('div', group[1] + ' · ' + count, 'todo-head'));
      box.appendChild(node('div', group[2], 'muted'));
      if (group[0] === 'hint') { bulkHints(box, items.map(function (pair) { return pair[0].hint; })); }
      items.slice(0, Math.max(0, 24 - shown)).forEach(function (pair) {
        const item = pair[0], index = pair[1];
        const b = button('', 'todo-row' + (index === queueAt ? ' on' : '') + (item.hint ? ' hint' : item.miss ? ' miss' : ''), function () { goTo(index); });
        b.appendChild(node('b', item.title));
        b.appendChild(node('span', item.help));
        if (item.show) { b.appendChild(node('span', 'Показать →', 'todo-show')); }
        if (item.conflict) {
          const ok = node('span', 'Так и есть', 'todo-show todo-no');
          ok.addEventListener('click', function (e) {
            e.stopPropagation();
            post('/api/junction/review', { lon: item.point[0], lat: item.point[1], what: 'lanes' }).then(function (r) {
              if (r && r.error) { hint('Не сохранилось: ' + r.error); return; }
              queue = queue.filter(function (other) { return other !== item; });
              renderTodo();
            });
          });
          b.appendChild(ok);
        }
        if (item.hint) {
          const no = node('span', 'Не предлагать', 'todo-show todo-no');
          no.addEventListener('click', function (e) { e.stopPropagation(); rejectHint(item.hint); });
          b.appendChild(no);
        }
        box.appendChild(b);
        shown += 1;
      });
      els.todo.appendChild(box);
    });
    if (!coarse && queue.length > 1) {
      els.todo.appendChild(node('div', 'Следующий пункт — клавиша ], предыдущий — [.', 'muted'));
    }
  }

  // --- Стрелки на подходе: пара вопросов → раскладка (lane_ml) -------------------
  //
  // Модератор отвечает, сколько полос, куда можно ехать и сколько полос налево
  // и направо; раскладку по полосам считает модель на сервере (87 % полос по
  // проверке на чужих районах). «Готово» кладёт правку разметки полос в
  // черновик — живой вид рисует её сразу — и отдаёт ответ модели на обучение.
  const MOVE_TURN = { L: 'left', T: 'through', R: 'right', U: 'reverse' };
  const MOVE_CHIPS = [['L', '↰ Налево'], ['T', '↑ Прямо'], ['R', '↱ Направо'], ['U', '↶ Разворот']];
  let arrowCard = null;

  function lanesToOsm(lanes) {
    return String(lanes || '').split('').map(function (ch) { return MOVE_TURN[ch]; }).filter(Boolean).join(';');
  }

  function pointBack(line, meters) {
    // Точка на подходе за `meters` до узла: там лента подхода, а не перекрёсток.
    let left = meters;
    for (let i = line.length - 1; i > 0; i--) {
      const a = line[i], b = line[i - 1], d = metersApart(a, b);
      if (d >= left) { const t = left / d; return [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]; }
      left -= d;
    }
    return line[0];
  }

  function headingOf(points) {
    const a = points[0], b = points[points.length - 1];
    const kx = Math.cos(a[1] * Math.PI / 180);
    return (Math.atan2((b[0] - a[0]) * kx, b[1] - a[1]) * 180 / Math.PI + 360) % 360;
  }

  function openArrowCard(item) {
    const at = pointBack(item.line, 15);
    snapAt(at).then(function (snap) {
      const road = (snap.candidates || [])[0];
      if (!road) { hint('Подход не нашёлся на карте — сдвиньте карту.'); return; }
      const diff = Math.abs(((headingOf(road.points) - item.heading) + 540) % 360 - 180);
      const side = road.oneWay || diff < 90 ? 'fwd' : 'bwd';
      const model = modelFromMap(road);
      const answers = Object.assign({}, item.answers);
      if (model[side].length) { answers.n = model[side].length; }
      arrowCard = { item: item, road: road, snap: snap, side: side, model: model, answers: answers,
                    lanes: item.layout, sure: item.sure, seq: 0 };
      setSource('rm-sel', [{ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: road.points } }]);
      renderArrowCard();
      predictArrows();
    });
  }

  function arrowCardOpen() { return !!(arrowCard && current && current.arrowCard); }

  function predictArrows() {
    const ac = arrowCard;
    if (!ac) { return; }
    const seq = ++ac.seq;
    post('/api/lanes/arrows/predict', { item: ac.item, answers: ac.answers }).then(function (answer) {
      if (!arrowCardOpen() || seq !== ac.seq || !answer || answer.error) { return; }
      ac.lanes = answer.lanes; ac.sure = answer.sure;
      renderArrowCard();
    });
  }

  function stepper(label, value, min, max, onChange) {
    const row = node('div', '', 'acts');
    row.appendChild(node('span', label + ': ', 'muted'));
    row.appendChild(button('−', 'chip', function () { if (value > min) { onChange(value - 1); } }));
    row.appendChild(node('b', ' ' + value + ' '));
    row.appendChild(button('＋', 'chip', function () { if (value < max) { onChange(value + 1); } }));
    return row;
  }

  function renderArrowCard() {
    const ac = arrowCard, a = ac.answers, item = ac.item;
    openCard('Стрелки на подходе', (item.name || 'без названия') + ' · ' + className(item.cls).toLowerCase() +
             ' · едут на ' + compass(item.heading) + (item.signal ? ' · светофор' : ''));
    current = { arrowCard: true, geom: item.at };
    const set = function (patch) { Object.assign(a, patch); renderArrowCard(); predictArrows(); };
    els.card.appendChild(stepper('Полос перед перекрёстком', a.n, 1, 8, function (v) {
      set({ n: v, left: Math.min(a.left, v), right: Math.min(a.right, v) });
    }));
    els.card.appendChild(node('div', 'Куда можно ехать с этого подхода', 'muted'));
    const chips = node('div', '', 'acts');
    MOVE_CHIPS.forEach(function (chip) {
      const on = a.moves.indexOf(chip[0]) >= 0;
      chips.appendChild(button(chip[1], on ? 'chip on' : 'chip', function () {
        let moves = on ? a.moves.replace(chip[0], '') : a.moves + chip[0];
        moves = 'LTRU'.split('').filter(function (ch) { return moves.indexOf(ch) >= 0; }).join('');
        if (!moves) { return; }
        set({ moves: moves, left: moves.indexOf('L') >= 0 ? Math.max(1, a.left) : 0,
              right: moves.indexOf('R') >= 0 ? Math.max(1, a.right) : 0 });
      }));
    });
    els.card.appendChild(chips);
    if (a.moves.indexOf('L') >= 0) {
      els.card.appendChild(stepper('Полос налево', a.left, 1, a.n, function (v) { set({ left: v }); }));
    }
    if (a.moves.indexOf('R') >= 0) {
      els.card.appendChild(stepper('Полос направо', a.right, 1, a.n, function (v) { set({ right: v }); }));
    }
    const row = node('div', laneGlyphs((ac.lanes || []).map(function (l) { return { turns: lanesToOsm(l) }; })), 'arrow-row');
    row.style.fontSize = '26px';
    row.style.letterSpacing = '6px';
    row.style.margin = '10px 0 2px';
    els.card.appendChild(row);
    const sure = ac.sure >= 0.8 ? 'модель уверена' : ac.sure >= 0.5 ? 'модель почти уверена — проверьте' : 'модель сомневается — проверьте полосы';
    els.card.appendChild(node('div', 'Слева направо по ходу движения · ' + sure, 'muted'));
    const acts = actions();
    acts.appendChild(button('Готово', 'primary', applyArrows));
    acts.appendChild(button('Пропустить', 'ghost', function () { closeCard(); arrowCard = null; goTo(queueAt + 1); }));
    acts.appendChild(button('Полосы целиком', 'ghost', function () {
      const keep = arrowCard; arrowCard = null; openRoadCard(keep.road, keep.snap, pointBack(keep.item.line, 15), 'lanes');
    }));
  }

  function applyArrows() {
    const ac = arrowCard;
    if (!ac || !ac.lanes) { return; }
    const model = { fwd: ac.model.fwd.map(copyLane), bwd: ac.model.bwd.map(copyLane),
                    centre: ac.model.centre, hours: null };
    model[ac.side] = ac.lanes.map(function (l) { const turns = lanesToOsm(l); return turns ? { turns: turns } : {}; });
    if (!ac.road.oneWay && !model[ac.side === 'fwd' ? 'bwd' : 'fwd'].length) {
      model[ac.side === 'fwd' ? 'bwd' : 'fwd'] = [{}];
    }
    const props = layoutProps(model);
    const road = ac.road;
    const payload = { kind: 'lane_layout', geom: road.points.map(function (p) { return [p[0], p[1]]; }),
                      raw: middleOf(road.points), anchor: road.anchor, fingerprint: ac.snap && ac.snap.fingerprint,
                      props: props, note: 'стрелки по ответам (lane_ml)', status: ACCEPTED };
    dropPending('lane_layout', road);
    stage(editStep('Стрелки · ' + (ac.item.name || 'подход') + ' · ' +
                   laneGlyphs(model[ac.side]), payload, null));
    post('/api/lanes/arrows/answer', { item: ac.item, answers: ac.answers, lanes: ac.lanes });
    arrowCard = null;
    closeCard();
    queue = queue.filter(function (q) { return q.arrows !== ac.item; });
    queueAt = Math.min(queueAt, queue.length - 1);
    renderTodo();
    const next = queue.findIndex(function (q) { return q.group === 'arrows'; });
    if (next >= 0) { setTimeout(function () { goTo(next); }, 300); }
  }

  // «Налево никто не поворачивает» с сильной цифрой — пачкой в черновик:
  // правка точечная, видна в «Моих правках» и отменяется по одной. Развороты,
  // смещённые оси и лишние дороги — только карточкой: им нужна геометрия.
  function bulkHints(box, hints) {
    const strong = hints.filter(function (h) {
      return h && h.kind === 'no_left' && h.strength === 'strong' && isFinite(h.from_bearing) && isFinite(h.to_bearing);
    });
    if (strong.length < 2) { return; }
    const row = node('div', '', 'acts');
    row.appendChild(button('Запретить налево в ' + strong.length + ' надёжных местах', 'ghost', function () {
      if (!window.confirm('Поставить запрет поворота налево в ' + strong.length + ' местах, где по трекам '
                          + 'налево не поворачивает никто при большом потоке? Шаги лягут в черновик.')) { return; }
      stage(chain('Запрет налево по трекам · ' + strong.length, strong.map(function (h) {
        return editStep('Налево нельзя (треки, поток ' + h.flow + ')', {
          kind: 'turn_ban', geom: h.point, raw: h.point, status: ACCEPTED,
          note: 'подсказка по трекам: ' + h.text,
          props: { restriction: 'no_left_turn', from_bearing: h.from_bearing, to_bearing: h.to_bearing },
        }, null);
      })));
      queue = queue.filter(function (item) { return strong.indexOf(item.hint) < 0; });
      renderTodo();
    }));
    box.appendChild(row);
  }

  function goTo(index) {
    if (!queue.length) { return; }
    queueAt = (index + queue.length) % queue.length;
    const item = queue[queueAt];
    walking = true;
    clearTimeout(walkTimer);
    walkTimer = setTimeout(function () { walking = false; }, 1200);
    if (!item.miss) { map.jumpTo({ center: item.point, zoom: Math.max(map.getZoom(), 18) }); }
    hint(item.title + ' — ' + item.help);
    renderTodo();
    if (item.hint) { setTimeout(function () { runHint(item.hint); }, 450); }
    if (item.miss) { showMissCard(item.miss); }
    if (item.draft) { setTimeout(function () { select(item.id); }, 500); }
    if (item.lanes) { setTimeout(function () { place(item.point, null); }, 500); }
    if (item.segment) { setTimeout(function () { snapAt(item.point).then(function (snap) {
      const c = (snap.candidates || [])[0];
      if (c) { openRoadCard(c, snap, item.point, 'segment'); } else { hint('Дорога участка не нашлась — сдвиньте карту.'); }
    }); }, 500); }
    if (item.junction) { setTimeout(function () { showJunctionCard(item.junction); }, 500); }
    if (item.arrows) { setTimeout(function () { openArrowCard(item.arrows); }, 450); }
    if (item.conflict) { setTimeout(function () { snapAt(item.point).then(function (snap) {
      const c = (snap.candidates || [])[0];
      if (c) { openRoadCard(c, snap, item.point, 'lanes'); } else { hint('Дорога не нашлась — сдвиньте карту.'); }
    }); }, 500); }
    if (item.limit) {
      setTimeout(function () {
        setTool('maxspeed');
        placeLimit(item.point, null);
        hint('Знак ' + item.limit.limit + ', а свободный поток едет ' + item.limit.observed +
             ' км/ч — проверьте знак на месте или по панораме.', true);
      }, 500);
    }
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
    get('/api/edits/mine').then(function (data) {
      if (data && !data.aborted) { renderMine(data.edits || []); }
    });
  }

  function renderMine(list) {
    els.mine.innerHTML = '';
    els.minesum.textContent = 'Мои правки' + (list.length + pending.length ? ' · ' + (list.length + pending.length) : '');
    // Всё, что я изменил, — по шагам пути до водителя: так видно, что уже
    // доехало, что ждёт сборки, а что ещё даже не сохранено.
    if (pending.length) {
      els.mine.appendChild(node('div', 'Не сохранено · ' + pending.length, 'ttl-stage'));
      pending.forEach(function (step, index) {
        const row = node('div', '', 'mine-row');
        row.appendChild(button(step.label, 'todo-row', function () {
          if (step.at) { map.jumpTo({ center: step.at, zoom: Math.max(map.getZoom(), 18) }); }
        }));
        row.appendChild(button('Убрать из черновика', 'act ghost', function () {
          pending.splice(index, 1);
          renderPending();
          reloadMine();
        }));
        els.mine.appendChild(row);
      });
    }
    const groups = [['failed', 'Не легли на карту'], [1, 'Сохранено — ждёт сборки'],
                    [2, 'Собрано — ждёт подписи'], [3, 'У водителей'], [-1, 'Отменённые']];
    groups.forEach(function (group) {
      const items = list.filter(function (edit) {
        if (group[0] === 'failed') { return notLaid(edit); }
        return stageOf(edit) === group[0] && !notLaid(edit);
      });
      if (!items.length) { return; }
      els.mine.appendChild(node('div', group[1] + ' · ' + items.length, 'ttl-stage'));
      items.forEach(function (edit) {
        const gone = edit.status === 3;
        const row = node('div', '', 'mine-row');
        row.appendChild(button('#' + edit.id + ' · ' + editLabel(edit) + ' · ' + ago(edit.updated) +
                               (notLaid(edit) ? ' · не легла на карту: ' + edit.build_reason : ''),
                               'todo-row' + (gone ? ' gone' : ''), function () { showEdit(edit); }));
        row.appendChild(button(gone ? 'Вернуть правку' : 'Отменить правку', 'act ghost', function () {
          if (gone) {
            stage(editStep('Вернуть правку #' + edit.id, Object.assign({}, edit, { status: ACCEPTED }), null));
          } else {
            stage(withdrawStep(edit));
          }
          reloadMine();
        }));
        els.mine.appendChild(row);
      });
    });
    if (!list.length && !pending.length) { els.mine.appendChild(node('div', 'Своих правок пока нет.', 'muted')); }
  }

  function showEdit(edit) {
    known[edit.id] = edit;
    const at = (edit.draw && edit.draw.point) || pointOf(edit.geom);
    if (at) { map.jumpTo({ center: at, zoom: Math.max(map.getZoom(), 18) }); }
    if (edit.status === 3) { hint('Правка #' + edit.id + ' отменена. «Вернуть правку» — кнопка рядом в списке.'); return; }
    setTimeout(function () { select(edit.id); }, 400);
  }

  function setTab(name) {
    sideTab = name;
    els.worksum.classList.toggle('on', name === 'work');
    els.minesum.classList.toggle('on', name === 'mine');
    els.todo.hidden = name !== 'work';
    els.mine.hidden = name !== 'mine';
    if (name === 'mine') { reloadMine(); }
  }

  // --- Перекрёсток: контур руками -------------------------------------------

  function showJunctionCard(spot) {
    openCard('Проверить перекрёсток', 'Посмотрите на серый асфальт перекрёстка на карте. Ровный, без пятен и дыр — '
             + 'нажмите «Нормальный». Кривой — «Обвести контур»: щёлкайте по краю асфальта, Enter — замкнуть; '
             + 'сборка поставит ваш контур вместо своего.');
    const row = actions();
    row.appendChild(button('Обвести контур', 'primary', function () { startJunction(spot.point); }));
    row.appendChild(button('Нормальный', '', function () {
      post('/api/junction/review', { lat: spot.point[1], lon: spot.point[0] }).then(function (result) {
        if (result.error) { hint(result.error); return; }
        closeCard();
        hint('Отмечен как нормальный — из очереди ушёл.');
        queue = queue.filter(function (item) { return item.junction !== spot; });
        queueAt = Math.min(queueAt, queue.length - 1);
        renderTodo();
      });
    }));
    row.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  function startJunction(at) {
    setTool('area:' + JUNCTION_AREA);
    if (!takeJunction(map.project(at))) {
      hint('Контура на карте здесь нет — обведите асфальт щелчками, Enter — замкнуть.');
    }
  }

  function takeJunction(point) {
    if (!drawing || drawing.area !== JUNCTION_AREA || drawing.points.length || !map.getLayer('radar-junction')) {
      return false;
    }
    const box = [[point.x - 10, point.y - 10], [point.x + 10, point.y + 10]];
    const at = map.unproject(point);
    let best = null, bestScore = 0;
    map.queryRenderedFeatures(box, { layers: ['radar-junction'] }).forEach(function (feature) {
      const polygons = feature.geometry.type === 'Polygon' ? [feature.geometry.coordinates]
                     : feature.geometry.type === 'MultiPolygon' ? feature.geometry.coordinates : [];
      polygons.forEach(function (polygon) {
        const ring = polygon[0];
        const score = ringArea(ring) * (pointInRing([at.lng, at.lat], ring) ? 10 : 1);
        if (score > bestScore) { bestScore = score; best = ring; }
      });
    });
    if (!best) { return false; }
    const ring = best.slice(0, best.length - 1);
    let tolerance = 1.0;
    let simple = simplifyRing(ring, tolerance);
    while (simple.length > 40 && tolerance < 8) { tolerance *= 1.6; simple = simplifyRing(ring, tolerance); }
    drawing.points = simple;
    drawing.joins = simple.map(function () { return []; });
    renderDrawing();
    hint('Контур взят с карты: тяните вершины, середины — добавить, Delete — убрать, Enter — готово.', true);
    return true;
  }

  // --- Магнит и выбор дороги ---------------------------------------------

  function snapAt(ll, extra) {
    return post('/api/snap', Object.assign({ lat: ll[1], lon: ll[0], touch: coarse }, extra || {}));
  }

  function signature(candidates) {
    return candidates.map(function (c) { return c.cls + ':' + c.name; }).join('|');
  }

  function clearPicks() {
    pickHandler = null;
    setSource('rm-picks', []);
  }

  function place(ll, existing) {
    snapAt(ll).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { place(ll, existing); }); return; }
      const list = snap.candidates || [];
      if (!list.length) { hint('Вне дороги. Щёлкните по проезжей части.'); return; }
      if (tool === 'select' && !existing) {
        if (snap.ambiguous) { offerChoice(ll, list, snap, existing, signature(list)); return; }
        openRoadCard(list[0], snap, ll);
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

  function offerChoice(ll, list, snap, existing, key) {
    const colours = ['#0b62d0', '#e08a00', '#e5484d'];
    setSource('rm-picks', list.map(function (candidate, index) {
      return { type: 'Feature', properties: { colour: colours[index], index: index },
               geometry: { type: 'LineString', coordinates: candidate.points } };
    }));
    openCard('Какая дорога?', 'Здесь рядом несколько проезжих частей. Выберите цифрой или щелчком по '
             + 'цветной линии — выбор запомнится до конца сеанса.');
    list.forEach(function (candidate, index) {
      const pick = button((index + 1) + ' · ' + (candidate.name ? candidate.name + ' · ' + className(candidate.cls).toLowerCase()
                                                                 : className(candidate.cls)) +
                          ' · ' + candidate.meters + ' м', 'pick', function () {
        remembered[key] = index;
        adopt(ll, candidate, snap, existing, 'выбор');
      });
      pick.style.borderLeftColor = colours[index];
      els.card.appendChild(pick);
    });
    actions().appendChild(button('Отмена', 'ghost', closeCard));
    pickHandler = function (index) {
      remembered[key] = index;
      adopt(ll, list[index], snap, existing, 'выбор');
    };
  }

  function adopt(ll, candidate, snap, existing, source) {
    clearPicks();
    if (tool === 'select' && !existing) { openRoadCard(candidate, snap, ll); return; }
    if (!existing && (tool === 'lanes' || tool === 'turn_lanes')) { openRoadCard(candidate, snap, ll, 'lanes'); return; }
    if (source === 'память') { hint('Сторона выбрана как в прошлый раз. Esc — выбрать другую.'); }
    current = existing ? Object.assign({}, existing) : { kind: tool, props: {}, note: '' };
    current.raw = ll;
    current.geom = candidate.point;
    current.anchor = candidate.anchor;
    current.fingerprint = snap.fingerprint;
    setSource('rm-sel', [{ type: 'Feature', properties: {},
                           geometry: { type: 'LineString', coordinates: candidate.points } }]);
    if (current.kind === 'u_turn') { showUTurnCard(candidate.anchor, candidate); }
    else { showLanesCard(candidate.anchor, candidate); }
    attachDragger(function (to) { place(to, current); });
  }

  function attachDragger(onDrop) {
    if (dragger) { dragger.remove(); }
    const element = node('div', '', 'handle pin');
    element.title = 'Тянуть — переставить';
    dragger = new maplibregl.Marker({ element: element, draggable: true })
      .setLngLat(pointOf(current.geom)).addTo(map);
    dragger.on('dragend', function () {
      const at = dragger.getLngLat();
      onDrop([at.lng, at.lat]);
    });
  }

  // --- Полосы, направления, разворот --------------------------------------

  function showLanesCard(anchor, road) {
    const where = anchor
      ? className(anchor.cls) + (anchor.name ? ' · ' + anchor.name : '') + ' · ' + headingWords(anchor.bearing)
      : 'Вне дороги';
    openCard((NAMES[current.kind] || current.kind) + (current.id ? ' · #' + current.id : ''), where);
    if (current.id) { addPipeline(known[current.id]); }
    if (road && road.lanes) {
      els.card.appendChild(node('div', 'Сейчас на карте: ' + road.lanes + ' полос всего (обе стороны) · ' + road.width + ' м', 'muted'));
    }
    const lanes = field('Полос всего (обе стороны)', 'number', (current.props && current.props.lanes) || '');
    els.card.appendChild(lanes.label);
    let turnPickers = [];
    const turnRow = node('div', '', 'turnrow');
    function drawTurns() {
      const count = Math.max(0, Math.min(8, parseInt(lanes.input.value, 10) || 0));
      const before = turnPickers.map(function (p) { return p.value; });
      const was = ((current.props && current.props.turns) || '').split('|');
      turnRow.innerHTML = '';
      turnPickers = [];
      for (let i = 0; i < count; i += 1) {
        const pick = picker('Полоса ' + (i + 1) + ' слева', TURNS, before[i] || was[i] || 'through');
        turnRow.appendChild(pick.label);
        turnPickers.push(pick.input);
      }
    }
    function turnsNow() {
      return current.kind === 'turn_lanes' ? turnPickers.map(function (p) { return p.value; }).join('|') : null;
    }
    if (current.kind === 'turn_lanes') {
      els.card.appendChild(turnRow);
      lanes.input.addEventListener('input', drawTurns);
      drawTurns();
    }
    const note = field('Почему (необязательно)', 'text', current.note || '');
    els.card.appendChild(note.label);
    function done() { commitLanes(parseInt(lanes.input.value, 10), note.input.value, turnsNow()); }
    [lanes.input, note.input].forEach(function (input) {
      input.addEventListener('keydown', function (e) { if (e.key === 'Enter') { e.preventDefault(); done(); } });
    });
    const row = actions();
    row.appendChild(button('Готово', 'primary', done));
    if (!current.id && current.kind === 'lanes' && current.raw) {
      row.appendChild(button('На всю улицу', '', function () {
        const count = parseInt(lanes.input.value, 10);
        if (!(count >= 1 && count <= 15)) { hint('Полос от 1 до 15.'); return; }
        const at = current.raw;
        stage({ label: 'Полосы ' + count + ' на всю улицу', at: at, preview: null,
                run: function () { return post('/api/edit/street', { lat: at[1], lon: at[0], lanes: count }); },
                revert: function () {
                  return Promise.resolve({ error: 'улицу целиком отменяют в «Моих правках»' });
                } });
        closeCard();
      }));
    }
    if (current.id) {
      const id = current.id;
      row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(known[id])); closeCard(); }));
    }
    row.appendChild(button('Отмена', 'ghost', closeCard));
    els.card.appendChild(node('div', 'Число и Enter · Esc — закрыть · красную ручку можно тянуть', 'muted keys'));
    lanes.input.focus();
    lanes.input.select();
  }

  // Разворот в разрыве разделительной: одна простая правка — «есть» (с шириной
  // разрыва и карманом) или «нет». Карта рисует разрыв, маршрут читает ту же
  // правку, поэтому картинка и маршрут не расходятся.
  function showUTurnCard(anchor, road) {
    const props = current.props || {};
    const legacy = !!current.id && props.allow === undefined;
    const where = anchor
      ? className(anchor.cls) + (anchor.name ? ' · ' + anchor.name : '') + ' · ' + headingWords(anchor.bearing)
      : 'Вне дороги';
    openCard('Разворот в разрыве' + (current.id ? ' · #' + current.id : ''), where);
    if (current.id) { addPipeline(known[current.id]); }
    if (legacy) {
      els.card.appendChild(node('div', 'Старая отметка «разворот» без решения. Выберите ниже — карта и маршрут получат одну правку.', 'muted'));
    }
    let allow = props.allow === undefined ? true : !!props.allow;
    const details = node('div');
    const gap = field('Ширина разрыва, м (8–40)', 'number', props.gap_m || 14);
    gap.input.min = '8';
    gap.input.max = '40';
    const pocket = check('Есть карман — отдельная полоса перед разрывом', !!props.pocket);
    details.appendChild(gap.label);
    details.appendChild(pocket.label);
    details.hidden = !allow;
    const explain = node('div', '', 'muted');
    function say() {
      explain.textContent = allow
        ? 'Карта нарисует разрыв и стрелку разворота, а маршрут будет считать его разрешённым.'
        : 'Карта закроет разрыв OSM, а маршрут не поведёт через разворот.';
    }
    els.card.appendChild(segmented([['yes', 'Разворот есть', 'разрыв в разделительной'],
                                    ['no', 'Разворота нет', 'закрыть разрыв OSM']],
                                   allow ? 'yes' : 'no', function (value) {
      allow = value === 'yes';
      details.hidden = !allow;
      say();
    }));
    els.card.appendChild(details);
    const note = field('Почему (необязательно)', 'text', current.note || '');
    els.card.appendChild(note.label);
    say();
    els.card.appendChild(explain);
    els.card.appendChild(node('div', 'Карта обновится со сборкой («Выкатить», около 4 часов), маршруты — со сборкой маршрутов (раз в месяц).', 'muted'));
    function done() {
      const width = parseFloat(gap.input.value);
      if (allow && !(width >= 8 && width <= 40)) { hint('Ширина разрыва — от 8 до 40 метров.'); return; }
      const next = allow ? { allow: true, gap_m: Math.round(width * 10) / 10, pocket: !!pocket.input.checked } : { allow: false };
      const before = current.id ? known[current.id] : null;
      const payload = { kind: 'u_turn', geom: current.geom, raw: current.raw, anchor: current.anchor,
                        fingerprint: current.fingerprint, props: next, note: note.input.value || '', status: ACCEPTED };
      if (current.id) { payload.id = current.id; payload.version = current.version; }
      const step = editStep(allow ? 'Разворот есть · ' + next.gap_m + ' м' : 'Разворота нет', payload, before);
      if (before) { step.hides = before.id; }
      closeCard();
      stage(step);
    }
    const row = actions();
    row.appendChild(button('Готово', 'primary', done));
    if (current.id) {
      const id = current.id;
      row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(known[id])); closeCard(); }));
    }
    row.appendChild(button('Отмена', 'ghost', closeCard));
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
    rememberSpot(current.raw);
    const step = editStep((NAMES[payload.kind] || payload.kind) + ' · ' + lanes, payload, before);
    if (before) { step.hides = before.id; }
    const cls = current.anchor && current.anchor.cls;
    const warnings = [];
    if (cls && lanes > (MAX_LANES[cls] || 15)) {
      warnings.push('У класса «' + className(cls) + '» обычно не больше ' + MAX_LANES[cls] +
                    ' полос всего — сборка срежет до этого числа.');
    }
    if (current.kind === 'turn_lanes' && turns && turns.split('|').every(function (t) { return t === 'through'; })) {
      warnings.push('Все полосы «прямо» — стрелки ничего не добавят к карте.');
    }
    closeCard();
    stageChecked(step, warnings);
  }

  // --- Обстановка и точки --------------------------------------------------

  function placePoint(ll, code) {
    snapAt(ll, { preferNode: code === 1 || code === 3 }).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { placePoint(ll, code); }); return; }
      // Шлагбаум стоит и на въезде во двор, где дороги в сети может не быть.
      if (!snap.onRoad && code !== 7) {
        const two = (snap.candidates || []).length > 1;
        hint(two ? 'Здесь рядом две дороги — щёлкните точнее по нужной проезжей части.'
                 : 'Вне дороги. ' + POINTS[code] + ' ставится на проезжей части.');
        cursorNote(two ? 'Две дороги рядом — щёлкните точнее' : 'Вне дороги — щёлкните по проезжей части', true);
        return;
      }
      const step = editStep(POINTS[code], {
        kind: 'point', geom: snap.onRoad ? snap.point : ll, raw: ll, anchor: snap.anchor || null,
        fingerprint: snap.fingerprint, props: { point: code }, status: ACCEPTED }, null);
      const warnings = [];
      if ((code === 1 || code === 3) && snap.onRoad && !snap.atNode) {
        warnings.push(POINTS[code] + ' встал не на перекрёсток. Если перекрёстка рядом нет — '
                      + 'проверьте, не ошиблись ли местом.');
      }
      if (code === 7 && !snap.onRoad) {
        warnings.push('Шлагбаум стоит вне дорог сети — проверьте, что въезд нарисован.');
      }
      const twin = editsInFrame.concat(pending.map(function (p) { return p.preview || {}; }))
        .filter(function (e) {
          return e && e.kind === 'point' && (e.props || {}).point === code && Array.isArray(e.geom) &&
                 !Array.isArray(e.geom[0]) && metersApart(e.geom, step.preview.geom) < 8;
        })[0];
      if (twin) { warnings.push('Рядом (ближе 8 м) уже есть такая же точка — похоже на дубль.'); }
      stageChecked(step, warnings);
    });
  }

  function hideStep(code, at, label, what) {
    if (what) { return hideGeneratedStep(what, at, label); }
    return editStep(label || ('Скрыть: ' + POINTS[code]),
                    { kind: 'point_hide', geom: at, raw: at, props: { point: code }, status: ACCEPTED }, null);
  }

  function basePointMove(code, at, what) {
    return {
      what: POINTS[code].toLowerCase(), from: at, origin: at, limit: 0, icon: ICON_SVG[code] ? 'rm-pt-' + code : null,
      drop: function (to, free) {
        (free ? Promise.resolve({}) : snapAt(to)).then(function (snap) {
          const spot = snap.onRoad ? snap.point : to;
          stage(chain('Сдвинуть: ' + POINTS[code] + ' на ' + Math.round(metersApart(at, spot)) + ' м', [
            hideStep(code, at, 'было здесь', what),
            editStep(POINTS[code], { kind: 'point', geom: spot, raw: to, anchor: snap.anchor || null,
                                     fingerprint: snap.fingerprint, props: { point: code }, status: ACCEPTED }, null),
            { trace: [{ from: at, to: spot }], run: function () { return Promise.resolve({}); },
              revert: function () { return Promise.resolve({}); } },
          ]));
          closeCard();
        });
      },
    };
  }

  function ownPointMove(edit) {
    const code = (edit.props || {}).point;
    return {
      what: editLabel(edit).toLowerCase(), from: pointOf(edit.geom), origin: pointOf(edit.geom), limit: 0,
      icon: ICON_SVG[code] ? 'rm-pt-' + code : null,
      drop: function (to, free) {
        (free ? Promise.resolve({}) : snapAt(to)).then(function (snap) {
          const spot = snap.onRoad ? snap.point : to;
          const step = editStep('Сдвинуть #' + edit.id, Object.assign({}, edit, {
            geom: spot, raw: to, anchor: snap.anchor || edit.anchor, fingerprint: snap.fingerprint,
            status: ACCEPTED }), edit);
          step.hides = edit.id;
          step.trace = [{ from: pointOf(edit.geom), to: spot, ghost: ICON_SVG[code] ? 'rm-pt-' + code : null }];
          stage(step);
          closeCard();
        });
      },
    };
  }

  function swapOwnPoint(edit, next) {
    const step = editStep('#' + edit.id + ' → ' + POINTS[next], Object.assign({}, edit, {
      props: Object.assign({}, edit.props || {}, { point: next }), status: ACCEPTED }), edit);
    step.hides = edit.id;
    stage(step);
  }

  function swapBasePoint(code, at, next, what) {
    stage(chain(POINTS[code] + ' → ' + POINTS[next], [
      hideStep(code, at, undefined, what),
      editStep(POINTS[next], { kind: 'point', geom: at, raw: at, props: { point: next }, status: ACCEPTED }, null),
    ]));
  }

  // Точка с карты приложения (из OSM): сдвинуть, скрыть, заменить.
  function showBasePoint(code, at, what) {
    closeCard();
    openCard(what ? GENERATED_NAMES[what] : POINTS[code], what
      ? 'Нарисовано сборкой по данным OSM. «Скрыть» уберёт это с карты, «Сдвинуть» перенесёт на новое место; сам OSM не меняется.'
      : 'С карты (из OSM). Изменение уйдёт в карту со следующей сборкой; сам OSM не меняется.');
    current = { base: code, at: at, what: what || null };
    setMovable(basePointMove(code, at, what));
    setSource('rm-sel', [{ type: 'Feature', properties: {},
                           geometry: { type: 'LineString', coordinates: circle(at, 6) } }]);
    if (dragger) { dragger.remove(); dragger = null; }
    els.card.appendChild(node('div', 'Сдвинуть: потяните сам значок на карте или нажмите «Сдвинуть» и щёлкните, куда.', 'muted'));
    const swap = picker('Заменить на', SWAPPABLE.filter(function (c) { return c !== code; })
      .map(function (c) { return [c, POINTS[c]]; }), null);
    els.card.appendChild(swap.label);
    const row = actions();
    row.appendChild(button('Сдвинуть', '', function () { beginMove(basePointMove(code, at, what), false); }));
    row.appendChild(button('Скрыть', 'danger', function () { stage(hideStep(code, at, undefined, what)); closeCard(); }));
    row.appendChild(button('Заменить', '', function () {
      const next = parseInt(swap.input.value, 10);
      stage(chain(POINTS[code] + ' → ' + POINTS[next], [
        hideStep(code, at, undefined, what),
        editStep(POINTS[next], { kind: 'point', geom: at, raw: at, props: { point: next }, status: ACCEPTED }, null),
      ]));
      closeCard();
    }));
    row.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  // Своя поставленная точка: тянуть, сменить тип, снять.
  function showOwnPoint(edit) {
    const props = edit.props || {};
    const code = props.point;
    openCard(editLabel(edit) + ' · #' + edit.id, stateOf(edit).what + (edit.author ? ' · ' + edit.author : ''));
    addPipeline(edit);
    if (edit.kind === 'point') {
      setMovable(ownPointMove(edit));
      if (dragger) { dragger.remove(); dragger = null; }
      els.card.appendChild(node('div', 'Сдвинуть: потяните сам значок на карте или нажмите «Сдвинуть» и щёлкните, куда.', 'muted'));
      const swap = picker('Тип', SWAPPABLE.map(function (c) { return [c, POINTS[c]]; }), code);
      els.card.appendChild(swap.label);
      swap.input.addEventListener('change', function () {
        swapOwnPoint(edit, parseInt(swap.input.value, 10));
        closeCard();
      });
    }
    const row = actions();
    if (edit.kind === 'point') {
      row.appendChild(button('Сдвинуть', '', function () { beginMove(ownPointMove(edit), false); }));
    }
    row.appendChild(button(edit.kind === 'point_hide' ? 'Вернуть точку на карту' : 'Отменить правку', 'danger', function () {
      stage(withdrawStep(edit));
      closeCard();
    }));
    row.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  // --- Ограничение скорости -----------------------------------------------
  //
  // Лимит говорит голосом («Превышение скорости») и считает штраф. Правка
  // садится на ось дороги и уходит в ежемесячную сборку лимитов, а не в тайлы.

  const LIMITS = [20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130];

  function placeLimit(ll, existing) {
    snapAt(ll).then(function (snap) {
      if (snap.error) { problem(snap.error, ll, function () { placeLimit(ll, existing); }); return; }
      if (!snap.onRoad || !snap.anchor) { hint('Вне дороги или две дороги рядом — щёлкните точнее по нужной улице.'); return; }
      const road = (snap.candidates || [])[0] || {};
      get('/api/limit?lat=' + snap.point[1].toFixed(6) + '&lon=' + snap.point[0].toFixed(6) +
          '&bearing=' + snap.anchor.bearing).then(function (now) {
        showLimitCard(ll, snap, road, now && now.limit ? now : null, existing);
      });
    });
  }

  function showLimitCard(ll, snap, road, now, existing) {
    closeCard();
    const props = existing ? existing.props || {} : {};
    openCard('Ограничение скорости' + (existing ? ' · #' + existing.id : ''),
             (road.name || className(snap.anchor.cls)) + ' · ' + headingWords(snap.anchor.bearing));
    if (existing) { addPipeline(existing); }
    els.card.appendChild(node('div', now ? 'Сейчас у водителей: ' + now.limit + ' км/ч (из данных лимитов)'
                                         : 'Сейчас знака в данных нет — приложение берёт лимит по классу дороги.', 'muted'));
    current = { kind: 'maxspeed', geom: snap.point, raw: ll, anchor: snap.anchor, fingerprint: snap.fingerprint };
    setSource('rm-sel', road.points ? [{ type: 'Feature', properties: {},
                                         geometry: { type: 'LineString', coordinates: road.points } }] : []);
    const pick = picker('Знак', LIMITS.map(function (v) { return [v, v + ' км/ч']; }), props.limit || (now ? now.limit : 60));
    els.card.appendChild(pick.label);
    const both = check('В обе стороны', props.both !== false && !road.oneWay);
    els.card.appendChild(both.label);
    const note = field('Чем проверено (знак, фото, был на месте)', 'text', existing ? existing.note || '' : '');
    els.card.appendChild(note.label);
    els.card.appendChild(node('div', 'Лимит распространится на участок этой улицы до ближайших перекрёстков. '
                              + 'У водителей — после ежемесячной сборки лимитов и подписи владельцем.', 'muted'));
    const row = actions();
    row.appendChild(button('Готово', 'primary', function () {
      const limit = parseInt(pick.input.value, 10);
      const payload = { kind: 'maxspeed', geom: snap.point, raw: ll, anchor: snap.anchor,
                        fingerprint: snap.fingerprint, props: { limit: limit, both: both.input.checked },
                        note: note.input.value || '', status: ACCEPTED };
      if (existing) { payload.id = existing.id; payload.version = existing.version; }
      const step = editStep('Ограничение ' + limit + ' · ' + (road.name || className(snap.anchor.cls)), payload, existing);
      if (existing) { step.hides = existing.id; }
      const warnings = [];
      if (now && Math.abs(now.limit - limit) >= 30) {
        warnings.push('Было ' + now.limit + ', станет ' + limit + ' — большой шаг. Проверьте знак на месте.');
      }
      if (snap.anchor.cls <= 2 && limit < 50) { warnings.push('На магистрали знак ниже 50 бывает редко — проверьте.'); }
      if (snap.anchor.cls >= 6 && limit > 60) { warnings.push('Во дворе и на жилой улице выше 60 не бывает.'); }
      closeCard();
      stageChecked(step, warnings);
    }));
    if (existing) { row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(existing)); closeCard(); })); }
    row.appendChild(button('Отмена', 'ghost', closeCard));
  }

  function markArea(ll) {
    stage(editStep('Не менять автоматически', { kind: 'lock', geom: ll, raw: ll, props: { radius: 120 },
                                            status: ACCEPTED }, null));
  }

  // --- Правки маршрута ----------------------------------------------------

  function placeRoute(ll, preset) {
    current = { kind: tool, geom: ll, raw: ll, props: {}, note: '' };
    if (tool === 'turn_ban') {
      const pad = 0.0006;
      roadsAround([ll[1] - pad, ll[0] - pad, ll[1] + pad, ll[0] + pad]).then(function (roads) {
        const arms = armsAt(ll, roads);
        if (arms.length < 3) {
          hint('Щёлкните в центр перекрёстка: здесь видно меньше трёх ветвей.');
          current = null;
          return;
        }
        current.arms = arms;
        if (preset && typeof preset.from_bearing === 'number' && typeof preset.to_bearing === 'number') { current.preset = preset; }
        showRouteCard();
      });
      return;
    }
    if (tool === 'unbarrier') { showRouteCard(); return; }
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
    openCard((NAMES[current.kind] || current.kind) + (current.id ? ' · #' + current.id : ''),
             'Влияет на маршруты, на карте не рисуется. Дойдёт до водителей со сборкой маршрутов (раз в месяц).');
    let fields = {};
    if (current.kind === 'turn_ban') {
      const arms = current.arms || [];
      const options = arms.map(function (b) { return [Math.round(b), compass(b) + ' (' + Math.round(b) + '°)']; });
      const fromArm = props.from_bearing !== undefined ? Math.round((props.from_bearing + 180) % 360) : null;
      const from = picker('Откуда едут', options.length ? options : [[fromArm, compass(fromArm)]], fromArm);
      const to = picker('Куда нельзя', options.length ? options : [[props.to_bearing, compass(props.to_bearing)]],
                        props.to_bearing);
      const restriction = picker('Запрет', RESTRICTIONS, props.restriction || 'no_left_turn');
      const guess = function () { restriction.input.value = turnKind(Number(from.input.value), Number(to.input.value)); };
      from.input.addEventListener('change', guess);
      to.input.addEventListener('change', guess);
      [from, to, restriction].forEach(function (f) { els.card.appendChild(f.label); });
      if (current.preset && arms.length > 1) {
        // Подсказка по трекам: подход и выезд — ближайшие к предложенным азимутам ветви перекрёстка.
        const nearArm = function (target) {
          let best = arms[0], gap = 361;
          arms.forEach(function (arm) {
            const diff = Math.abs(((arm - target + 540) % 360) - 180);
            if (diff < gap) { best = arm; gap = diff; }
          });
          return String(Math.round(best));
        };
        from.input.value = nearArm((current.preset.from_bearing + 180) % 360);
        to.input.value = nearArm(current.preset.to_bearing);
        restriction.input.value = 'no_left_turn';
        els.card.appendChild(node('div', 'Предложено по трекам: подход ' + compass((current.preset.from_bearing + 180) % 360) +
                                  ', выезд ' + compass(current.preset.to_bearing) + '. Проверьте ветви и запрет.', 'muted'));
      } else if (!current.id && arms.length > 1) { to.input.value = String(Math.round(arms[1])); guess(); }
      fields = { from: from, to: to, restriction: restriction };
    } else if (current.kind === 'no_entry' || current.kind === 'oneway') {
      const b = Math.round(props.bearing || 0);
      const back = (b + 180) % 360;
      fields.bearing = picker(current.kind === 'no_entry' ? 'Въезд запрещён в сторону' : 'Едут только в сторону',
                              [[b, compass(b) + ' (' + b + '°)'], [back, compass(back) + ' (' + back + '°)']], b);
      els.card.appendChild(fields.bearing.label);
    } else {
      els.card.appendChild(node('div', 'Ближайший барьер (до 15 м), перекрывающий проезд, маршруты перестанут учитывать.', 'muted'));
    }
    const evidence = picker('Чем проверено', EVIDENCE, props.evidence || 'survey');
    els.card.appendChild(evidence.label);
    const note = field('Почему (необязательно)', 'text', current.note || '');
    els.card.appendChild(note.label);
    const row = actions();
    row.appendChild(button('Готово', 'primary', function () {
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
      const kept = current.props || {};
      if (kept.path) { out.path = kept.path; out.path_at = kept.path_at; out.junction = kept.junction; }
      const payload = { kind: current.kind, geom: current.geom, raw: current.raw, anchor: current.anchor || null,
                        props: out, note: note.input.value || '', status: ACCEPTED };
      const before = current.id ? known[current.id] : null;
      if (current.id) { payload.id = current.id; payload.version = current.version; }
      const step = editStep(NAMES[payload.kind], payload, before);
      if (before) { step.hides = before.id; }
      stage(step);
      closeCard();
    }));
    if (current.id) {
      const id = current.id;
      row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(known[id])); closeCard(); }));
    }
    row.appendChild(button('Отмена', 'ghost', closeCard));
  }

  // --- Улица: поправить, назвать, убрать ----------------------------------

  // Перерисовка дороги OSM не должна стирать то, что о ней известно: имя,
  // измеренное число полос, мост и тоннель переходят в свойства новой линии.
  function carriedProps(road) {
    const out = { bridge: road.level === 1, tunnel: road.level === -1 };
    if (road.name) { out.name = road.name; }
    if (road.measured && road.lanes) { out.lanes = road.lanes; }
    return out;
  }

  function startReshape(road) {
    const points = road.points.map(function (p) { return [p[0], p[1]]; });
    drawing = { points: points, cls: road.cls, replace: true, lanes: road.lanes, oneWay: road.oneWay,
                name: road.name, level: road.level, measured: road.measured,
                joined: {}, joins: points.map(function () { return []; }) };
    chosenVertex = -1;
    renderDrawing();
    roadsAround(boxAround(points, 0.0002)).then(function (roads) {
      if (!drawing || drawing.points !== points) { return; }
      drawing.joins = points.map(function (p) { return heldAt(p, road.points, roads); });
      renderDrawing();
    });
    openCard(road.name || className(road.cls), className(road.cls) + ' · ' + road.lanes + ' полос · ' +
             road.width + ' м' + (road.oneWay ? ' · одностороннее' : ''));
    const back = button('← К карточке дороги', 'ghost', function () {
      cancelDrawing(true);
      openRoadCard(road, null, middleOf(road.points));
    });
    els.card.appendChild(back);
    els.card.appendChild(node('div', 'Тяните вершины на карте, середину отрезка — чтобы добавить; '
                              + 'Enter — применить форму. Соседние улицы на общих узлах поедут вместе.', 'muted'));
    const title = field('Название', 'text', road.name || '');
    els.card.appendChild(title.label);
    const why = picker('Если убрать — почему', REMOVE_WHYS.map(function (t) { return [t, t]; }), REMOVE_WHYS[0]);
    els.card.appendChild(why.label);
    const row = actions();
    row.appendChild(button('Применить форму', 'primary', finishDrawing));
    row.appendChild(button('Назвать', '', function () {
      const text = title.input.value.trim();
      if (!text) { hint('Введите название.'); return; }
      cancelDrawing(true);
      stage(editStep('Название · ' + text, { kind: 'name', geom: road.points[Math.floor(road.points.length / 2)],
                                             raw: road.points[0], props: { name: text }, status: ACCEPTED }, null));
      closeCard();
    }));
    row.appendChild(button('Убрать дорогу', 'danger', function () {
      cancelDrawing(true);
      stage(editStep('Убрать: ' + (road.name || className(road.cls)),
                     { kind: 'remove', geom: road.points, raw: road.points[0],
                       props: { why: why.input.value, cls: road.cls }, status: ACCEPTED }, null));
      closeCard();
    }));
    row.appendChild(button('Отмена', 'ghost', function () { cancelDrawing(true); closeCard(); }));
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
      : areaCode ? 'Обведите контур: щелчок — вершина, Enter — замкнуть, Esc — отменить.'
      : 'Щелчок — вершина, Enter — закончить, Backspace — снять последнюю, Esc — отменить.', true);
    renderDrawing();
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
                        geometry: { type: 'Polygon', coordinates: [drawing.points.concat([drawing.points[0]])] } });
      } else {
        features.push({ type: 'Feature', properties: { w: classWidth(drawing.cls, drawing.lanes) },
                        geometry: { type: 'LineString', coordinates: drawing.points } });
      }
    }
    setSource('rm-draft', features);
    drawing.points.forEach(function (point, index) {
      const held = (drawing.joins[index] || []).length;
      const marker = handle((held ? 'node' : '') + (index === chosenVertex ? ' on' : ''), point,
        held ? 'Узел · держатся ещё ' + held + ' · поедут вместе' : 'Вершина ' + (index + 1) + ' · Delete — убрать');
      marker.getElement().addEventListener('click', function () {
        chosenVertex = index;
        renderDrawing();
        hint('Вершина ' + (index + 1) + ' выбрана · Delete — убрать');
      });
      marker.on('dragend', function () {
        const at = marker.getLngLat();
        weld(index, [at.lng, at.lat]);
        renderDrawing();
      });
    });
    const count = drawing.points.length;
    const segments = drawing.area ? count : count - 1;
    for (let i = 1; i <= segments && count >= 2; i++) {
      const a = drawing.points[i - 1], b = drawing.points[i % count];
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
    if (count >= 2) {
      const marker = handle('move', centroid(drawing.points), 'Потянуть — перенести целиком');
      let from = null;
      marker.on('dragstart', function () { const p = marker.getLngLat(); from = [p.lng, p.lat]; });
      marker.on('dragend', function () {
        const to = marker.getLngLat();
        const dLon = to.lng - from[0], dLat = to.lat - from[1];
        drawing.points.forEach(function (p, index) { weld(index, [p[0] + dLon, p[1] + dLat]); });
        renderDrawing();
      });
    }
  }

  function attachEnd(ll) {
    return snapAt(ll).then(function (snap) {
      const near = (snap.candidates || [])[0];
      if (near && !snap.ambiguous && near.meters <= ATTACH_METERS) {
        lastAttach = { at: ll, to: near.point };
        hint('Конец примкнул к «' + (near.name || className(near.cls)) + '», ' + near.meters +
             ' м · Ctrl+D — не примыкать');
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
        drawing.firstAttached = point !== ll;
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

  // Инструмент не сбрасывается после одного объекта: дома и улицы рисуют подряд.
  function keepTool(cls, area) {
    drawing = { points: [], cls: cls, area: area || 0, joined: {}, joins: [] };
  }

  function finishDrawing() {
    if (!drawing) { return; }
    if (drawing.area) {
      if (drawing.points.length < 3) { hint('Для контура нужно хотя бы три вершины.'); return; }
      if (selfCrossing(drawing.points)) { hint('Контур пересекает сам себя — переставьте вершины.'); return; }
      const ring = drawing.points.slice();
      const code = drawing.area;
      const edit = drawing.areaEdit;
      cancelDrawing(true);
      if (edit) {
        const step = editStep(AREAS[code] + ' #' + edit.id + ' — новый контур',
                              Object.assign({}, edit, { geom: ring, raw: ring[0], status: ACCEPTED }), edit);
        step.hides = edit.id;
        stage(step);
        return;
      }
      keepTool(6, code);
      const size = ringArea(ring);
      const warnings = [];
      if (code === JUNCTION_AREA && size > 12000) {
        warnings.push('Контур перекрёстка ' + Math.round(size) + ' м² — это больше квартала. Обведите только асфальт узла.');
      }
      if (code === JUNCTION_AREA && size < 60) { warnings.push('Контур перекрёстка меньше 60 м² — так мал узел не бывает.'); }
      if (code === HOUSE_AREA && size > 20000) { warnings.push('Дом больше 2 га — похоже, обведён квартал.'); }
      stageChecked(editStep(AREAS[code], { kind: 'area', geom: ring, raw: ring[0], props: { area: code },
                                           status: ACCEPTED }, null), warnings);
      return;
    }
    if (drawing.points.length < 2) { hint('Нужно хотя бы две вершины.'); return; }
    const was = drawing;
    const last = drawing.points[drawing.points.length - 1];
    attachEnd(last).then(function (point) {
      const points = was.points.slice(0, -1).concat([point]);
      const cls = was.cls;
      cancelDrawing(true);
      const meters = drawnMeters(points);
      if (was.editId) {
        const edit = known[was.editId];
        const step = editStep('Своя дорога #' + edit.id + ' — новая форма',
                              Object.assign({}, edit, { geom: points, raw: points[0], status: ACCEPTED }), edit);
        step.hides = edit.id;
        stage(step);
        return;
      }
      const props = { cls: cls, oneway: !!(was.replace && was.oneWay), bridge: false,
                      why: was.replace ? 'OSM неверен' : 'нет в OSM' };
      if (was.replace) { props.replace = true; Object.assign(props, carriedProps(was)); }
      const steps = [editStep('Своя дорога · ' + className(cls).toLowerCase() + ', ' + meters + ' м',
                              { kind: 'geometry', geom: points, raw: points[0], props: props, status: ACCEPTED }, null)];
      Object.keys(was.joined || {}).forEach(function (key) {
        const road = was.joined[key];
        steps.push(editStep('Сосед по узлу', { kind: 'geometry', geom: road.points, raw: road.points[0],
                                               props: Object.assign({ cls: road.cls, oneway: !!road.oneWay, bridge: false,
                                                        why: 'OSM неверен', replace: true }, carriedProps(road)),
                                               status: ACCEPTED }, null));
      });
      if (!was.replace) { keepTool(cls, 0); }
      const warnings = [];
      if (!was.replace && !was.firstAttached && point === last) {
        warnings.push('Ни один конец не примыкает к другой дороге — маршрут по ней не пройдёт. '
                      + 'Начинайте и заканчивайте линию на существующей улице.');
      }
      if (meters < 15) { warnings.push('Дорога короче 15 м — сборка её отбросит.'); }
      closeCard();
      stageChecked(steps.length > 1 ? chain((was.replace ? 'Форма улицы' : 'Своя дорога') + ' · ' + meters +
                                            ' м, с узлами: ' + (steps.length - 1), steps) : steps[0], warnings);
    });
  }

  function showOwnRoadCard(edit) {
    const props = edit.props || {};
    const cls = props.cls || 6;
    openCard('Своя дорога · #' + edit.id, className(cls) + ' · ' + stateOf(edit).what + ' · ' + drawnMeters(edit.geom) + ' м');
    addPipeline(edit);
    const klass = picker('Класс', CLASSES.map(function (c) { return [c.code, c.name]; }), cls);
    els.card.appendChild(klass.label);
    const lanes = field('Полос всего, обе стороны (пусто — по классу)', 'number', props.lanes || '');
    els.card.appendChild(lanes.label);
    const oneway = check('Одностороннее', props.oneway);
    const bridge = check('Мост', props.bridge);
    els.card.appendChild(oneway.label);
    els.card.appendChild(bridge.label);
    const why = picker('Почему дорога своя', WHYS.map(function (t) { return [t, t]; }), props.why || 'нет в OSM');
    els.card.appendChild(why.label);
    const row = actions();
    row.appendChild(button('Готово', 'primary', function () {
      const count = parseInt(lanes.input.value, 10);
      const next = { cls: parseInt(klass.input.value, 10), oneway: oneway.input.checked,
                     bridge: bridge.input.checked, why: why.input.value };
      if (props.replace) { next.replace = true; }
      if (count >= 1 && count <= 15) { next.lanes = count; }
      const step = editStep('Своя дорога #' + edit.id + ' · ' + className(next.cls).toLowerCase(),
                            Object.assign({}, edit, { props: next, status: ACCEPTED }), edit);
      step.hides = edit.id;
      stage(step);
      closeCard();
    }));
    row.appendChild(button('Править вершины', '', function () {
      closeCard();
      drawing = { points: edit.geom.map(function (p) { return [p[0], p[1]]; }), cls: cls, lanes: props.lanes,
                  editId: edit.id, joined: {}, joins: edit.geom.map(function () { return []; }) };
      renderDrawing();
      hint('Тяните вершины, Enter — применить.', true);
    }));
    row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(edit)); closeCard(); }));
    row.appendChild(button('Отмена', 'ghost', closeCard));
    const give = node('a', 'Файл для JOSM (отдать в OSM)');
    give.href = base + '/api/edit/' + edit.id + '/osm';
    give.style.display = 'block';
    give.style.marginTop = '12px';
    els.card.appendChild(give);
  }

  function showAreaCard(edit) {
    const props = edit.props || {};
    openCard((AREAS[props.area] || 'Местность') + ' · #' + edit.id, stateOf(edit).what +
             (props.street ? ' · ' + props.street + ', ' + props.house : ''));
    addPipeline(edit);
    let street = null, house = null;
    if (props.area === HOUSE_AREA) {
      street = field('Улица', 'text', props.street || '');
      house = field('Номер дома', 'text', props.house || '');
      els.card.appendChild(street.label);
      els.card.appendChild(house.label);
    }
    const row = actions();
    if (street) {
      row.appendChild(button('Применить адрес', 'primary', function () {
        const name = street.input.value.trim(), number = house.input.value.trim();
        if (!name || !number) { hint('Нужны и улица, и номер.'); return; }
        const step = editStep('Адрес · ' + name + ', ' + number, Object.assign({}, edit, {
          props: Object.assign({}, props, { street: name, house: number }), status: ACCEPTED }), edit);
        step.hides = edit.id;
        stage(step);
        closeCard();
      }));
    }
    row.appendChild(button('Править контур', '', function () {
      closeCard();
      drawing = { points: edit.geom.map(function (p) { return [p[0], p[1]]; }), cls: 6, area: props.area || 2,
                  joined: {}, joins: edit.geom.map(function () { return []; }), areaEdit: edit };
      renderDrawing();
      hint('Тяните вершины, Enter — применить.', true);
    }));
    row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(edit)); closeCard(); }));
    row.appendChild(button('Отмена', 'ghost', closeCard));
  }

  function showInfoCard(edit) {
    const props = edit.props || {};
    let detail = stateOf(edit).what;
    if (edit.kind === 'name') { detail = '«' + (props.name || '') + '» · ' + detail; }
    if (edit.kind === 'remove') { detail = (props.why || '') + ' · ' + detail; }
    if (edit.kind === 'lock') { detail = 'радиус ' + (props.radius || 120) + ' м · ' + detail; }
    openCard(editLabel(edit) + ' · #' + edit.id, detail + (edit.author ? ' · ' + edit.author : ''));
    addPipeline(edit);
    const row = actions();
    row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(edit)); closeCard(); }));
    row.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  function select(id) {
    const edit = known[id];
    if (!edit) {
      get('/api/edits?id=' + id).then(function (data) {
        const found = (data.edits || [])[0];
        if (!found) { hint('Правки #' + id + ' нет.'); return; }
        known[found.id] = found;
        select(found.id);
      });
      return;
    }
    cancelDrawing(true);
    closeCard();
    current = { id: edit.id, version: edit.version, kind: edit.kind, geom: edit.geom, raw: edit.raw,
                anchor: edit.anchor, fingerprint: edit.fingerprint, props: edit.props || {}, note: edit.note || '' };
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
    if (edit.kind === 'geometry') { showOwnRoadCard(edit); return; }
    if (edit.kind === 'address') {
      const at = pointOf(edit.geom);
      get('/api/address/near?lat=' + at[1].toFixed(6) + '&lon=' + at[0].toFixed(6)).then(function (near) {
        if (!current || current.id !== edit.id) { return; }
        showAddressCard({ spot: at, raw: edit.raw, near: near || {}, edit: edit });
      });
      return;
    }
    if (edit.kind === 'venue') { showVenueCard({ at: pointOf(edit.geom), edit: edit }); return; }
    if (edit.kind === 'maxspeed') { placeLimit(edit.raw || edit.geom, edit); return; }
    if (edit.kind === 'area') { showAreaCard(edit); return; }
    if (edit.kind === 'point' || edit.kind === 'point_hide') { showOwnPoint(edit); return; }
    if (edit.kind === 'lane_layout' || edit.kind === 'road_attrs') {
      openRoadCardAt(middleOf(edit.geom), edit.kind === 'lane_layout' ? 'lanes' : 'props', edit);
      return;
    }
    if (edit.kind === 'u_turn') {
      showUTurnCard(edit.anchor, null);
      attachDragger(function (to) { place(to, current); });
      return;
    }
    if (edit.kind === 'lanes' || edit.kind === 'turn_lanes') {
      openRoadCardAt(pointOf(edit.geom), 'lanes', null);
      return;
    }
    showInfoCard(edit);
  }

  // --- Поиск --------------------------------------------------------------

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
        if (item.camera) { setTimeout(function () { showCamera(item.camera); }, 300); }
      }));
    });
  }

  function search(text) {
    const query = (text || '').trim();
    if (!query) { return; }
    if (/^#\d{1,7}$/.test(query)) {
      const id = query.slice(1);
      // Номер камеры ищем среди всех: вблизи в памяти только кадр.
      const everyCamera = camBox === null ? Promise.resolve(camerasAll)
        : get('/api/cameras').then(function (all) { return (all && all.cameras) || []; });
      Promise.all([get('/api/edits?id=' + id), everyCamera]).then(function (both) {
        const data = both[0] || {};
        const edit = (data.edits || [])[0];
        const items = [];
        if (edit) {
          known[edit.id] = edit;
          items.push({ title: 'Правка #' + edit.id + ' · ' + editLabel(edit),
                       center: (edit.draw && edit.draw.point) || pointOf(edit.geom), zoom: 19, select: edit.id });
        }
        const cam = both[1].filter(function (c) { return String(c[0]) === id; })[0];
        if (cam) { items.push({ title: 'Камера #' + cam[0], center: [cam[2], cam[1]], zoom: 18, camera: cam[0] }); }
        if (!items.length) { hint('Ни правки, ни камеры #' + id + '.'); return; }
        showFound(items);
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
    const c = map.getCenter();
    function places(data) {
      const out = ((data && data.places) || []).map(function (place) {
        return { title: place.title + (place.own ? ' · ваша правка' : ''), center: [place.lon, place.lat], zoom: 18 };
      });
      ((data && data.venues) || []).forEach(function (v) {
        out.push({ title: v.title + ' · ' + (v.kindName || 'место') + (v.by === 'old' ? ' (бывш.)' : v.by === 'alt' ? ' (другое название)' : '') +
                          (v.own ? ' · ваша правка' : ''), center: [v.lon, v.lat], zoom: 19 });
      });
      return out;
    }
    Promise.all([
      get('/api/address?q=' + encodeURIComponent(query) + '&lat=' + c.lat.toFixed(5) + '&lon=' + c.lng.toFixed(5)),
      get('/api/search?q=' + encodeURIComponent(query)),
    ]).then(function (both) {
      const items = places(both[0]);
      ((both[1] && both[1].found) || []).slice(0, 3).forEach(function (cam) {
        const at = camerasAll.filter(function (row) { return row[0] === cam.id; })[0];
        if (at) { items.push({ title: 'Камера #' + cam.id + ' · ' + cam.title, center: [at[2], at[1]], zoom: 18, camera: cam.id }); }
      });
      if (items.length) { showFound(items); return; }
      const b = frameBox(0);
      get('/api/geocode?q=' + encodeURIComponent(query) + '&' + boxQuery(b).slice(1)).then(function (data) {
        const more = data && !data.error ? places(data) : [];
        if (!more.length) { hint('Ничего не нашлось.'); return; }
        showFound(more);
      });
    });
  }

  // --- Щелчок по карте ----------------------------------------------------

  function featureAt(point, layers, pad) {
    const present = layers.filter(function (id) { return map.getLayer(id); });
    if (!present.length) { return null; }
    const r = pad || 7;
    return map.queryRenderedFeatures([[point.x - r, point.y - r], [point.x + r, point.y + r]],
                                     { layers: present })[0] || null;
  }

  function basePointAt(point) {
    const feature = featureAt(point, Object.keys(BASE_POINT_LAYERS), 9);
    if (!feature) { return null; }
    const code = BASE_POINT_LAYERS[feature.layer.id](feature);
    const what = GENERATED_LAYERS[feature.layer.id] || null;
    const g = feature.geometry;
    let at = null;
    if (g.type === 'Point') { at = g.coordinates; }
    else if (g.type === 'LineString') { at = g.coordinates[Math.floor(g.coordinates.length / 2)]; }
    else if (g.type === 'Polygon') { at = centroid(g.coordinates[0]); }
    else if (g.type === 'MultiLineString') { at = g.coordinates[0][0]; }
    if (!at) { return null; }
    return { code: code, at: at, what: what };
  }

  function acceptCandidate(house) {
    const ring = house.points.slice();
    stage(editStep('Дом (нейросеть)', { kind: 'area', geom: ring, raw: ring[0],
                                         props: { area: HOUSE_AREA, source: 'ml' }, status: ACCEPTED }, null));
    candidatesInFrame = candidatesInFrame.filter(function (other) { return other !== house; });
    renderCandidates();
  }

  function onMapClick(e) {
    const ll = [e.lngLat.lng, e.lngLat.lat];
    hideMenus();
    if (ctx) { hideContext(); return; }
    if (suppressClick) { suppressClick = false; return; }
    if (moving) { endMove(moving.nudge ? moving.at : ll, !!(e.originalEvent && e.originalEvent.altKey)); return; }
    if (drawing) {
      if (drawing.area === JUNCTION_AREA && !drawing.points.length && takeJunction(e.point)) { return; }
      if (!drawing.areaEdit && !drawing.editId) { addVertex(ll); }
      return;
    }
    if (pickHandler) {
      const pick = featureAt(e.point, ['rm-picks-line']);
      if (pick) { pickHandler(pick.properties.index); return; }
    }
    if (els.lyrCand && els.lyrCand.checked && tool === 'select') {
      const cand = featureAt(e.point, ['rm-cands-fill'], 1);
      if (cand && candidatesInFrame[cand.properties.index]) { acceptCandidate(candidatesInFrame[cand.properties.index]); return; }
    }
    if (tool === 'select' || tool === 'lanes') {
      const sugg = featureAt(e.point, ['rm-sugg'], 4);
      if (sugg) { showSuggestion(sugg.properties.index); return; }
    }
    if (tool === 'select') {
      // Порядок — от своего и редкого к общему: своя правка, камера, точка
      // с карты, и только потом улица.
      const mine = featureAt(e.point, ['rm-handles', 'rm-lines-body', 'rm-lines-removed', 'rm-areas-fill',
                                        'rm-locks-line']);
      if (mine && mine.properties && mine.properties.id) { select(mine.properties.id); return; }
      const add = featureAt(e.point, ['rm-adds-icon'], 9);
      if (add && add.properties.id > 0) {
        const a = addsInFrame.filter(function (x) { return x.id === add.properties.id; })[0];
        if (a) { openCameraCard(a.point, null, a); return; }
      }
      const cam = featureAt(e.point, ['rm-cams'], 9);
      if (cam) { showCamera(cam.properties.id); return; }
      const hinted = featureAt(e.point, ['rm-hints-dot'], 10);
      if (hinted && hintsInFrame[hinted.properties.index]) { runHint(hintsInFrame[hinted.properties.index]); return; }
      const spot = featureAt(e.point, ['rm-venues-dot'], 10);
      if (spot && venuesInFrame[spot.properties.index]) {
        const v = venuesInFrame[spot.properties.index];
        showVenueCard({ at: [v.lon, v.lat], venue: v });
        return;
      }
      const basePoint = basePointAt(e.point);
      if (basePoint) { showBasePoint(basePoint.code, basePoint.at, basePoint.what); return; }
      if (current) { closeCard(); return; }
      place(ll, null);
      return;
    }
    if (tool === 'box') { return; }
    if (tool === 'maxspeed') { placeLimit(ll, null); return; }
    if (tool === 'address') { placeAddress(ll, e.point); return; }
    if (tool === 'venue') {
      const there = featureAt(e.point, ['rm-venues-dot'], 10);
      if (there && venuesInFrame[there.properties.index]) {
        const v = venuesInFrame[there.properties.index];
        showVenueCard({ at: [v.lon, v.lat], venue: v });
      } else { placeVenue(ll); }
      return;
    }
    if (tool.indexOf('mark:') === 0) { placeMark(ll, tool.slice(5)); return; }
    if (tool === 'camera') { placeCamera(ll); return; }
    if (tool === 'lock') { markArea(ll); return; }
    if (tool.indexOf('point:') === 0) { placePoint(ll, parseInt(tool.slice(6), 10)); return; }
    if (ROUTE[tool]) { placeRoute(ll); return; }
    place(ll, null);
  }

  // --- Перенос мышью ------------------------------------------------------
  //
  // Двумя способами, и оба видно: зажать значок и тянуть (отпустить —
  // поставить) или «Сдвинуть» в карточке/меню и щёлкнуть, куда. Пока идёт
  // перенос, от старого места к курсору тянется пунктир, рядом с курсором —
  // сколько метров и что сделать дальше. Esc — отмена.

  let moving = null;     // { spec, drag }
  let pressed = null;    // зажали значок, ещё не тянули
  let moveTag = null;

  function moveTarget(point) {
    // Камера в открытой карточке (новая или правящаяся новая) — тянется за значок.
    const drafted = camDraft && !camDraft.base ? featureAt(point, ['rm-adds-icon'], 10) : null;
    if (drafted && drafted.properties.id === -1) {
      return { what: 'новую камеру', from: camDraft.point.slice(), origin: camDraft.point.slice(), limit: 0,
               icon: 'rm-pt-cam-' + camDraft.type,
               drop: function (to) {
                 camDraft.point = to;
                 snapAt(to).then(function (snap) {
                   const road = (snap.candidates || [])[0];
                   if (road && road.anchor && camDraft) {
                     const axis = Math.round(road.anchor.bearing) % 360;
                     if (camDraft.dir !== null) {
                       const diff = Math.abs(((camDraft.dir - axis + 540) % 360) - 180);
                       camDraft.dir = diff <= 90 ? axis : (axis + 180) % 360;
                       camDraft.bearing = camDraft.dir;
                     } else {
                       camDraft.bearing = axis;
                     }
                     camDraft.axis = axis;
                   }
                   renderAdds();
                   if (camDraft && camDraft.onTurn) { camDraft.onTurn(); }
                 });
                 renderAdds();
               } };
    }
    const mine = featureAt(point, ['rm-icons', 'rm-handles'], 9);
    if (mine && mine.properties && known[mine.properties.id] && known[mine.properties.id].kind === 'point') {
      return ownPointMove(known[mine.properties.id]);
    }
    const cam = featureAt(point, ['rm-cams'], 9);
    if (cam) {
      const id = cam.properties.id;
      const row = camerasAll.filter(function (r) { return r[0] === id; })[0];
      const at = cam.geometry.coordinates;
      return { what: 'камеру #' + id, from: at, origin: row ? [row[2], row[1]] : at, limit: CAMERA_MAX_MOVE,
               camera: id, icon: 'rm-pt-cam-p' };
    }
    const base = basePointAt(point);
    if (base) { return basePointMove(base.code, base.at); }
    return null;
  }

  function beginMove(spec, drag) {
    hideContext();
    moving = { spec: spec, drag: drag };
    map.keyboard.disable();
    map.getCanvas().style.cursor = drag ? 'grabbing' : 'crosshair';
    if (!moveTag) {
      moveTag = node('div', '', 'movetag');
      document.getElementById('map').appendChild(moveTag);
    }
    moveTag.hidden = false;
    moveTag.textContent = drag ? 'Тяните · отпустите — поставить' : 'Щёлкните, куда перенести ' + spec.what + ' · Esc — отмена';
    const p = map.project(spec.from);
    moveTag.style.left = (p.x + 16) + 'px';
    moveTag.style.top = (p.y + 12) + 'px';
    hint(drag ? 'Переносите ' + spec.what + '. Отпустите — встанет сюда и прилипнет к дороге (с Alt — ровно сюда). Esc — отмена.'
              : 'Щёлкните, куда перенести ' + spec.what + ', или двигайте стрелками по 1 м (Shift — 5 м), Enter — поставить. Esc — отмена.', true);
  }

  let trackFrame = 0, trackEvent = null;
  function trackMove(e) {
    trackEvent = e;
    if (!trackFrame) { trackFrame = window.requestAnimationFrame(function () { trackFrame = 0; drawMove(trackEvent); }); }
  }

  function drawMove(e) {
    if (!moving || !e) { return; }
    const to = [e.lngLat.lng, e.lngLat.lat];
    const spec = moving.spec;
    const far = Math.round(metersApart(spec.origin, to));
    const tooFar = spec.limit && far > spec.limit;
    if (spec.icon) {
      setSource('rm-ghost', [{ type: 'Feature', properties: { icon: spec.icon }, geometry: { type: 'Point', coordinates: to } }]);
    }
    setSource('rm-move', [
      { type: 'Feature', properties: { bad: tooFar ? 1 : 0 }, geometry: { type: 'LineString', coordinates: [spec.from, to] } },
      { type: 'Feature', properties: { bad: tooFar ? 1 : 0, end: 1 }, geometry: { type: 'Point', coordinates: to } },
      { type: 'Feature', properties: { start: 1 }, geometry: { type: 'Point', coordinates: spec.from } },
    ]);
    moveTag.textContent = far + ' м' + (tooFar ? ' — дальше ' + spec.limit + ' м нельзя' : '') + ' · ' +
      (moving.nudge ? 'стрелки — по 1 м · Enter — поставить' : moving.drag ? 'отпустите — поставить' : 'щёлкните — поставить') +
      ' · Alt — без прилипания · Esc — отмена';
    moveTag.classList.toggle('bad', !!tooFar);
    moveTag.style.left = (e.point.x + 16) + 'px';
    moveTag.style.top = (e.point.y + 12) + 'px';
  }

  function endMove(to, free) {
    const spec = moving.spec;
    stopMove();
    if (metersApart(spec.from, to) < 0.5) { hint('Осталось на месте.'); return; }
    if (spec.limit && metersApart(spec.origin, to) > spec.limit) {
      refuse(spec.from, 'Дальше ' + spec.limit + ' м от места в базе телефоны перенос не примут — осталось на месте.');
      return;
    }
    if (spec.camera) {
      get('/api/camera/' + spec.camera).then(function (cam) {
        if (cam && cam.id) { cameraMove(cam).drop(to, free); }
      });
      return;
    }
    spec.drop(to, free);
  }

  // Отказ виден на карте: красное кольцо там, куда объект вернулся.
  function refuse(at, text) {
    setSource('rm-move', [{ type: 'Feature', properties: { bad: 1, end: 1 }, geometry: { type: 'Point', coordinates: at } }]);
    hint(text);
    cursorNote(text, true);
    setTimeout(function () { if (!moving) { setSource('rm-move', []); } }, 1600);
  }

  // Короткая подпись у курсора: ошибка или подтверждение там, куда смотрят.
  let lastMouse = null;
  let noteTimer = 0;
  function cursorNote(text, bad) {
    if (!lastMouse) { return; }
    if (!moveTag) {
      moveTag = node('div', '', 'movetag');
      document.getElementById('map').appendChild(moveTag);
    }
    moveTag.hidden = false;
    moveTag.textContent = text;
    moveTag.classList.toggle('bad', !!bad);
    moveTag.style.left = (lastMouse.x + 16) + 'px';
    moveTag.style.top = (lastMouse.y + 12) + 'px';
    clearTimeout(noteTimer);
    noteTimer = setTimeout(function () { if (!moving) { moveTag.hidden = true; } }, 2600);
  }

  // Точная подвижка стрелками: 1 м за нажатие, с Shift — 5 м. Enter — поставить.
  function nudge(dx, dy) {
    if (moving && !moving.drag && !moving.nudge) {
      moving.nudge = true;
      moving.at = moving.spec.from.slice();
    }
    if (!moving && !movable) { return false; }
    if (!moving) {
      moving = { spec: movable, drag: false, nudge: true, at: movable.from.slice() };
      map.keyboard.disable();
      if (!moveTag) {
        moveTag = node('div', '', 'movetag');
        document.getElementById('map').appendChild(moveTag);
      }
    }
    const k = Math.cos(moving.at[1] * Math.PI / 180);
    moving.at = [moving.at[0] + dx / (111320 * k), moving.at[1] + dy / 111320];
    const p = map.project(moving.at);
    trackMove({ lngLat: { lng: moving.at[0], lat: moving.at[1] }, point: p });
    return true;
  }

  let movable = null;   // что можно двигать стрелками — выбранный объект

  // Пока выбран объект, стрелки двигают его, а не карту.
  function setMovable(spec) {
    movable = spec;
    if (!map) { return; }
    if (spec) { map.keyboard.disable(); } else if (!moving) { map.keyboard.enable(); }
  }

  function stopMove() {
    moving = null;
    pressed = null;
    setSource('rm-move', []);
    if (moveTag) { moveTag.hidden = true; }
    map.getCanvas().style.cursor = '';
    map.dragPan.enable();
    setSource('rm-ghost', []);
    if (!movable) { map.keyboard.enable(); }
  }

  function pressDown(e) {
    const original = e.originalEvent;
    if (moving || drawing || (tool !== 'select' && !(tool === 'camera' && camDraft)) ||
        (original && (original.button !== 0 || original.shiftKey))) { return; }
    const spec = moveTarget(e.point);
    if (!spec) { return; }
    pressed = { spec: spec, at: e.point };
    map.dragPan.disable();
  }

  // Подпись при наведении: что это за точка и что с ней можно сделать.
  // Считается не чаще кадра и только когда кнопки мыши отпущены.
  let hoverFrame = 0, hoverEvent = null, hoverTag = null;
  function hoverInfo() {
    hoverFrame = 0;
    const e = hoverEvent;
    if (!e || moving || drawing || tool !== 'select' || ctx) { showHover(null); return; }
    const mine = featureAt(e.point, ['rm-icons', 'rm-handles'], 8);
    const edit = mine && mine.properties && known[mine.properties.id];
    if (edit) {
      showHover(e.point, editLabel(edit) + ' · ваша правка · ' + stageWord(edit),
                edit.kind === 'point' ? 'тяните — сдвинуть · правая кнопка — ещё' : 'щелчок — открыть · правая кнопка — ещё');
      return;
    }
    const add = featureAt(e.point, ['rm-adds-icon'], 9);
    if (add && add.properties.id > 0) {
      const a = addsInFrame.filter(function (x) { return x.id === add.properties.id; })[0] || {};
      const kind = (NEW_TYPES.filter(function (t) { return t[0] === a.type; })[0] || [0, 'Камера'])[1];
      showHover(e.point, 'Новая камера · ' + kind + ' · ' + (a.dir === null || a.dir === undefined ? 'в обе стороны' : 'в одну сторону'),
                (ADD_STATUS[a.status] || ADD_STATUS.added)[1] + ' · щелчок — изменить');
      return;
    }
    const mark = featureAt(e.point, ['rm-live-icon'], 9);
    if (mark && mark.properties.id) {
      const m = marksInFrame.filter(function (x) { return x.id === mark.properties.id; })[0] || {};
      showHover(e.point, (MARK_NAMES[m.type] || 'Метка') + ' · ' + (m.panel ? 'поставил модератор' : 'метка водителей') +
                ' · ' + (m.confirmed ? 'подтверждена' : 'не подтверждена'),
                mark.properties.left + ' · правая кнопка — снять или продлить');
      return;
    }
    const cam = featureAt(e.point, ['rm-cams'], 9);
    if (cam) {
      const row = camerasAll.filter(function (r) { return r[0] === cam.properties.id; })[0] || [];
      const stateText = row[3] > 0 ? ' · ' + (CAMERA_STATE[row[3]] || CAMERA_STATE[0])[0] : ' · из базы';
      showHover(e.point, (CAMERA_KIND[cam.properties.kind] || 'Камера') + ' #' + cam.properties.id + stateText,
                (row[5] !== null && row[5] !== undefined ? sideWords(row[5]) + ' ' : 'Сторона неизвестна — предупреждает в обе. ') +
                'Тяните — сдвинуть · щелчок — карточка.');
      return;
    }
    const base = basePointAt(e.point);
    if (base) {
      showHover(e.point, POINTS[base.code] + ' · с карты (OSM)', 'тяните — сдвинуть · правая кнопка — скрыть или заменить');
      return;
    }
    showHover(null);
  }
  function showHover(point, title, help) {
    if (!point) { if (hoverTag) { hoverTag.hidden = true; } return; }
    if (!hoverTag) {
      hoverTag = node('div', '', 'hovertag');
      document.getElementById('map').appendChild(hoverTag);
    }
    hoverTag.innerHTML = '';
    hoverTag.appendChild(node('b', title));
    hoverTag.appendChild(node('span', help));
    hoverTag.hidden = false;
    hoverTag.style.left = (point.x + 14) + 'px';
    hoverTag.style.top = (point.y + 14) + 'px';
  }

  function pressMove(e) {
    lastMouse = e.point;
    ghostAt(e);
    const buttons = e.originalEvent ? e.originalEvent.buttons : 0;
    hoverEvent = buttons ? null : e;
    if (!hoverFrame) { hoverFrame = window.requestAnimationFrame(hoverInfo); }
    if (pressed && !moving) {
      const dx = e.point.x - pressed.at.x, dy = e.point.y - pressed.at.y;
      if (dx * dx + dy * dy > 25) { beginMove(pressed.spec, true); }
    }
    if (moving) { trackMove(e); }
  }

  function pressUp(e) {
    if (moving && moving.drag) {
      endMove([e.lngLat.lng, e.lngLat.lat], !!(e.originalEvent && e.originalEvent.altKey));
      suppressClick = true;
      return;
    }
    if (pressed) { pressed = null; map.dragPan.enable(); }
  }

  let suppressClick = false;

  function ghostIcon() {
    if (tool.indexOf('point:') === 0) {
      const code = parseInt(tool.slice(6), 10);
      return ICON_SVG[code] ? 'rm-pt-' + code : null;
    }
    if (tool.indexOf('mark:') === 0) { return 'rm-pt-mark-' + tool.slice(5) + '-p'; }
    if (tool === 'camera') { return 'rm-pt-cam-r'; }
    return null;
  }

  function ghostAt(e) {
    const icon = !moving && !drawing ? ghostIcon() : null;
    if (icon) {
      setSource('rm-ghost', [{ type: 'Feature', properties: { icon: icon },
                               geometry: { type: 'Point', coordinates: [e.lngLat.lng, e.lngLat.lat] } }]);
    } else if (ghostShown && !moving) {
      setSource('rm-ghost', []);
    }
    ghostShown = !!icon;
  }
  let ghostShown = false;

  // --- Меню правой кнопкой --------------------------------------------------
  //
  // Всё, что можно сделать с объектом под курсором или в этом месте, —
  // одним списком, без поиска инструмента слева.

  let ctx = null;

  function hideContext() {
    if (ctx) { ctx.remove(); ctx = null; }
  }

  function ctxMenu(point, title, groups) {
    hideContext();
    ctx = node('div', '', 'ctx');
    if (title) { ctx.appendChild(node('div', title, 'ttl')); }
    groups.forEach(function (items, index) {
      if (!items.length) { return; }
      if (index && ctx.childNodes.length > (title ? 1 : 0)) { ctx.appendChild(node('div', '', 'sep')); }
      items.forEach(function (item) {
        if (item.head) { ctx.appendChild(node('div', item.head, 'ttl')); return; }
        const b = button(item.text, item.cls || '', function (ev) {
          ev.stopPropagation();
          hideContext();
          item.run();
        });
        if (item.key) { b.appendChild(node('span', item.key, 'k')); }
        ctx.appendChild(b);
      });
    });
    const holder = document.getElementById('map');
    holder.appendChild(ctx);
    const w = holder.clientWidth, h = holder.clientHeight;
    ctx.style.left = Math.min(point.x, w - ctx.offsetWidth - 8) + 'px';
    ctx.style.top = Math.max(8, Math.min(point.y, h - ctx.offsetHeight - 8)) + 'px';
  }

  function placeHere(ll) {
    return [{ head: 'Поставить сюда' },
            { text: 'Камеру (тип, сторона)…', cls: 'sub', run: function () { placeCamera(ll); } }].concat(SWAPPABLE.map(function (code) {
      return { text: POINTS[code], cls: 'sub', run: function () { placePoint(ll, code); } };
    })).concat([
      { head: 'Метка на сегодня (3 ч)' },
      { text: 'Тренога', cls: 'sub', run: function () { placeMark(ll, 'tripod'); } },
      { text: 'Передвижной радар', cls: 'sub', run: function () { placeMark(ll, 'radar'); } },
      { text: 'Пост ДПС', cls: 'sub', run: function () { placeMark(ll, 'post'); } },
      { head: 'Ещё' },
      { text: 'Ограничение скорости', cls: 'sub', run: function () { placeLimit(ll, null); } },
      { text: 'Полосы и стрелки', cls: 'sub', run: function () { place(ll, null); } },
    ]);
  }

  function onContext(e) {
    e.preventDefault();
    if (moving) { stopMove(); hint('Перенос отменён.'); return; }
    if (drawing) { return; }
    const ll = [e.lngLat.lng, e.lngLat.lat];
    const where = [{ text: 'Скопировать координаты', run: function () {
      const text = ll[1].toFixed(6) + ', ' + ll[0].toFixed(6);
      if (navigator.clipboard) { navigator.clipboard.writeText(text); }
      hint('Скопировано: ' + text);
    } }];
    const mine = featureAt(e.point, ['rm-icons', 'rm-handles', 'rm-lines-body', 'rm-lines-removed', 'rm-areas-fill'], 7);
    const edit = mine && mine.properties && known[mine.properties.id];
    if (edit) {
      const acts = [{ text: 'Открыть', run: function () { select(edit.id); } }];
      if (edit.kind === 'point') {
        acts.push({ text: 'Сдвинуть', key: 'или тяните', run: function () { beginMove(ownPointMove(edit), false); } });
      }
      acts.push(edit.kind === 'point_hide'
        ? { text: 'Вернуть точку на карту', run: function () { stage(withdrawStep(edit)); } }
        : { text: edit.status === 3 ? 'Правка отменена' : 'Отменить правку', cls: 'danger',
            run: function () { if (edit.status !== 3) { stage(withdrawStep(edit)); } } });
      const swaps = edit.kind === 'point' ? [{ head: 'Сменить на' }].concat(SWAPPABLE
        .filter(function (c) { return c !== (edit.props || {}).point; })
        .map(function (c) { return { text: POINTS[c], cls: 'sub', run: function () { swapOwnPoint(edit, c); } }; })) : [];
      ctxMenu(e.point, editLabel(edit) + ' · #' + edit.id + ' · ' + stageWord(edit),
              [acts, swaps, where]);
      return;
    }
    const mark = featureAt(e.point, ['rm-live-icon'], 9);
    if (mark && mark.properties.id) {
      const mid = mark.properties.id;
      ctxMenu(e.point, (MARK_NAMES[mark.properties.mtype] || 'Метка') + ' · ' + mark.properties.left, [[
        { text: 'Подтвердить и продлить на 3 ч', run: function () { markAction(mid, 'extend', 'Продлена на 3 ч.'); } },
        { text: 'Снять с карты', cls: 'danger', run: function () { markAction(mid, 'kill', 'Метка снята — у водителей пропадёт за 1–2 мин.'); } },
      ], where]);
      return;
    }
    const cam = featureAt(e.point, ['rm-cams'], 9);
    if (cam) {
      const id = cam.properties.id;
      const at = cam.geometry.coordinates;
      ctxMenu(e.point, (CAMERA_KIND[cam.properties.kind] || 'Камера') + ' #' + id, [[
        { text: 'Открыть карточку', run: function () { showCamera(id); } },
        { text: 'Сдвинуть', key: 'или тяните', run: function () {
          get('/api/camera/' + id).then(function (data) { if (data && data.id) { beginMove(cameraMove(data), false); } });
        } },
        { text: 'Скрыть у водителей', cls: 'danger', run: function () { hideCamera(id, at); } },
      ], where]);
      return;
    }
    const base = basePointAt(e.point);
    if (base) {
      ctxMenu(e.point, (base.what ? GENERATED_NAMES[base.what] + ' · нарисовано сборкой' : POINTS[base.code] + ' · с карты'), [[
        { text: 'Сдвинуть', key: 'или тяните', run: function () { beginMove(basePointMove(base.code, base.at, base.what), false); } },
        { text: 'Скрыть', cls: 'danger', run: function () { stage(hideStep(base.code, base.at, undefined, base.what)); } },
      ], [{ head: 'Заменить на' }].concat(SWAPPABLE.filter(function (c) { return c !== base.code; }).map(function (c) {
        return { text: POINTS[c], cls: 'sub', run: function () { swapBasePoint(base.code, base.at, c, base.what); } };
      })), where]);
      return;
    }
    const contour = contourAt(e.point);
    if (contour) {
      ctxMenu(e.point, contour === 'island' ? 'Островок · из OSM' : 'Дом · из OSM', [[
        { text: 'Скрыть', cls: 'danger',
          run: function () { stage(areaHideStep(contour, ll)); } },
      ], where]);
      return;
    }
    ctxMenu(e.point, 'Здесь', [placeHere(ll), where]);
  }

  // --- Выделение рамкой и действия пачкой ----------------------------------
  //
  // Квартал, где OSM ошибся целиком, правят не по одной точке: рамкой
  // выделяют всё сразу и решают по видам — «скрыть все светофоры здесь»,
  // «снять свои правки», «принять подсказки полос».

  let boxStart = null;
  let boxElement = null;

  function boxDown(e) {
    const original = e.originalEvent;
    if (!(tool === 'box' || (original && original.shiftKey)) || drawing) { return; }
    e.preventDefault();
    map.dragPan.disable();
    boxStart = e.point;
    boxElement = node('div', '', 'boxsel');
    map.getCanvasContainer().appendChild(boxElement);
  }

  function boxMove(e) {
    if (!boxStart) { return; }
    const a = boxStart, b = e.point;
    boxElement.style.left = Math.min(a.x, b.x) + 'px';
    boxElement.style.top = Math.min(a.y, b.y) + 'px';
    boxElement.style.width = Math.abs(a.x - b.x) + 'px';
    boxElement.style.height = Math.abs(a.y - b.y) + 'px';
  }

  function boxUp(e) {
    if (!boxStart) { return; }
    const a = boxStart, b = e.point;
    boxStart = null;
    map.dragPan.enable();
    if (boxElement) { boxElement.remove(); boxElement = null; }
    if (Math.abs(a.x - b.x) < 6 || Math.abs(a.y - b.y) < 6) { return; }
    selectBox([[Math.min(a.x, b.x), Math.min(a.y, b.y)], [Math.max(a.x, b.x), Math.max(a.y, b.y)]]);
  }

  function selectBox(box) {
    const layers = function (ids) { return ids.filter(function (id) { return map.getLayer(id); }); };
    const mine = {}, cams = {}, base = {}, sugg = {};
    map.queryRenderedFeatures(box, { layers: layers(['rm-handles']) }).forEach(function (f) {
      if (f.properties.id && known[f.properties.id] && known[f.properties.id].status !== 3) {
        mine[f.properties.id] = known[f.properties.id];
      }
    });
    map.queryRenderedFeatures(box, { layers: layers(['rm-cams']) }).forEach(function (f) {
      cams[f.properties.id] = true;
    });
    map.queryRenderedFeatures(box, { layers: layers(['rm-sugg']) }).forEach(function (f) {
      sugg[f.properties.index] = true;
    });
    map.queryRenderedFeatures(box, { layers: layers(Object.keys(BASE_POINT_LAYERS)) }).forEach(function (f) {
      const code = BASE_POINT_LAYERS[f.layer.id](f);
      const g = f.geometry;
      const at = g.type === 'Point' ? g.coordinates
        : g.type === 'Polygon' ? centroid(g.coordinates[0])
        : g.type === 'LineString' ? g.coordinates[Math.floor(g.coordinates.length / 2)] : null;
      if (!at) { return; }
      // Одна точка рисуется несколькими слоями и кусками по тайлам — сводим
      // по виду и месту с шагом ~10 м.
      const key = code + ':' + at[0].toFixed(4) + ',' + at[1].toFixed(4);
      if (!base[key]) { base[key] = { code: code, at: at }; }
    });
    const ll = [map.unproject(box[0]), map.unproject(box[1])];
    setSource('rm-sel', [{ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: [
      [ll[0].lng, ll[0].lat], [ll[1].lng, ll[0].lat], [ll[1].lng, ll[1].lat], [ll[0].lng, ll[1].lat],
      [ll[0].lng, ll[0].lat]] } }]);
    showSelection(mine, cams, base, sugg);
  }

  function showSelection(mine, cams, base, sugg) {
    const mineList = Object.keys(mine).map(function (id) { return mine[id]; });
    const camList = Object.keys(cams).map(Number);
    const suggList = Object.keys(sugg).map(function (i) { return suggestions[i]; }).filter(Boolean);
    const byCode = {};
    Object.keys(base).forEach(function (key) {
      const item = base[key];
      (byCode[item.code] = byCode[item.code] || []).push(item);
    });
    const total = mineList.length + camList.length + suggList.length +
      Object.keys(byCode).reduce(function (n, c) { return n + byCode[c].length; }, 0);
    closeCard();
    openCard('Выделено: ' + total, total ? 'Действие применяется ко всем объектам строки и попадает в черновик одним шагом.'
                                         : 'В рамке нет объектов, с которыми можно что-то сделать.');
    function row(text, label, cls, action) {
      const line = node('div', '', 'selrow');
      line.appendChild(node('span', text));
      line.appendChild(button(label, cls, action));
      els.card.appendChild(line);
    }
    Object.keys(byCode).forEach(function (code) {
      const items = byCode[code];
      row(POINTS[code] + ' с карты: ' + items.length, 'Скрыть все', 'danger', function () {
        stage(chain('Скрыть: ' + POINTS[code] + ' · ' + items.length, items.map(function (it) {
          return hideStep(Number(code), it.at);
        })));
        closeCard();
      });
    });
    if (mineList.length) {
      row('Своих правок: ' + mineList.length, 'Отменить все', 'danger', function () {
        stage(chain('Отменить свои правки · ' + mineList.length, mineList.map(withdrawStep)));
        closeCard();
      });
    }
    if (suggList.length) {
      row('Подсказок полос: ' + suggList.length, 'Принять', 'primary', function () {
        stage(chain('Полосы по подсказкам · ' + suggList.length, suggList.map(suggestionStep)));
        suggestions = suggestions.filter(function (s) { return suggList.indexOf(s) < 0; });
        renderSuggestions();
        renderTodo();
        closeCard();
      });
    }
    if (camList.length) {
      row('Камер: ' + camList.length, 'Скрыть у водителей', 'danger', function () {
        if (!window.confirm('Скрыть камер: ' + camList.length + '? Они перестанут предупреждать водителей.')) { return; }
        stage(chain('Скрыть камеры · ' + camList.length, camList.map(function (id) {
          return { label: 'Скрыть камеру #' + id, at: null, camera: true, preview: null,
                   run: function () { return post('/api/camera/act', { id: id, action: 'hide' }); },
                   revert: function () { return post('/api/camera/act', { id: id, action: 'restore' }); } };
        })));
        closeCard();
      });
    }
    actions().appendChild(button('Закрыть', 'ghost', closeCard));
  }

  // --- Живой вид: правка сразу в настоящих тайлах ----------------------------
  //
  // Подложка — тайлы выпуска. Каждый шаг черновика, сохранение или отмена
  // помечают тайлы, которых правка касается; через полторы секунды сервер
  // собирает только их — той же сборкой, что у водителя (build_roads
  // --focus-tiles), с несохранённым черновиком, — и редактор подменяет эти
  // тайлы. Второй отрисовки в браузере нет: она разошлась бы со сборкой.
  const LIVE_ZOOM = 15;
  const LIVE_DELAY = 1500;
  const LIVE_POLL = 1200;
  // Правки, которых нет в тайлах: маршрут, лимиты, поиск.
  const LIVE_SKIP = { turn_ban: 1, no_entry: 1, oneway: 1, unbarrier: 1, maxspeed: 1,
                      address: 1, venue: 1, street_alias: 1 };
  const live = { tiles: {}, dirty: {}, job: null, timer: null, rev: 0, known: [], builtAt: {},
                 skipped: [], failed: null, done: 0, started: 0 };

  function liveTile(lon, lat) {
    const n = Math.pow(2, LIVE_ZOOM);
    const x = (lon + 180) / 360 * n;
    const r = lat * Math.PI / 180;
    const y = (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n;
    return [x, y];
  }

  function liveTileBounds(x, y) {
    const n = Math.pow(2, LIVE_ZOOM);
    const lat = function (ty) { return Math.atan(Math.sinh(Math.PI * (1 - 2 * ty / n))) * 180 / Math.PI; };
    return { west: x / n * 360 - 180, east: (x + 1) / n * 360 - 180, north: lat(y), south: lat(y + 1) };
  }

  // Тайлы геометрии; у края тайла — и соседний: дорога у шва лежит в обоих.
  function liveTilesOf(geom, out) {
    if (!Array.isArray(geom) || !geom.length) { return out; }
    const points = Array.isArray(geom[0]) ? geom : [geom];
    points.forEach(function (p) {
      if (!isFinite(p[0]) || !isFinite(p[1])) { return; }
      const t = liveTile(p[0], p[1]);
      const x = Math.floor(t[0]), y = Math.floor(t[1]);
      const fx = t[0] - x, fy = t[1] - y, edge = 0.06;
      const xs = [x].concat(fx < edge ? [x - 1] : fx > 1 - edge ? [x + 1] : []);
      const ys = [y].concat(fy < edge ? [y - 1] : fy > 1 - edge ? [y + 1] : []);
      xs.forEach(function (tx) { ys.forEach(function (ty) { out[tx + '/' + ty] = true; }); });
    });
    return out;
  }

  // Что шаг черновика меняет в тайлах: геометрии и снятые правки.
  function liveWalk(spec, sink) {
    if (!spec) { return; }
    if (spec.t === 'edit' && spec.payload && !LIVE_SKIP[spec.payload.kind]) {
      sink.drafts.push(spec.payload);
      sink.geoms.push(spec.payload.geom);
      if (spec.before) { sink.geoms.push(spec.before.geom); }
    } else if (spec.t === 'withdraw' && spec.edit && !LIVE_SKIP[spec.edit.kind]) {
      sink.hidden.push(spec.edit.id);
      sink.geoms.push(spec.edit.geom);
    } else if (spec.t === 'chain') {
      (spec.steps || []).forEach(function (inner) { liveWalk(inner, sink); });
    } else if (spec.t === 'spread' && spec.payload) {
      // Раскладку по кускам делает сервер; пробную он присылает заранее (spec.dry).
      sink.geoms.push([spec.payload.lon, spec.payload.lat]);
      ((spec.dry && spec.dry.drafts) || []).forEach(function (d) { sink.drafts.push(d); sink.geoms.push(d.geom); });
      ((spec.dry && spec.dry.hidden) || []).forEach(function (id) { sink.hidden.push(id); });
    }
  }

  function liveDrafts() {
    const sink = { drafts: [], hidden: [], geoms: [] };
    pending.forEach(function (step) { liveWalk(step.spec, sink); });
    return sink;
  }

  function liveMark(geoms) {
    const before = Object.keys(live.dirty).length;
    (geoms || []).forEach(function (geom) { liveTilesOf(geom, live.dirty); });
    if (Object.keys(live.dirty).length === before && !live.timer) { return; }
    clearTimeout(live.timer);
    live.timer = setTimeout(function () { live.timer = null; liveRun(); }, LIVE_DELAY);
    renderLive();
  }

  // Вызывается при каждом изменении черновика: шаги, которые появились или
  // ушли, помечают свои тайлы. Ушедшие при сохранении — нет: тайл уже собран
  // с ними, сохранение его не меняет.
  function liveSync(saving) {
    const now = pending.slice();
    const geoms = [];
    const touch = function (step) {
      const sink = { drafts: [], hidden: [], geoms: [] };
      liveWalk(step.spec, sink);
      sink.geoms.forEach(function (g) { geoms.push(g); });
    };
    now.forEach(function (step) { if (live.known.indexOf(step) < 0) { touch(step); } });
    if (!saving) { live.known.forEach(function (step) { if (now.indexOf(step) < 0) { touch(step); } }); }
    live.known = now;
    if (geoms.length) { liveMark(geoms); }
  }

  // Следующая пачка: тайлы в окне 3×3 вокруг первого грязного — столько
  // сервер собирает за раз.
  function liveBatch() {
    const keys = Object.keys(live.dirty);
    if (!keys.length) { return null; }
    const first = keys[0].split('/').map(Number);
    const batch = keys.filter(function (key) {
      const t = key.split('/').map(Number);
      return t[0] >= first[0] - 1 && t[0] <= first[0] + 1 && t[1] >= first[1] - 1 && t[1] <= first[1] + 1;
    });
    let south = 90, west = 180, north = -90, east = -180;
    batch.forEach(function (key) {
      const t = key.split('/').map(Number);
      const b = liveTileBounds(t[0], t[1]);
      south = Math.min(south, b.south); north = Math.max(north, b.north);
      west = Math.min(west, b.west); east = Math.max(east, b.east);
    });
    const pad = 1e-6;
    return { keys: batch, box: { south: south + pad, west: west + pad, north: north - pad, east: east - pad } };
  }

  function liveRun() {
    if (live.job || !map) { return; }
    const batch = liveBatch();
    if (!batch) { renderLive(); return; }
    batch.keys.forEach(function (key) { delete live.dirty[key]; });
    const drafts = liveDrafts();
    live.job = { keys: batch.keys, token: null, started: Date.now() };
    live.failed = null;
    live.started = Date.now();
    renderLive();
    post('/api/preview', Object.assign({ drafts: drafts.drafts, hidden: drafts.hidden }, batch.box))
      .then(function (answer) {
        if (!answer || answer.error) {
          batch.keys.forEach(function (key) { live.dirty[key] = true; });
          live.job = null;
          if (answer && answer.busy) { setTimeout(liveRun, 3000); renderLive(); return; }
          live.failed = (answer && answer.error) || 'сервер не ответил';
          renderLive();
          return;
        }
        live.job.token = answer.token;
        live.skipped = answer.skipped || [];
        livePoll();
      });
  }

  function livePoll() {
    const job = live.job;
    if (!job) { return; }
    get('/api/preview/' + job.token).then(function (state) {
      if (!state || state.aborted) { setTimeout(livePoll, LIVE_POLL); return; }
      if (state.error || state.state === 'failed') {
        live.failed = state.error || 'сборка не прошла';
        live.job = null;
        renderLive();
        return;
      }
      live.where = state.where || '';
      if (state.state !== 'ready') { renderLive(); setTimeout(livePoll, LIVE_POLL); return; }
      (state.tiles || []).forEach(function (t) { live.tiles[t[1] + '/' + t[2]] = job.token; });
      job.keys.forEach(function (key) { live.builtAt[key] = job.started; });
      // Тайл рамки без дорог: сборка его не пишет — значит, у водителя он
      // такой же, как в выпуске.
      job.keys.forEach(function (key) {
        const t = key.split('/').map(Number);
        const built = (state.tiles || []).some(function (x) { return x[1] === t[0] && x[2] === t[1]; });
        if (!built) { delete live.tiles[key]; }
      });
      live.job = null;
      live.done = Date.now();
      liveRefresh();
      renderLive();
      renderSketch();
      liveRun();
    });
  }

  // Подложка берёт тайлы рамки из сборки, остальные — из выпуска
  // (transformRequest). Новый «rev» в адресе заставляет карту перечитать тайлы.
  function liveRefresh() {
    const source = map && map.getSource('radar');
    if (!source || !source.setTiles || !radarTiles) { return; }
    live.rev += 1;
    source.setTiles(radarTiles.map(function (url) {
      return url + (url.indexOf('?') < 0 ? '?' : '&') + 'live=' + live.rev;
    }));
  }

  function liveRequest(url, type) {
    if (type !== 'Tile' || !radarTiles || !Object.keys(live.tiles).length) { return { url: url }; }
    const match = /\/(\d+)\/(\d+)\/(\d+)\.(?:mvt|pbf)(?:\?|$)/.exec(url);
    if (!match || Number(match[1]) !== LIVE_ZOOM) { return { url: url }; }
    const prefix = radarTiles[0].split('{z}')[0];
    if (url.indexOf(prefix) !== 0) { return { url: url }; }
    const token = live.tiles[match[2] + '/' + match[3]];
    if (!token) { return { url: url }; }
    return { url: window.location.origin + base + '/preview/' + token + '/' + match[1] + '/' +
                  match[2] + '/' + match[3] + '.mvt' };
  }

  function renderLive() {
    const box = els.live;
    if (!box) { return; }
    box.className = 'livestate';
    box.innerHTML = '';
    const waiting = Object.keys(live.dirty).length;
    if (live.job || (waiting && live.timer)) {
      box.classList.add('busy');
      box.appendChild(node('span', live.job ? 'Перерисовываю участок с правкой' +
                           (live.where === 'ноутбук' ? ' (быстрый сборщик)…' : '…') : 'Сейчас перерисую участок…'));
    } else if (live.failed) {
      box.classList.add('bad');
      box.appendChild(node('span', 'Участок не перерисовался: ' + live.failed + ' '));
      box.appendChild(button('Ещё раз', 'link', function () { live.failed = null; liveRun(); }));
    } else if (waiting) {
      box.classList.add('busy');
      box.appendChild(node('span', 'Жду очереди на сервере…'));
    } else if (live.done) {
      box.classList.add('ok');
      box.appendChild(node('span', 'Карта показывает правки так, как увидит водитель.'));
    } else {
      box.hidden = true;
      return;
    }
    if (live.skipped.length && !live.job) {
      box.appendChild(node('div', 'Не попало на карту: ' + live.skipped.map(function (row) {
        const step = pending[row.index];
        return (step ? step.label + ' — ' : '') + row.error;
      }).join('; '), 'muted'));
    }
    box.hidden = false;
  }

  // --- Черновой рисунок полос ----------------------------------------------------
  //
  // Пока сервер собирает участок (на VPS ~30 с), правка полос рисуется сразу:
  // лента на столько полос, разделители, осевая между встречными. Это ровно то,
  // что ввёл модератор, а не догадка сборки, и подписано как черновое. Как
  // только тайлы участка пересобраны после шага — рисунок уходит, остаётся
  // настоящая картинка.
  const LANE_SKETCH_METERS = 3.5;
  const SKETCH_GLYPH = { left: '↰', through: '↑', right: '↱', slight_left: '↖', slight_right: '↗', reverse: '↶',
                       uturn: '↶' };

  function laneGlyphs(lanes) {
    return (lanes || []).map(function (lane) {
      if (lane && lane.bus) { return 'А'; }
      const turns = String((lane && lane.turns) || '').split(/[;|]/).filter(Boolean);
      return turns.length ? turns.map(function (t) { return SKETCH_GLYPH[t] || '·'; }).join('') : '·';
    }).join(' ');
  }

  function sketchStale(step, geom) {
    const keys = Object.keys(liveTilesOf(geom, {}));
    return keys.some(function (key) { return (live.builtAt[key] || 0) < (step.stagedAt || 0); });
  }

  function renderSketch() {
    if (!map || !map.getSource('rm-sketch')) { return; }
    const features = [];
    pending.forEach(function (step) {
      [].concat(step.preview || []).forEach(function (p) {
        if (!p || p.kind !== 'lane_layout' || !Array.isArray(p.geom) || !Array.isArray(p.geom[0])) { return; }
        if (!sketchStale(step, p.geom)) { return; }
        const props = p.props || {};
        const fwd = (props.fwd || []).length, bwd = (props.bwd || []).length, n = fwd + bwd;
        if (!n) { return; }
        const line = { type: 'LineString', coordinates: p.geom };
        features.push({ type: 'Feature', properties: { what: 'ribbon', w: n * LANE_SKETCH_METERS,
                                                         off: (fwd - bwd) / 2 * LANE_SKETCH_METERS }, geometry: line });
        // Разделители слева направо: сначала встречные (bwd), потом попутные (fwd).
        for (let k = 1; k < n; k++) {
          features.push({ type: 'Feature', geometry: line,
                          properties: { what: k === bwd ? 'centre' : 'divider',
                                        // Левая кромка — на bwd полос левее оси.
                                        off: (k - bwd) * LANE_SKETCH_METERS } });
        }
        const mid = p.geom[Math.floor(p.geom.length / 2)];
        features.push({ type: 'Feature', geometry: { type: 'Point', coordinates: mid },
                        properties: { what: 'label', text: (bwd ? laneGlyphs(props.bwd) + '  |  ' : '') +
                                      laneGlyphs(props.fwd) + '\nчерновой вид · перерисовываю' } });
      });
    });
    setSource('rm-sketch', features);
  }

  // Весь видимый кусок — для «Показать» из выпуска (#…,p).
  function liveView() {
    if (!map || map.getZoom() < 14) { return; }
    const b = map.getBounds();
    liveMark([[[b.getWest(), b.getSouth()], [b.getEast(), b.getSouth()],
               [b.getEast(), b.getNorth()], [b.getWest(), b.getNorth()]]]);
  }

  // --- Инструменты и клавиши ------------------------------------------------

  function hideMenus() {
    document.querySelectorAll('.menu').forEach(function (m) { m.hidden = true; });
  }

  const TOOL_HINTS = {
    select: 'Наведите на значок — подпись скажет, что это. Значок можно тянуть мышью, щелчок — открыть, правая кнопка — все действия.',
    box: 'Потяните рамку по карте — выделится всё внутри, действия будут справа.',
    lanes: 'Щелчок по дороге — указать число полос.',
    turn_lanes: 'Щелчок по подходу к перекрёстку — направления полос.',
    u_turn: 'Щелчок по проезжей части у разрыва разделительной — есть здесь разворот или нет.',
    lock: 'Щелчок — место «Не менять автоматически»: автоматическая сборка здесь ничего не будет менять.',
    maxspeed: 'Щелчок по дороге — ограничение скорости на этом участке.',
    address: 'Щелчок по дому — улица, номер и вход. Номера домов из файлов поиска видны при приближении до домов.',
    venue: 'Щелчок по пустому месту — новое заведение; по фиолетовому значку — переименовать, сдвинуть, сменить вид, убрать.',
    camera: 'Щелчок по дороге — новая камера: выберете тип и в какую сторону она снимает.',
    'mark:tripod': 'Щелчок у дороги — тренога на сегодня: водители увидят её подтверждённой через 1–2 мин после сохранения, живёт 3 ч.',
    'mark:radar': 'Щелчок у дороги — передвижной радар на сегодня, 3 ч.',
    'mark:post': 'Щелчок у дороги — пост ДПС на сегодня, 3 ч.',
    turn_ban: 'Щелчок в центр перекрёстка — откуда и куда нельзя.',
    no_entry: 'Щелчок по улице у знака «въезд запрещён».',
    oneway: 'Щелчок по кварталу одностороннего движения.',
    unbarrier: 'Щелчок у барьера, которого на деле нет.',
  };

  function setTool(name) {
    hideMenus();
    closeCard();
    cancelDrawing(true);
    document.querySelectorAll('.ri').forEach(function (b) {
      const own = b.getAttribute('data-tool');
      const menu = b.getAttribute('data-menu');
      const inMenu = menu && document.querySelector('.menu[data-for="' + menu + '"] [data-tool="' + name + '"]');
      b.classList.toggle('on', own === name || !!inMenu);
    });
    if (name.indexOf('road:') === 0) { tool = 'geometry'; startDrawing(parseInt(name.slice(5), 10)); return; }
    if (name.indexOf('area:') === 0) { tool = 'area'; startDrawing(6, parseInt(name.slice(5), 10)); return; }
    tool = name;
    if (name.indexOf('point:') === 0) { hint('Щелчок по дороге — ' + POINTS[parseInt(name.slice(6), 10)] + '.', true); return; }
    hint(TOOL_HINTS[name] || '', true);
  }

  function setupTools() {
    document.querySelectorAll('[data-tool]').forEach(function (b) {
      b.addEventListener('click', function (e) { e.stopPropagation(); setTool(b.getAttribute('data-tool')); });
    });
    document.querySelectorAll('.ri[data-menu]').forEach(function (b) {
      b.addEventListener('click', function (e) {
        e.stopPropagation();
        const menu = document.querySelector('.menu[data-for="' + b.getAttribute('data-menu') + '"]');
        const open = menu.hidden;
        hideMenus();
        if (open) {
          menu.style.top = b.getBoundingClientRect().top + 'px';
          menu.hidden = false;
        }
      });
    });
    document.addEventListener('click', function (e) {
      if (!e.target.closest('.menu') && !e.target.closest('.ri')) { hideMenus(); }
    });
    // Страница всегда открывается в режиме выбора: забытый с прошлого раза
    // инструмент («рамка», «светофор») превращал перетаскивание значка в
    // выделение или в новую точку — и было непонятно, что произошло.
    setTool('select');
  }

  const KEYS = { v: 'select', м: 'select', k: 'camera', л: 'camera', t: 'mark:tripod', е: 'mark:tripod', a: 'point:1', ф: 'point:1', s: 'point:5', ы: 'point:5',
                 d: 'point:3', в: 'point:3', g: 'point:2', п: 'point:2', f: 'point:4', а: 'point:4',
                 b: 'point:7', и: 'point:7', q: 'road:3', й: 'road:3', w: 'road:4', ц: 'road:4',
                 e: 'road:6', у: 'road:6', r: 'road:7', к: 'road:7', h: 'area:6', р: 'area:6',
                 i: 'area:9', ш: 'area:9', j: 'area:8', о: 'area:8', z: 'lock', я: 'lock',
                 x: 'box', ч: 'box', l: 'maxspeed', д: 'maxspeed', n: 'address', т: 'address', m: 'venue', ь: 'venue', '1': 'lanes', '2': 'lanes', '3': 'u_turn' };

  // Delete по выбранному: своя правка — отменить, точка с карты — скрыть,
  // камера — скрыть (с подтверждением: она перестанет предупреждать).
  function deleteCurrent() {
    if (current.camera) {
      const row = camerasAll.filter(function (r) { return r[0] === current.camera; })[0];
      hideCamera(current.camera, row ? [row[2], row[1]] : map.getCenter().toArray());
      closeCard();
      return;
    }
    if (current.base) { stage(hideStep(current.base, current.at, undefined, current.what)); closeCard(); return; }
    if (current.id && known[current.id]) { stage(withdrawStep(known[current.id])); closeCard(); return; }
    hint('Выберите объект, который убрать.');
  }

  function onKey(e) {
    if (e.metaKey || e.ctrlKey) {
      if (e.key === 'z' || e.key === 'я') { e.preventDefault(); undo(); }
      if (e.key === 's' || e.key === 'ы') { e.preventDefault(); saveAll(); }
      if (e.key === 'd' || e.key === 'в') { e.preventDefault(); detachEnd(); }
      return;
    }
    const tag = e.target && e.target.tagName;
    const inField = tag === 'INPUT' || tag === 'SELECT' || tag === 'TEXTAREA';
    if (pickHandler && /^[1-9]$/.test(e.key)) {
      const picks = els.card.querySelectorAll('.pick');
      if (picks[Number(e.key) - 1]) { picks[Number(e.key) - 1].click(); }
      return;
    }
    // Стрелками ставят точно: прилипание к оси съело бы сдвиг в пару метров.
    if (moving && moving.nudge && e.key === 'Enter') { e.preventDefault(); endMove(moving.at, true); return; }
    if (!inField && !drawing && (movable || (moving && !moving.drag)) && /^Arrow/.test(e.key)) {
      e.preventDefault();
      const step = e.shiftKey ? 5 : 1;
      const d = { ArrowUp: [0, step], ArrowDown: [0, -step], ArrowLeft: [-step, 0], ArrowRight: [step, 0] }[e.key];
      nudge(d[0], d[1]);
      return;
    }
    if (!inField && (e.key === 'r' || e.key === 'к') && camDraft && flipDraft()) { e.preventDefault(); return; }
    if (!inField && !drawing && !moving && (e.key === 'Delete' || e.key === 'Backspace') && current) {
      e.preventDefault();
      deleteCurrent();
      return;
    }
    if (e.key === 'Escape') {
      hideMenus();
      if (ctx) { hideContext(); return; }
      if (moving) { stopMove(); hint('Перенос отменён.'); return; }
      if (drawing) {
        cancelDrawing();
        if (tool === 'geometry' || tool === 'area') { setTool('select'); }
      } else { closeCard(); }
      return;
    }
    if (drawing && e.key === 'Enter' && !inField) { e.preventDefault(); finishDrawing(); return; }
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
      if (drawing.points.length <= (drawing.area ? 3 : 2)) { hint('Вершин останется слишком мало.'); return; }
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
    if ((e.key === 'Delete' || e.key === 'Backspace') && current && current.id && known[current.id]) {
      e.preventDefault();
      stage(withdrawStep(known[current.id]));
      closeCard();
      return;
    }
    const key = e.key.toLowerCase();
    if (key === '?' || key === ',') { e.preventDefault(); toggleKeys(); return; }
    if (key === '\\' || key === 'ё') { openID(); return; }
    if (key === ']' || key === 'ъ') { goTo(queueAt + 1); return; }
    if (key === '[' || key === 'х') { goTo(queueAt - 1); return; }
    if (key === 'y' || key === 'н') { toggleDay(); return; }
    if (key === 'c' || key === 'с') { els.lyrCand.checked = !els.lyrCand.checked; onCandToggle(); return; }
    if (key === 'u' || key === 'г') { toggleCoverage(); return; }
    if (key === 'o' || key === 'щ') { toggleDensity(); return; }
    if (KEYS[key]) { setTool(KEYS[key]); }
  }

  function toggleKeys() {
    openCard('Горячие клавиши', 'Буквы работают и в русской раскладке.');
    [['V', 'выбрать: тянуть, скрыть, заменить'], ['X или Shift+потянуть', 'выделить рамкой'],
     ['K', 'камера'], ['T', 'тренога на сегодня'],
     ['A S D G F B', 'светофор, переход, стоп-линия, лежачий, разворот, шлагбаум'],
     ['L', 'ограничение скорости'], ['1 · 3', 'полосы и разметка · разворот в разрыве'],
     ['Q W E R', 'нарисовать проспект, улицу, жилую, проезд'],
     ['R', 'в открытой карточке камеры — развернуть камеру'],
     ['J', 'контур перекрёстка'], ['H I', 'дом, островок'],
     ['N M', 'адрес дома, место (заведение)'], ['Z', 'не трогать сборке'],
     ['Стрелки', 'сдвинуть выбранное на 1 м (Shift — 5 м), Enter — поставить'],
     ['Alt', 'при переносе — без прилипания к дороге'],
     ['Delete', 'на выбранном — отменить правку или скрыть'],
     ['1–9', 'выбрать дорогу, когда их рядом несколько'],
     ['Enter / Esc', 'закончить / отменить рисование'],
     ['Backspace', 'при рисовании — убрать последнюю вершину'],
     ['Delete', 'при рисовании — убрать выбранную вершину'],
     ['Ctrl+D', 'не примыкать концом к соседней дороге'],
     ['Ctrl+S', 'сохранить'], ['Ctrl+Z', 'отменить шаг'], ['] [', 'по очереди работы'],
     ['U', 'слой «Участки: что проверено»'], ['O', 'слой «Где ездят»'], ['C', 'дома от нейросети'],
     ['Y', 'день и ночь'], ['\\', 'снимок в iD'], ['?', 'эта справка']].forEach(function (pair) {
      const row = node('div');
      row.style.display = 'flex';
      row.style.justifyContent = 'space-between';
      row.style.gap = '12px';
      row.style.margin = '6px 0';
      row.appendChild(node('b', pair[0]));
      row.appendChild(node('span', pair[1], 'muted'));
      els.card.appendChild(row);
    });
    actions().appendChild(button('Закрыть', 'ghost', closeCard));
  }

  function openID() {
    const c = map.getCenter();
    const zoom = Math.max(17, Math.round(map.getZoom()));
    window.open('https://www.openstreetmap.org/edit?editor=id#map=' + zoom + '/' +
                c.lat.toFixed(6) + '/' + c.lng.toFixed(6), '_blank', 'noopener');
    hint('Снимок открыт в iD (Bing/Esri): правка уходит в OSM и вернётся воскресной сборкой.');
  }

  function markDay() {
    if (els.viewDay) { els.viewDay.textContent = daylight() ? 'Ночная карта' : 'Дневная карта'; }
    document.getElementById('map').style.background = daylight() ? '#e9ebee' : '#16181c';
  }

  function toggleDay() {
    setDaylight(!daylight());
    markDay();
    fetchStyle().then(function (style) { map.setStyle(style, { diff: false }); },
                      function (error) { hint('Карта не переключилась: ' + error.message); });
  }

  function toggleCoverage() {
    if (!els.lyrCover) { return; }
    els.lyrCover.checked = !els.lyrCover.checked;
    onCoverToggle();
  }

  function onCoverToggle() {
    if (els.lyrCover.checked && map.getZoom() < TODO_MIN_ZOOM) { hint('Участки видны при приближении до улиц — приблизьте карту.'); }
    else { hint(els.lyrCover.checked ? 'Слой участков включён — цвета каймы в «Как читать карту» справа.' : 'Слой участков выключен.'); }
    if (!els.lyrCover.checked && els.coverSum) { els.coverSum.textContent = ''; }
    reloadCoverage();
  }

  let progressDebounce = null;
  function scheduleProgress() {
    clearTimeout(progressDebounce);
    progressDebounce = setTimeout(function () { reloadProgress(); }, 900);
  }

  function onCandToggle() {
    if (!els.lyrCand.checked) { candidatesInFrame = []; }
    renderCandidates();
    hint(els.lyrCand.checked ? 'Дома от нейросети видны при приближении до домов. Щелчок по контуру — принять дом.'
                             : 'Кандидаты выключены.');
    reloadEdits();
  }

  // --- Дорога целиком: одна карточка (этап 2 плана 14.12) --------------------
  //
  // Щелчок по дороге открывает ОДНУ карточку: полосы со стрелками и разметкой,
  // свойства дороги, участок с чек-листом и форма. Правки уходят теми же
  // шагами черновика, что и всё остальное: lane_layout и road_attrs.

  const TURN_CHIPS = [['left', '↰', 'налево'], ['slight_left', '↖', 'левее'], ['through', '↑', 'прямо'],
                      ['slight_right', '↗', 'правее'], ['right', '↱', 'направо'], ['reverse', '↶', 'разворот']];
  const TURN_ORDER = TURN_CHIPS.map(function (c) { return c[0]; });
  const TURN_GLYPH = {};
  TURN_CHIPS.forEach(function (c) { TURN_GLYPH[c[0]] = c[1]; });
  const LINE_CHOICES = [['solid', 'Сплошная'], ['dashed', 'Прерывистая'], ['double', 'Двойная']];
  const WEEKDAYS = ['Пн', 'Вт', 'Ср', 'Чт', 'Пт', 'Сб', 'Вс'];
  const CARD_TAB_KEY = 'rm.editor.cardtab';
  const SEG_COLOURS = { done: '#0d9488', taken: '#6366f1', changed: '#ea580c' };
  const SEG_STATE = { new: 'не смотрели', taken: 'в работе', done: 'проверен', changed: 'изменился после проверки' };
  const SVG_NS = 'http://www.w3.org/2000/svg';
  const MAX_SIDE = 12;
  let roadCard = null;        // состояние открытой карточки дороги
  let savedText = '';         // подпись последнего «Сохранено: N»
  let coverage = [];          // участки кадра с историей
  const afterSave = [];       // что сделать с участками после успешного сохранения

  function svgNode(tag, attrs, text) {
    const element = document.createElementNS(SVG_NS, tag);
    Object.keys(attrs || {}).forEach(function (key) { element.setAttribute(key, attrs[key]); });
    if (text !== undefined) { element.textContent = text; }
    return element;
  }

  function softGet(url) {
    return fetch(base + url, { credentials: 'same-origin' }).then(answer, offline);
  }

  function distanceToLine(point, line) {
    let best = Infinity;
    for (let i = 1; i < line.length; i++) {
      const a = line[i - 1], b = line[i];
      const k = Math.cos(a[1] * Math.PI / 180);
      const bx = (b[0] - a[0]) * 111320 * k, by = (b[1] - a[1]) * 111320;
      const px = (point[0] - a[0]) * 111320 * k, py = (point[1] - a[1]) * 111320;
      const n = bx * bx + by * by;
      const t = n ? Math.max(0, Math.min(1, (px * bx + py * by) / n)) : 0;
      best = Math.min(best, Math.hypot(px - bx * t, py - by * t));
    }
    return best;
  }

  function middleOf(line) {
    if (!Array.isArray(line) || line.length < 2) { return pointOf(line); }
    const half = drawnMeters(line) / 2;
    let walked = 0;
    for (let i = 1; i < line.length; i++) {
      const piece = metersApart(line[i - 1], line[i]);
      if (walked + piece >= half && piece) {
        const t = (half - walked) / piece;
        return [line[i - 1][0] + (line[i][0] - line[i - 1][0]) * t, line[i - 1][1] + (line[i][1] - line[i - 1][1]) * t];
      }
      walked += piece;
    }
    return line[line.length - 1];
  }

  // Что из сохранённого и из черновика уже лежит на этом куске дороги.
  function specsOf(spec) {
    if (!spec) { return []; }
    if (spec.t === 'chain') { return [].concat.apply([], spec.steps.map(specsOf)); }
    return [spec];
  }

  function sameRoad(edit, road) {
    const mid = middleOf(edit.geom);
    if (!mid || !Array.isArray(edit.geom[0])) { return false; }
    const mine = drawnMeters(road.points), theirs = drawnMeters(edit.geom);
    return distanceToLine(mid, road.points) <= 6 && Math.abs(mine - theirs) <= Math.max(12, mine * 0.3);
  }

  function editsOnRoad(road, pool) {
    const hidden = {};
    pending.forEach(function (step) { if (step.hides) { hidden[step.hides] = true; } });
    const found = { layout: null, attrs: null, legacy: [] };
    pool.forEach(function (edit) {
      if (edit.status === 3 || hidden[edit.id]) { return; }
      if (edit.kind === 'lane_layout' && sameRoad(edit, road)) {
        if (!found.layout || edit.id > found.layout.id) { found.layout = edit; }
      } else if (edit.kind === 'road_attrs' && sameRoad(edit, road)) {
        if (!found.attrs || edit.id > found.attrs.id) { found.attrs = edit; }
      } else if ((edit.kind === 'lanes' || edit.kind === 'turn_lanes') && Array.isArray(edit.geom) &&
                 !Array.isArray(edit.geom[0]) && distanceToLine(edit.geom, road.points) <= 8) {
        found.legacy.push(edit);
      }
    });
    return found;
  }

  // Черновик, ещё не сохранённый: открывать карточку надо с ним, а не с картой.
  function pendingFor(kind, road) {
    for (let i = pending.length - 1; i >= 0; i--) {
      const specs = specsOf(pending[i].spec);
      for (let j = 0; j < specs.length; j++) {
        const spec = specs[j];
        if (spec.t === 'edit' && spec.payload.kind === kind && Array.isArray(spec.payload.geom[0]) &&
            sameRoad(spec.payload, road)) {
          return { index: i, payload: spec.payload, chain: specs.length > 1 };
        }
      }
    }
    return null;
  }

  // --- Модель раскладки полос ------------------------------------------------

  function tokensOf(turns) {
    return String(turns || '').split(';').map(function (t) { return t.trim(); })
      .filter(function (t) { return t && t !== 'none'; });
  }

  function joinTurns(tokens) {
    const known = TURN_ORDER.filter(function (t) { return tokens.indexOf(t) >= 0; });
    const other = tokens.filter(function (t) { return TURN_ORDER.indexOf(t) < 0; });
    return known.concat(other).join(';');
  }

  function copyLane(lane) {
    const out = {};
    if (lane && lane.turns) { out.turns = lane.turns; }
    if (lane && lane.bus) { out.bus = true; }
    if (lane && lane.line_left) { out.line_left = lane.line_left; }
    return out;
  }

  function modelFromLayout(props) {
    return { fwd: (props.fwd || []).map(copyLane), bwd: (props.bwd || []).map(copyLane),
             centre: props.centre, hours: props.bus_hours || null };
  }

  function modelFromLegacy(edits, road) {
    let total = 0, turns = '';
    edits.forEach(function (edit) {
      if ((edit.props || {}).lanes) { total = edit.props.lanes; }
      if ((edit.props || {}).turns) { turns = edit.props.turns; }
    });
    if (!total) { return null; }
    const nf = road.oneWay ? total : Math.ceil(total / 2);
    const nb = total - nf;
    const list = turns ? turns.split('|') : [];
    const fwd = [];
    for (let i = 0; i < nf; i++) {
      const lane = {};
      const token = list[i];
      if (token && token !== 'none') { lane.turns = token; }
      fwd.push(lane);
    }
    const bwd = [];
    for (let i = 0; i < nb; i++) { bwd.push({}); }
    return { fwd: fwd, bwd: bwd, centre: undefined, hours: null };
  }

  function modelFromMap(road) {
    const total = Math.max(1, road.lanes || 2);
    const arrows = road.arrows || { fwd: [], bwd: [] };
    const nf = road.oneWay ? Math.max(total, arrows.fwd.length) : Math.max(Math.ceil(total / 2), arrows.fwd.length);
    const nb = road.oneWay ? 0 : Math.max(Math.floor(total / 2), arrows.bwd.length);
    function side(count, row) {
      const out = [];
      for (let i = 0; i < count; i++) {
        const item = row[i] || {};
        const lane = {};
        if (item.turns) { lane.turns = item.turns; }
        if (item.bus) { lane.bus = true; }
        out.push(lane);
      }
      return out;
    }
    return { fwd: side(nf, arrows.fwd), bwd: side(nb, arrows.bwd), centre: undefined, hours: null };
  }

  function layoutProps(model) {
    const out = {};
    ['fwd', 'bwd'].forEach(function (side) {
      if (model[side].length) { out[side] = model[side].map(copyLane); }
    });
    if (model.fwd.length && model.bwd.length && model.centre !== undefined) { out.centre = model.centre; }
    const anyBus = model.fwd.concat(model.bwd).some(function (lane) { return lane.bus; });
    if (anyBus && model.hours) { out.bus_hours = model.hours; }
    return out;
  }

  function layoutSummary(model) {
    const text = [];
    if (model.fwd.length) { text.push('вперёд ' + model.fwd.length); }
    if (model.bwd.length) { text.push('назад ' + model.bwd.length); }
    return text.join(' · ') || 'без полос';
  }

  // --- Схема проезжей части ---------------------------------------------------
  //
  // Вид сверху, «вперёд» — вверх: полосы вперёд справа, встречные слева. Стрелки
  // у каждой стороны — на своём подходе к перекрёстку: у «вперёд» вверху, у
  // «назад» внизу. Щелчок по полосе или линии выбирает её, правка — под схемой.

  function laneArrowText(lane) {
    const tokens = tokensOf(lane.turns);
    return tokens.map(function (t) { return TURN_GLYPH[t] || '•'; }).join('');
  }

  function drawLanes(host, model, selected, onSelect) {
    host.innerHTML = '';
    const nf = model.fwd.length, nb = model.bwd.length, total = nf + nb;
    const W = 296, H = 138, top = 24, bottom = 112;
    if (!total) {
      host.appendChild(node('div', 'Полос нет — добавьте кнопкой «＋» выше.', 'muted'));
      return;
    }
    const laneW = Math.max(22, Math.min(60, Math.floor((W - 16) / total)));
    const x0 = (W - laneW * total) / 2;
    const picture = svgNode('svg', { viewBox: '0 0 ' + W + ' ' + H, width: '100%', class: 'lanepic' });
    picture.appendChild(svgNode('rect', { x: x0 - 6, y: top - 6, width: laneW * total + 12, height: bottom - top + 12,
                                          rx: 6, fill: '#c9ccd2' }));
    picture.appendChild(svgNode('rect', { x: x0, y: top, width: laneW * total, height: bottom - top, fill: '#5b6068' }));
    // Подписи сторон над схемой.
    if (nb) { picture.appendChild(svgNode('text', { x: x0 + laneW * nb / 2, y: 14, 'text-anchor': 'middle',
                                                    class: 'sidelbl' }, '↓ назад · ' + nb)); }
    if (nf) { picture.appendChild(svgNode('text', { x: x0 + laneW * nb + laneW * nf / 2, y: 14, 'text-anchor': 'middle',
                                                    class: 'sidelbl' }, '↑ вперёд · ' + nf)); }
    // Полосы слева направо по экрану: встречные (от внешней к осевой), затем свои.
    const columns = [];
    for (let j = nb - 1; j >= 0; j--) { columns.push({ side: 'bwd', index: j }); }
    for (let j = 0; j < nf; j++) { columns.push({ side: 'fwd', index: j }); }
    columns.forEach(function (column, c) {
      const lane = model[column.side][column.index];
      const x = x0 + laneW * c;
      const isSel = selected && selected.t === 'lane' && selected.side === column.side && selected.index === column.index;
      if (lane.bus) {
        picture.appendChild(svgNode('rect', { x: x, y: top, width: laneW, height: bottom - top, fill: '#2d6cdf',
                                              'fill-opacity': 0.55 }));
        picture.appendChild(svgNode('text', { x: x + laneW / 2, y: (top + bottom) / 2 + 10, 'text-anchor': 'middle',
                                              class: 'busmark' }, 'А'));
      }
      const glyphs = laneArrowText(lane);
      if (glyphs) {
        const forward = column.side === 'fwd';
        const t = svgNode('text', { x: x + laneW / 2, y: forward ? top + 24 : bottom - 10, 'text-anchor': 'middle',
                                    class: 'arrowmark',
                                    transform: forward ? '' : 'rotate(180 ' + (x + laneW / 2) + ' ' + (bottom - 17) + ')' }, glyphs);
        picture.appendChild(t);
      }
      const hit = svgNode('rect', { x: x + 1, y: top, width: laneW - 2, height: bottom - top, fill: 'transparent',
                                    class: 'lanehit' + (isSel ? ' sel' : ''), 'data-lane': column.side + column.index });
      hit.addEventListener('click', function (e) {
        e.stopPropagation();
        onSelect({ t: 'lane', side: column.side, index: column.index });
      });
      const tip = svgNode('title', {}, (column.side === 'fwd' ? 'Вперёд' : 'Назад') + ', полоса ' + (column.index + 1) +
                          (column.side === 'fwd' ? ' слева' : ' от оси'));
      hit.appendChild(tip);
      picture.appendChild(hit);
    });
    // Линии между полосами и осевая.
    for (let c = 1; c < total; c++) {
      const left = columns[c - 1], right = columns[c];
      let ref = null, style, centre = false;
      if (left.side === 'bwd' && right.side === 'fwd') { centre = true; style = model.centre; }
      else if (left.side === 'bwd') { ref = { side: 'bwd', index: left.index }; style = model.bwd[left.index].line_left; }
      else { ref = { side: 'fwd', index: right.index }; style = model.fwd[right.index].line_left; }
      const x = x0 + laneW * c;
      const colour = centre ? '#f5c518' : '#ffffff';
      const isSel = selected && selected.t === 'line' && (centre ? selected.centre : (!selected.centre && selected.side === ref.side && selected.index === ref.index));
      if (isSel) { picture.appendChild(svgNode('line', { x1: x, x2: x, y1: top, y2: bottom, stroke: '#3cdcff', 'stroke-width': 8, 'stroke-opacity': 0.5 })); }
      if (style === 'solid') {
        picture.appendChild(svgNode('line', { x1: x, x2: x, y1: top, y2: bottom, stroke: colour, 'stroke-width': 2.5 }));
      } else if (style === 'double') {
        [-2, 2].forEach(function (dx) {
          picture.appendChild(svgNode('line', { x1: x + dx, x2: x + dx, y1: top, y2: bottom, stroke: colour, 'stroke-width': 1.8 }));
        });
      } else if (style === 'dashed') {
        picture.appendChild(svgNode('line', { x1: x, x2: x, y1: top, y2: bottom, stroke: colour, 'stroke-width': 2.2,
                                              'stroke-dasharray': '9 7' }));
      } else if (style === null && centre) {
        // «Линии нет» — сознательный ответ, а не пробел в данных.
      } else {
        picture.appendChild(svgNode('line', { x1: x, x2: x, y1: top, y2: bottom, stroke: colour, 'stroke-width': 1.2,
                                              'stroke-dasharray': '2 6', 'stroke-opacity': 0.55 }));
      }
      const hit = svgNode('rect', { x: x - 7, y: top, width: 14, height: bottom - top, fill: 'transparent',
                                    class: 'linehit', 'data-line': centre ? 'centre' : (ref.side + ref.index) });
      hit.addEventListener('click', function (e) {
        e.stopPropagation();
        onSelect(centre ? { t: 'line', centre: true } : { t: 'line', side: ref.side, index: ref.index });
      });
      hit.appendChild(svgNode('title', {}, centre ? 'Осевая линия' : 'Линия между полосами'));
      picture.appendChild(hit);
    }
    picture.appendChild(svgNode('text', { x: W / 2, y: H - 5, 'text-anchor': 'middle', class: 'sidelbl faint' },
                                'вид сверху · «вперёд» — по направлению нарисованной дороги'));
    host.appendChild(picture);
  }

  function chipRow(options, isOn, onPick) {
    const row = node('div', '', 'chiprow');
    options.forEach(function (option) {
      const b = button(option[1], 'chip' + (isOn(option[0]) ? ' on' : ''), function () { onPick(option[0]); });
      if (option[2]) { b.title = option[2]; }
      row.appendChild(b);
    });
    return row;
  }

  // Правка выбранной полосы или линии — прямо под схемой.
  function drawLaneEditor(panel, state, redraw) {
    panel.innerHTML = '';
    const sel = state.selected, model = state.model;
    if (!sel) {
      panel.appendChild(node('div', 'Щёлкните по полосе — укажете стрелки и «А»; по линии между полосами — вид линии.', 'muted'));
      return;
    }
    if (sel.t === 'lane') {
      const lane = model[sel.side][sel.index];
      panel.appendChild(node('div', (sel.side === 'fwd' ? 'Вперёд' : 'Назад') + ', полоса ' + (sel.index + 1) +
                             (sel.side === 'fwd' ? ' слева' : ' от осевой'), 'fieldcap'));
      const tokens = tokensOf(lane.turns);
      panel.appendChild(chipRow(TURN_CHIPS.map(function (c) { return [c[0], c[1] + ' ' + c[2]]; }),
        function (t) { return tokens.indexOf(t) >= 0; },
        function (t) {
          const next = tokens.indexOf(t) >= 0 ? tokens.filter(function (x) { return x !== t; }) : tokens.concat([t]);
          const joined = joinTurns(next);
          if (joined) { lane.turns = joined; } else { delete lane.turns; }
          redraw();
        }));
      const row = node('div', '', 'chiprow');
      row.appendChild(button('Без стрелки', 'chip' + (tokens.length ? '' : ' on'), function () { delete lane.turns; redraw(); }));
      const bus = button('«А» автобусная', 'chip' + (lane.bus ? ' on' : ''), function () {
        if (lane.bus) { delete lane.bus; } else { lane.bus = true; }
        redraw();
      });
      bus.title = 'Выделенная полоса маршрутного транспорта (разметка 1.23.1)';
      row.appendChild(bus);
      panel.appendChild(row);
      const act = node('div', '', 'chiprow');
      act.appendChild(button('Убрать эту полосу', 'chip danger', function () {
        model[sel.side].splice(sel.index, 1);
        state.selected = null;
        redraw();
      }));
      if (model[sel.side].length < MAX_SIDE) {
        act.appendChild(button('Дублировать', 'chip', function () {
          model[sel.side].splice(sel.index + 1, 0, copyLane(lane));
          state.selected = { t: 'lane', side: sel.side, index: sel.index + 1 };
          redraw();
        }));
      }
      panel.appendChild(act);
      return;
    }
    const centre = !!sel.centre;
    const holder = centre ? model : model[sel.side][sel.index];
    const key = centre ? 'centre' : 'line_left';
    panel.appendChild(node('div', centre ? 'Осевая линия' : 'Линия между полосами', 'fieldcap'));
    const options = LINE_CHOICES.map(function (c) { return [c[0], c[1]]; });
    if (centre) { options.push(['none', 'Линии нет']); }
    options.push(['map', 'Как на карте']);
    function current() {
      const v = holder[key];
      if (v === undefined) { return 'map'; }
      return v === null ? 'none' : v;
    }
    panel.appendChild(chipRow(options, function (v) { return current() === v; }, function (v) {
      if (v === 'map') { delete holder[key]; }
      else if (v === 'none') { holder[key] = null; }
      else { holder[key] = v; }
      redraw();
    }));
    panel.appendChild(node('div', centre ? 'Двойная сплошная и прерывистая рисуются жёлтым, как на улице.' :
                           'Разметка слева от полосы по ходу движения.', 'muted'));
  }

  function hoursEditor(state, redraw) {
    const box = node('div', '', 'hoursbox');
    const anyBus = state.model.fwd.concat(state.model.bwd).some(function (lane) { return lane.bus; });
    if (!anyBus) { return box; }
    const on = !!state.model.hours;
    const toggle = check('Автобусная полоса только в часы', on);
    toggle.input.addEventListener('change', function () {
      state.model.hours = toggle.input.checked ? { from: '07:00', to: '20:00', days: [1, 2, 3, 4, 5] } : null;
      redraw();
    });
    box.appendChild(toggle.label);
    if (on) {
      const hours = state.model.hours;
      const row = node('div', '', 'timerow');
      ['from', 'to'].forEach(function (name) {
        const input = document.createElement('input');
        input.type = 'time';
        input.value = hours[name];
        input.addEventListener('change', function () { hours[name] = input.value || hours[name]; });
        row.appendChild(input);
      });
      box.appendChild(row);
      const days = node('div', '', 'chiprow');
      WEEKDAYS.forEach(function (label, index) {
        const dayNumber = index + 1;
        const b = button(label, 'chip' + ((hours.days || []).indexOf(dayNumber) >= 0 ? ' on' : ''), function () {
          const list = (hours.days || []).slice();
          const at = list.indexOf(dayNumber);
          if (at >= 0) { list.splice(at, 1); } else { list.push(dayNumber); }
          hours.days = list.sort();
          if (!hours.days.length) { hours.days = [dayNumber]; }
          redraw();
        });
        days.appendChild(b);
      });
      box.appendChild(days);
    }
    return box;
  }

  // «Как у соседнего куска»: соседи по концам, у которых уже есть раскладка.
  function neighbourLayouts(road, pool) {
    const ends = [road.points[0], road.points[road.points.length - 1]];
    const out = [];
    pool.forEach(function (edit) {
      if (edit.kind !== 'lane_layout' || edit.status === 3 || !Array.isArray(edit.geom[0])) { return; }
      if (sameRoad(edit, road)) { return; }
      const first = edit.geom[0], last = edit.geom[edit.geom.length - 1];
      const head = metersApart(first, ends[0]) < 3, tail = metersApart(last, ends[1]) < 3;
      const cross1 = metersApart(first, ends[1]) < 3, cross2 = metersApart(last, ends[0]) < 3;
      if (!(head || tail || cross1 || cross2)) { return; }
      // Рисованы в одну сторону (конец к началу) — стороны те же; навстречу — меняем.
      const same = cross1 || cross2;
      const props = edit.props || {};
      out.push({ id: edit.id, name: summaryOfLayout(props), props: same ? props :
                { fwd: props.bwd, bwd: props.fwd, centre: props.centre, bus_hours: props.bus_hours } });
    });
    return out;
  }

  function summaryOfLayout(props) {
    return layoutSummary({ fwd: props.fwd || [], bwd: props.bwd || [] });
  }

  function spreadStep(label, payload) {
    return {
      spec: { t: 'spread', label: label, payload: payload },
      label: label, at: [payload.lon, payload.lat], preview: null,
      run: function () { return post('/api/edit/layout-spread', payload); },
      revert: function (result) {
        // Новые куски снимаем, а прежнюю раскладку, которую они вытеснили, возвращаем.
        return Promise.all(((result && result.made) || []).map(function (m) {
          return post('/api/edit/withdraw', { id: m.id, version: m.version });
        })).then(function (first) {
          return Promise.all(((result && result.replaced) || []).map(function (r) {
            return post('/api/edit', Object.assign({ id: r.id, version: r.version, status: ACCEPTED }, r.edit));
          })).then(function (second) { return first.concat(second); });
        });
      },
    };
  }

  // --- Карточка дороги -----------------------------------------------------------

  function savedTab() {
    try { return window.sessionStorage.getItem(CARD_TAB_KEY) || 'lanes'; } catch (error) { return 'lanes'; }
  }

  function rememberTab(name) {
    try { window.sessionStorage.setItem(CARD_TAB_KEY, name); } catch (error) { /* ничего */ }
  }

  let openSeq = 0;

  // Правки вокруг куска берём у сервера, а не из кадра: сосед по улице бывает за экраном,
  // а карточка обязана знать, что уже лежит на куске и рядом с ним.
  function openRoadCard(road, snap, ll, tabName) {
    const seq = ++openSeq;
    softGet('/api/edits' + boxQuery(boxAround(road.points, 0.0005))).then(function (data) {
      if (seq !== openSeq) { return; }
      const fetched = (data && data.edits) || [];
      fetched.forEach(function (edit) { known[edit.id] = edit; });
      showRoadCard(road, snap, ll, tabName, fetched.length ? fetched : editsInFrame);
    });
  }

  function showRoadCard(road, snap, ll, tabName, pool) {
    closeCard();
    cancelDrawing(true);
    const found = editsOnRoad(road, pool);
    const pendingLayout = pendingFor('lane_layout', road);
    const pendingAttrs = pendingFor('road_attrs', road);
    let model, source;
    if (pendingLayout) { model = modelFromLayout(pendingLayout.payload.props || {}); source = 'draft'; }
    else if (found.layout) { model = modelFromLayout(found.layout.props || {}); source = 'edit'; }
    else {
      const legacy = modelFromLegacy(found.legacy, road);
      if (legacy) { model = legacy; source = 'legacy'; }
      else { model = modelFromMap(road); source = 'map'; }
    }
    roadCard = {
      road: road, snap: snap, ll: ll, mid: middleOf(road.points), found: found, pool: pool, model: model, source: source,
      tab: tabName || savedTab(), selected: null, segment: null, segmentError: '',
      attrs: pendingAttrs ? pendingAttrs.payload.props : (found.attrs ? found.attrs.props : {}),
      attrsSource: pendingAttrs ? 'draft' : (found.attrs ? 'edit' : 'map'),
    };
    current = { roadCard: true, geom: road.point };
    setSource('rm-sel', [{ type: 'Feature', properties: {},
                           geometry: { type: 'LineString', coordinates: road.points } }]);
    if (els.card.parentElement) { els.card.parentElement.scrollTop = 0; }
    renderRoadCard();
    loadSegment();
  }

  function openRoadCardAt(point, tabName, wanted) {
    snapAt(point).then(function (snap) {
      const list = snap.candidates || [];
      if (!list.length) { hint('Здесь дороги нет — правка осталась без опоры.'); return; }
      let pick = list[0];
      if (wanted && Array.isArray(wanted.geom) && Array.isArray(wanted.geom[0])) {
        pick = list.filter(function (c) { return sameRoad(wanted, c); })[0] || list[0];
      }
      openRoadCard(pick, snap, point, tabName);
    });
  }

  const CARD_TABS = [['lanes', 'Полосы'], ['props', 'Свойства'], ['segment', 'Участок'], ['shape', 'Форма']];

  function segmentBadge() {
    const seg = roadCard && roadCard.segment;
    if (!seg) { return roadCard && roadCard.segmentError ? roadCard.segmentError : 'участок считаю…'; }
    let text = 'Участок · ' + SEG_STATE[seg.state];
    if (seg.state === 'taken') { text += seg.mine ? ' · у вас' : ' · ' + seg.who; }
    if (seg.state === 'done') { text += ' · ' + seg.doneBy; }
    return text;
  }

  function renderRoadCard() {
    const rc = roadCard;
    if (!rc) { return; }
    const road = rc.road;
    els.card.hidden = false;
    els.side.hidden = true;
    els.card.innerHTML = '';
    const title = road.name || className(road.cls);
    const head = node('div', '', 'cardhead');
    head.appendChild(node('h3', title));
    const close = button('×', 'ghost closex', closeCard);
    close.title = 'Закрыть (Esc)';
    head.appendChild(close);
    els.card.appendChild(head);
    els.card.appendChild(node('div', className(road.cls) + ' · ' + drawnMeters(road.points) + ' м' +
                              (road.oneWay ? ' · одностороннее' : ''), 'sub'));
    const badge = button(segmentBadge(), 'segbadge ' + (rc.segment ? rc.segment.state : 'new'), function () { switchTab('segment'); });
    badge.title = 'Участок улицы между перекрёстками магистралей: открыть чек-лист';
    els.card.appendChild(badge);
    const tabs = node('div', '', 'cardtabs');
    CARD_TABS.forEach(function (tab) {
      tabs.appendChild(button(tab[1], rc.tab === tab[0] ? 'on' : '', function () { switchTab(tab[0]); }));
    });
    els.card.appendChild(tabs);
    const body = node('div', '', 'cardbody');
    els.card.appendChild(body);
    if (rc.tab === 'lanes') { renderLanesTab(body); }
    else if (rc.tab === 'props') { renderPropsTab(body); }
    else if (rc.tab === 'segment') { renderSegmentTab(body); }
    else { renderShapeTab(body); }
    els.card.querySelectorAll(':scope > .acts').forEach(function (row) { row.classList.add('cardbar'); });
    updateSegmentHighlight();
  }

  function switchTab(name) {
    if (!roadCard) { return; }
    roadCard.tab = name;
    rememberTab(name);
    renderRoadCard();
  }

  // --- Вкладка «Полосы» --------------------------------------------------------

  function laneFacts(road) {
    const parts = [];
    parts.push(road.measured ? 'в OSM указано ' + road.lanes + ' полос всего'
                             : 'число полос в OSM не указано — по классу ≈ ' + road.lanes);
    const arrows = road.arrows || { fwd: [], bwd: [] };
    const rows = (arrows.fwd.length ? 1 : 0) + (arrows.bwd.length ? 1 : 0);
    parts.push(rows ? 'стрелки на карте: ' + rows + ' ряд(а)' : 'стрелок на карте нет');
    parts.push('линии и часы автобусной полосы на карте — данных нет');
    return parts.join(' · ');
  }

  function renderLanesTab(body) {
    const rc = roadCard;
    const model = rc.model;
    const from = { map: 'Открыто с карты: поправьте и нажмите «Готово» — получится правка модератора.',
                   edit: 'Открыта сохранённая правка «Разметка полос».',
                   draft: 'Открыт ваш несохранённый черновик.',
                   legacy: 'Открыто из старой правки «Полосы» — при сохранении она заменится разметкой.' }[rc.source];
    const facts = document.createElement('details');
    facts.className = 'facts';
    facts.appendChild(node('summary', 'Сейчас на карте'));
    facts.appendChild(node('div', laneFacts(rc.road), 'muted'));
    body.appendChild(facts);
    body.appendChild(node('div', from, 'muted'));
    if (rc.found.legacy.length && rc.source !== 'legacy') {
      body.appendChild(node('div', 'На этом куске есть старая правка «' + rc.found.legacy.map(function (e) { return (NAMES[e.kind] || e.kind) + ' #' + e.id; }).join(', ') +
                            '» — при сохранении разметки она заменится.', 'warnline'));
    }
    const counters = node('div', '', 'counters');
    [['fwd', 'Вперёд'], ['bwd', 'Назад']].forEach(function (side) {
      const cell = node('div', '', 'counter');
      cell.appendChild(node('span', side[1]));
      const minus = button('−', 'ghost', function () {
        if (model[side[0]].length) { model[side[0]].pop(); rc.selected = null; redrawLanes(); }
      });
      minus.title = 'Убрать крайнюю полосу';
      const plus = button('＋', 'ghost', function () {
        if (model[side[0]].length < MAX_SIDE) { model[side[0]].push({}); redrawLanes(); }
      });
      plus.title = 'Добавить полосу с краю';
      cell.appendChild(minus);
      cell.appendChild(node('b', String(model[side[0]].length)));
      cell.appendChild(plus);
      counters.appendChild(cell);
    });
    body.appendChild(counters);
    const diagram = node('div', '', 'lanewrap');
    const editor = node('div', '', 'laneedit');
    const hours = node('div');
    body.appendChild(diagram);
    body.appendChild(editor);
    body.appendChild(hours);

    function redrawLanes() {
      drawLanes(diagram, rc.model, rc.selected, function (sel) { rc.selected = sel; redrawLanes(); });
      drawLaneEditor(editor, rc, redrawLanes);
      hours.innerHTML = '';
      hours.appendChild(hoursEditor(rc, redrawLanes));
      const total = rc.model.fwd.length + rc.model.bwd.length;
      const warn = rc.road.cls && total > (MAX_LANES[rc.road.cls] || 15);
      note.textContent = warn ? 'У класса «' + className(rc.road.cls) + '» обычно не больше ' + MAX_LANES[rc.road.cls] +
                                ' полос всего — сборка срежет лишние.' : '';
      if (counters.querySelectorAll('b')[0]) {
        const counts = counters.querySelectorAll('b');
        counts[0].textContent = String(rc.model.fwd.length);
        counts[1].textContent = String(rc.model.bwd.length);
      }
    }
    const note = node('div', '', 'warnline');
    body.appendChild(note);
    redrawLanes();

    const row = actions();
    row.appendChild(button('Готово', 'primary', function () { applyLayout(); }));
    row.appendChild(button('Сбросить к карте', 'ghost', function () {
      rc.model = modelFromMap(rc.road);
      rc.source = 'map';
      rc.selected = null;
      renderRoadCard();
    }));
    const spread = node('div', '', 'spread');
    spread.appendChild(node('div', 'Размножить на соседние куски', 'fieldcap'));
    const spreadRow = node('div', '', 'chiprow');
    spreadRow.appendChild(button('На всю улицу', 'chip', function () { applyLayout('street'); }));
    spreadRow.appendChild(button('До перекрёстка', 'chip', function () { applyLayout('segment'); }));
    spreadRow.appendChild(button('В видимой части карты', 'chip', function () { applyLayout('box'); }));
    const neighbours = neighbourLayouts(rc.road, rc.pool);
    const like = button(neighbours.length ? 'Как у соседнего (' + summaryOfLayout(neighbours[0].props) + ')' : 'Как у соседнего',
                        'chip', function () {
      if (!neighbours.length) { return; }
      rc.model = modelFromLayout(neighbours[0].props);
      rc.source = 'draft';
      rc.selected = null;
      renderRoadCard();
      hint('Взята раскладка соседнего куска #' + neighbours[0].id + ' — проверьте и нажмите «Готово».');
    });
    if (!neighbours.length) { like.disabled = true; like.title = 'Рядом нет куска с сохранённой раскладкой'; }
    spreadRow.appendChild(like);
    spread.appendChild(spreadRow);
    spread.appendChild(node('div', 'Куски, нарисованные в обратную сторону, получат «вперёд» и «назад» наоборот — сами.', 'muted'));
    body.appendChild(spread);
  }

  function addHide(step, id) {
    step.hides = [].concat(step.hides || [], id);
  }

  function dropPending(kind, road) {
    for (let i = pending.length - 1; i >= 0; i--) {
      const specs = specsOf(pending[i].spec);
      const hit = specs.some(function (spec) {
        return spec.t === 'edit' && spec.payload.kind === kind && Array.isArray(spec.payload.geom[0]) &&
               sameRoad(spec.payload, road);
      });
      if (hit) { pending.splice(i, 1); }
    }
  }

  function rememberSpot(ll) {
    if (ll && ll.length === 2) { afterSave.push({ lat: ll[1], lon: ll[0], key: '' }); }
  }

  function rememberSegment() {
    const rc = roadCard;
    if (!rc) { return; }
    afterSave.push({ lat: rc.mid[1], lon: rc.mid[0], key: rc.segment ? rc.segment.key : '' });
  }

  function applyLayout(scope) {
    const rc = roadCard;
    const props = layoutProps(rc.model);
    if (!props.fwd && !props.bwd) { hint('Добавьте хотя бы одну полосу.'); return; }
    const road = rc.road;
    const found = rc.found;
    const label = 'Разметка полос · ' + layoutSummary(rc.model);
    const at = middleOf(road.points);
    const legacy = found.legacy.map(withdrawStep);
    let step;
    if (scope) {
      const payload = { lat: at[1], lon: at[0], scope: scope, props: props };
      if (scope === 'box') {
        const b = map.getBounds();
        Object.assign(payload, { south: b.getSouth(), west: b.getWest(), north: b.getNorth(), east: b.getEast() });
      }
      const where = { street: ' — на всю улицу', segment: ' — до перекрёстка', box: ' — в видимой части' };
      const spread = spreadStep(label + where[scope], payload);
      step = legacy.length ? chain(spread.label, legacy.concat([spread])) : spread;
      if (found.layout) { addHide(step, found.layout.id); }
    } else {
      const before = found.layout || null;
      const payload = { kind: 'lane_layout', geom: road.points.map(function (p) { return [p[0], p[1]]; }), raw: at,
                        anchor: road.anchor, fingerprint: rc.snap && rc.snap.fingerprint, props: props,
                        note: '', status: ACCEPTED };
      if (before) { payload.id = before.id; payload.version = before.version; }
      const edit = editStep(label, payload, before);
      if (before) { addHide(edit, before.id); }
      step = legacy.length ? chain(label, legacy.concat([edit])) : edit;
    }
    dropPending('lane_layout', road);
    rememberSegment();
    closeCard();
    stage(step);
    if (scope) { dryRunSpread(step); }
  }

  // Раскладку по кускам делает сервер при сохранении. Чтобы живой вид показал
  // её сразу, спрашиваем у него пробную раскладку (без записи) и кладём её в
  // шаг: вид собирает тайлы с ней, а сохранение идёт обычным путём.
  function dryRunSpread(step) {
    const spread = step.spec && (step.spec.t === 'spread' ? step.spec
      : (step.spec.steps || []).filter(function (s) { return s.t === 'spread'; })[0]);
    if (!spread) { return; }
    post('/api/edit/layout-spread', Object.assign({}, spread.payload, { dry: true })).then(function (answer) {
      if (!answer || answer.error || pending.indexOf(step) < 0) { return; }
      spread.dry = { drafts: answer.drafts || [], hidden: answer.hidden || [] };
      step.preview = [].concat(step.preview || [], spread.dry.drafts.map(function (d) {
        return Object.assign({ label: 'Разметка полос' }, d);
      }));
      hint('Раскладка ляжет на ' + spread.dry.drafts.length + ' кусков' +
           (answer.name ? ' улицы «' + answer.name + '»' : '') + ' — перерисовываю.');
      renderPending();
      liveMark(spread.dry.drafts.map(function (d) { return d.geom; }));
      persistDraft();
    });
  }

  // --- Вкладка «Свойства» --------------------------------------------------------

  function renderPropsTab(body) {
    const rc = roadCard, road = rc.road, attrs = rc.attrs || {};
    body.appendChild(node('div', 'Свойства дороги из OSM можно поправить, не перерисовывая её. Пустое поле — «как на карте».', 'muted'));
    const klass = picker('Класс', CLASSES.map(function (c) { return [c.code, c.name]; }), attrs.cls || road.cls);
    body.appendChild(klass.label);
    const oneway = picker('Движение', [['', 'как на карте (' + (road.oneWay ? 'одностороннее' : 'в обе стороны') + ')'],
                                       ['1', 'одностороннее — по нарисованному направлению'],
                                       ['-1', 'одностороннее — в обратную сторону'],
                                       ['0', 'в обе стороны']],
                          attrs.oneway === undefined ? '' : String(attrs.oneway));
    body.appendChild(oneway.label);
    function triple(caption, key, now) {
      const pick = picker(caption, [['', 'как на карте (' + (now ? 'да' : 'нет') + ')'], ['yes', 'да'], ['no', 'нет']],
                          attrs[key] === undefined ? '' : (attrs[key] ? 'yes' : 'no'));
      body.appendChild(pick.label);
      return pick.input;
    }
    const bridge = triple('Мост', 'bridge', road.level === 1);
    const tunnel = triple('Тоннель', 'tunnel', road.level === -1);
    const surface = picker('Покрытие', [['', 'как на карте (данных нет)'], ['paved', 'асфальт, твёрдое'], ['unpaved', 'грунт']],
                           attrs.surface || '');
    body.appendChild(surface.label);
    const name = field('Название', 'text', attrs.name !== undefined ? attrs.name : (road.name || ''));
    name.input.removeAttribute('min');
    body.appendChild(name.label);
    renderAliases(body);
    body.appendChild(node('div', rc.attrsSource === 'edit' ? 'Открыта сохранённая правка свойств.' :
                          rc.attrsSource === 'draft' ? 'Открыт ваш несохранённый черновик.' : '', 'muted'));
    body.appendChild(node('div', 'Класс и название видны на карте со следующей сборкой; маршруты учтут одностороннее, мост и тоннель после сборки маршрутов (раз в месяц).', 'muted'));
    const row = actions();
    row.appendChild(button('Готово', 'primary', function () {
      const next = {};
      if (parseInt(klass.input.value, 10) !== road.cls || attrs.cls) { next.cls = parseInt(klass.input.value, 10); }
      if (oneway.input.value !== '') { next.oneway = parseInt(oneway.input.value, 10); }
      if (bridge.value !== '') { next.bridge = bridge.value === 'yes'; }
      if (tunnel.value !== '') { next.tunnel = tunnel.value === 'yes'; }
      if (surface.input.value) { next.surface = surface.input.value; }
      if (name.input.value.trim() !== (road.name || '') || attrs.name !== undefined) { next.name = name.input.value.trim(); }
      if (next.name === '') { delete next.name; hint('Название нельзя оставить пустым — оно не изменено.'); }
      if (!Object.keys(next).length) { hint('Ничего не изменено.'); return; }
      const before = rc.found.attrs || null;
      const at = middleOf(road.points);
      const payload = { kind: 'road_attrs', geom: road.points.map(function (p) { return [p[0], p[1]]; }), raw: at,
                        anchor: road.anchor, fingerprint: rc.snap && rc.snap.fingerprint, props: next,
                        note: '', status: ACCEPTED };
      if (before) { payload.id = before.id; payload.version = before.version; }
      const step = editStep('Свойства дороги · ' + attrNames(next), payload, before);
      if (before) { addHide(step, before.id); }
      dropPending('road_attrs', road);
      rememberSegment();
      closeCard();
      stage(step);
    }));
    if (rc.found.attrs) {
      row.appendChild(button('Отменить правку', 'danger', function () {
        const edit = rc.found.attrs;
        closeCard();
        stage(withdrawStep(edit));
      }));
    }
  }

  // Другие и прежние названия улицы: по ним её найдёт поиск, а на карте подпись не меняется.
  function renderAliases(body) {
    const rc = roadCard, road = rc.road;
    const outer = body;
    body = node('div', '', 'aliasbox');
    outer.appendChild(body);
    body.appendChild(node('div', 'Как ещё называют эту улицу — для поиска', 'segname'));
    const mine = (rc.pool || []).filter(function (edit) {
      return edit.kind === 'street_alias' && edit.status !== 3 && sameRoad(edit, road);
    });
    mine.forEach(function (edit) {
      const row = node('div', '', 'aliasrow');
      row.appendChild(node('span', ((edit.props || {}).old ? 'бывш. ' : 'также ') + (edit.props || {}).alias));
      row.appendChild(button('Отменить правку', 'chip ghost', function () { closeCard(); stage(withdrawStep(edit)); }));
      body.appendChild(row);
    });
    const alias = field('Другое или бывшее название', 'text', '');
    alias.input.removeAttribute('min');
    const old = check('Это бывшее название (в поиске будет «бывш.»)', false);
    body.appendChild(alias.label);
    body.appendChild(old.label);
    body.appendChild(button('Добавить для поиска', '', function () {
      const text = alias.input.value.trim();
      const street = (rc.attrs && rc.attrs.name) || road.name || '';
      if (!street) { hint('У дороги нет названия — сначала задайте его выше.'); return; }
      if (!text) { hint('Введите название.'); return; }
      if (text.length > 80) { hint('Название — до 80 знаков.'); return; }
      const at = middleOf(road.points);
      rememberSegment();
      stage(editStep('Название для поиска · ' + text,
                     { kind: 'street_alias', geom: road.points.map(function (p) { return [p[0], p[1]]; }), raw: at,
                       props: { street: street, alias: text, old: !!old.input.checked }, status: ACCEPTED }, null));
      closeCard();
    }));
    body.appendChild(node('div', 'Дойдёт до водителей с обновлением поиска — в течение нескольких часов, без сборки карты.', 'muted'));
  }

  // --- Вкладка «Форма» -----------------------------------------------------------

  function renderShapeTab(body) {
    const rc = roadCard, road = rc.road;
    body.appendChild(node('div', 'Форма и существование дороги: двигать вершины, назвать подпись, убрать с карты.', 'muted'));
    const row = node('div', '', 'chiprow');
    row.appendChild(button('Править вершины', 'chip', function () { startReshape(road); }));
    body.appendChild(row);
    const title = field('Подпись на карте', 'text', road.name || '');
    title.input.removeAttribute('min');
    body.appendChild(title.label);
    const named = actions();
    named.appendChild(button('Назвать', '', function () {
      const text = title.input.value.trim();
      if (!text) { hint('Введите название.'); return; }
      closeCard();
      stage(editStep('Название · ' + text, { kind: 'name', geom: road.points[Math.floor(road.points.length / 2)],
                                             raw: road.points[0], props: { name: text }, status: ACCEPTED }, null));
    }));
    const why = picker('Если убрать — почему', REMOVE_WHYS.map(function (t) { return [t, t]; }), REMOVE_WHYS[0]);
    body.appendChild(why.label);
    const del = actions();
    del.appendChild(button('Убрать дорогу', 'danger', function () {
      closeCard();
      stage(editStep('Убрать: ' + (road.name || className(road.cls)),
                     { kind: 'remove', geom: road.points, raw: road.points[0],
                       props: { why: why.input.value, cls: road.cls }, status: ACCEPTED }, null));
    }));
  }

  // --- Участок: чек-лист, «взять», «проверен» -----------------------------------

  function loadSegment() {
    const rc = roadCard;
    if (!rc) { return Promise.resolve(); }
    const url = '/api/segment?lat=' + rc.mid[1] + '&lon=' + rc.mid[0] + (rc.segment ? '&key=' + rc.segment.key : '');
    return softGet(url).then(function (data) {
      if (roadCard !== rc) { return; }
      if (data.error) { rc.segment = null; rc.segmentError = data.error; }
      else { rc.segment = data; rc.segmentError = ''; }
      renderRoadCard();
    });
  }

  function segmentAct(action, extra) {
    const rc = roadCard;
    if (!rc) { return Promise.resolve(); }
    const body = Object.assign({ lat: rc.mid[1], lon: rc.mid[0], key: rc.segment ? rc.segment.key : '', action: action }, extra || {});
    return post('/api/segment/act', body).then(function (data) {
      if (data.error) { hint(data.error); return null; }
      if (data.houses === undefined && rc.segment) { data.houses = rc.segment.houses; }
      if (roadCard === rc) { rc.segment = data; rc.segmentError = ''; renderRoadCard(); }
      reloadCoverage();
      reloadTodo();
      reloadProgress();
      return data;
    });
  }

  function updateSegmentHighlight() {
    const rc = roadCard;
    if (!rc) { return; }
    const lines = rc.tab === 'segment' && rc.segment ? rc.segment.lines : [rc.road.points];
    setSource('rm-sel', lines.map(function (line) {
      return { type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: line } };
    }));
  }

  function renderSegmentTab(body) {
    const rc = roadCard, seg = rc.segment;
    if (!seg) {
      body.appendChild(node('div', rc.segmentError || 'Считаю участок…', 'muted'));
      if (rc.segmentError) {
        body.appendChild(node('div', 'Чек-лист ведётся для улиц и дорог, а не для дворовых проездов.', 'muted'));
      }
      return;
    }
    body.appendChild(node('div', (seg.name || 'Улица без названия') + ' · ' + seg.length + ' м · ' +
                          (seg.district ? seg.district : 'район не определён'), 'segname'));
    const head = node('div', '', 'segstate ' + seg.state);
    head.appendChild(node('b', SEG_STATE[seg.state][0].toUpperCase() + SEG_STATE[seg.state].slice(1)));
    if (seg.state === 'taken') { head.appendChild(node('span', seg.mine ? ' — у вас, освободится через сутки без работы' : ' — у ' + seg.who)); }
    if (seg.state === 'done') {
      head.appendChild(node('span', ' — ' + seg.doneBy + ', ' + new Date(seg.doneAt * 1000).toLocaleDateString('ru-RU')));
    }
    if (seg.state === 'changed') { head.appendChild(node('span', ' — ' + (seg.reason || 'дорога изменилась'))); }
    body.appendChild(head);
    const list = node('div', '', 'checklist');
    seg.items.forEach(function (item) {
      const row = node('div', '', 'check ' + item.status);
      row.appendChild(node('span', item.status === 'open' ? '○' : '✓', 'mark'));
      const text = node('div', '', 'txt');
      text.appendChild(node('b', item.label));
      text.appendChild(node('span', item.status === 'open' ? (item.why || 'нет данных') : item.why));
      row.appendChild(text);
      if (item.status === 'open') {
        row.appendChild(button('Здесь нет', 'chip', function () { segmentAct('check', { item: item.id }); }));
      } else if (item.status === 'none') {
        row.appendChild(button('Вернуть', 'chip ghost', function () { segmentAct('uncheck', { item: item.id }); }));
      }
      list.appendChild(row);
    });
    body.appendChild(list);
    if (seg.houses) {
      body.appendChild(node('div', 'Домов от нейросети вдоль участка: ' + seg.houses + ' — включите слой «Дома от нейросети».', 'muted'));
    }
    const open = seg.items.filter(function (i) { return i.status === 'open'; });
    const row = actions();
    if (seg.state === 'new' || (seg.state === 'changed' && !seg.mine)) {
      row.appendChild(button('Взять участок', 'primary', function () { segmentAct(seg.state === 'changed' ? 'reopen' : 'take'); }));
    } else if (seg.state === 'taken' && seg.mine) {
      row.appendChild(button('Участок проверен', seg.complete ? 'primary' : '', function () {
        if (!seg.complete) { hint('Закройте все пункты: данными или кнопкой «Здесь нет».'); return; }
        segmentAct('done');
      }));
      row.appendChild(button('Отдать участок', 'ghost', function () { segmentAct('release'); }));
    } else if (seg.state === 'done' || seg.state === 'changed') {
      row.appendChild(button('Открыть заново', '', function () { segmentAct('reopen'); }));
    }
    if (open.length > 1 && seg.state !== 'done') {
      row.appendChild(button('Остальное — «здесь нет»', 'ghost', function () {
        if (!window.confirm('Отметить «здесь этого нет» у пунктов: ' + open.map(function (i) { return i.label.toLowerCase(); }).join(', ') + '?')) { return; }
        open.reduce(function (promise, item) {
          return promise.then(function () { return segmentAct('check', { item: item.id }); });
        }, Promise.resolve());
      }));
    }
    if (seg.state === 'taken' && !seg.mine) {
      body.appendChild(node('div', 'Участок занят: ' + seg.who + ' — он освободится, если тот не вернётся за сутки.', 'muted'));
    }
    if (seg.state === 'new') {
      body.appendChild(node('div', 'Когда вы сохраните правку на этой дороге, участок автоматически станет «в работе» у вас, а проверенным — как только закрыты все пункты.', 'muted'));
    }
  }

  // После сохранения: участки правок — «взять» и, если закрыто всё, «проверен».
  // Закрыто всё — но «проверен» говорит человек, а не данные OSM: предлагаем одной кнопкой.
  function offerSegmentDone(ready) {
    if (!ready || !ready.length) { return; }
    const first = ready[0];
    const items = [['Вернуть', undoSaved], ['Участок проверен', function () {
      hideToast();
      post('/api/segment/act', { action: 'done', lat: first.lat, lon: first.lon, key: first.key }).then(function (data) {
        hint(data.error ? data.error : 'Участок «' + (data.name || 'без названия') + '» отмечен проверенным.');
        if (roadCard && data.key && roadCard.segment && roadCard.segment.key === data.key) { roadCard.segment = data; renderRoadCard(); }
        reloadCoverage();
        reloadTodo();
        reloadProgress();
      });
    }]];
    showToast((savedText ? savedText + ' · ' : '') + 'участок «' + (first.name || 'без названия') + '»: все пункты закрыты', items);
    clearTimeout(toastTimer);
    toastTimer = setTimeout(hideToast, 15000);
  }

  function runAfterSave() {
    const tasks = afterSave.splice(0);
    const seen = {};
    const ready = [];
    return tasks.reduce(function (promise, task) {
      const mark = task.key || (task.lat + ',' + task.lon);
      if (seen[mark]) { return promise; }
      seen[mark] = true;
      return promise.then(function () {
        const spot = { lat: task.lat, lon: task.lon, key: task.key };
        // Сначала смотрим, в каком состоянии участок: брать нужно только свободный.
        return post('/api/segment/act', Object.assign({ action: 'sync' }, spot)).then(function (data) {
          const free = data && !data.error && (data.state === 'new' || data.state === 'changed');
          return free ? post('/api/segment/act', Object.assign({ action: 'take' }, spot)) : data;
        }).then(function (data) {
          if (!data || data.error) { return null; }
          if (data && data.complete && data.state === 'taken' && data.mine) {
            ready.push({ lat: task.lat, lon: task.lon, key: data.key, name: data.name });
          }
          if (roadCard && data && data.key && roadCard.segment && roadCard.segment.key === data.key) {
            data.houses = roadCard.segment.houses;
            roadCard.segment = data;
            renderRoadCard();
          }
        });
      });
    }, Promise.resolve()).then(function () { reloadCoverage(); reloadTodo(); reloadProgress(); return ready; });
  }

  // --- Слой «Участки» и счёт по району ------------------------------------------

  function coverageOn() { return !!(els.lyrCover && els.lyrCover.checked); }

  function renderCoverage() {
    setSource('rm-cover', coverageOn() ? coverage.map(function (seg) {
      return { type: 'Feature', properties: { colour: SEG_COLOURS[seg.state] || '#8a8f98', state: seg.state, key: seg.key },
               geometry: { type: 'MultiLineString', coordinates: seg.lines } };
    }) : []);
  }

  function reloadCoverage() {
    if (!map || !coverageOn() || map.getZoom() < TODO_MIN_ZOOM) { coverage = []; renderCoverage(); return Promise.resolve(); }
    return softGet('/api/segments' + boxQuery(frameBox(0))).then(function (data) {
      if (data.error) { hint(data.error); return; }
      coverage = data.segments || [];
      renderCoverage();
      const counts = data.counts || {};
      if (els.coverSum) {
        els.coverSum.textContent = coverage.length || counts.new ? 'проверено ' + (counts.done || 0) + ' · в работе ' + (counts.taken || 0) +
          ' · изменились ' + (counts.changed || 0) + ' · не смотрели ' + (counts.new || 0) : '';
      }
    });
  }

  let progressTimer = null;
  let progressTries = 0;
  let progressSeq = 0;

  function reloadProgress(keep) {
    clearTimeout(progressTimer);
    if (!map || !els.progress) { return; }
    if (map.getZoom() < 13) { els.progress.hidden = true; return; }
    if (!keep) { progressTries = 0; }
    const c = map.getCenter();
    const seq = ++progressSeq;
    softGet('/api/segments/progress?lat=' + c.lat.toFixed(5) + '&lon=' + c.lng.toFixed(5)).then(function (data) {
      if (seq !== progressSeq) { return; }
      if (data.error || !map) { els.progress.hidden = true; return; }
      els.progress.hidden = false;
      els.progress.innerHTML = '';
      const name = data.district || data.city;
      if (!name) { els.progress.hidden = true; return; }
      const total = data.total || 0;
      const done = data.done || 0;
      const line = node('div', '', 'progline');
      line.appendChild(node('b', name + ': '));
      line.appendChild(document.createTextNode('проверено ' + done + (total ? ' из ' + total : '') + (data.pending ? ' (считаю участки…)' : '')));
      els.progress.appendChild(line);
      const bar = node('div', '', 'progbar');
      const fill = node('span');
      fill.style.width = (total ? Math.min(100, Math.round(done * 100 / total)) : 0) + '%';
      bar.appendChild(fill);
      els.progress.appendChild(bar);
      if (data.city && data.district && data.cityTotal) {
        els.progress.appendChild(node('div', data.city + ': ' + data.cityDone + ' из ' + data.cityTotal, 'muted progcity'));
      }
      if (data.pending && progressTries < 30) {
        progressTries += 1;
        progressTimer = setTimeout(function () { reloadProgress(true); }, 1500);
      }
    });
  }


  // --- Нарисованное сборкой: скрыть, сдвинуть; контуры OSM: убрать -------------

  const GENERATED_LAYERS = { 'radar-signal-icon': 'light', 'radar-zebra': 'crossing', 'radar-stop-line': 'stop_line' };
  const GENERATED_NAMES = { light: 'Значок светофора', crossing: 'Зебра', stop_line: 'Стоп-линия' };
  const GENERATED_CODE = { light: 1, crossing: 5, stop_line: 3 };

  const ATTR_WORDS = { cls: 'класс', oneway: 'движение', bridge: 'мост', tunnel: 'тоннель', surface: 'покрытие', name: 'название' };

  function attrNames(props) {
    return Object.keys(props || {}).filter(function (k) { return ATTR_WORDS[k]; }).map(function (k) { return ATTR_WORDS[k]; }).join(', ');
  }

  function hideGeneratedStep(what, at, label) {
    return editStep(label || ('Скрыть нарисованное сборкой: ' + GENERATED_NAMES[what].toLowerCase()),
                    { kind: 'hide_generated', geom: at, raw: at, props: { what: what }, status: ACCEPTED }, null);
  }

  function areaHideStep(what, at) {
    const words = what === 'island' ? 'островок' : 'дом';
    return editStep('Скрыть ' + words + ' из OSM', { kind: 'area_hide', geom: at, raw: at,
                                                      props: { what: what }, status: ACCEPTED }, null);
  }

  function contourAt(point) {
    const island = featureAt(point, ['radar-island-hatch', 'radar-median'], 3);
    if (island) { return 'island'; }
    const house = featureAt(point, ['building-3d', 'building-flat'], 2);
    return house ? 'building' : null;
  }

  // --- Адреса и места (этап 4 плана 14.12) ------------------------------------
  //
  // «Адрес» — щелчок по дому: улица из ближайших, номер, вход отдельной
  // меткой. «Место» — заведение: добавить, сдвинуть, переименовать, сменить вид,
  // убрать, другие и прежние названия. Всё это правки поиска: до телефонов они
  // доезжают заплаткой за часы (канал «Адреса и места» в «Выкатке»), а полная
  // сборка карты вбирает их потом.

  const VENUE_KINDS = [[1, 'АЗС'], [2, 'Парковка'], [3, 'Мойка'], [4, 'Автосервис'], [5, 'Шиномонтаж'],
                       [6, 'Зарядка'], [7, 'Еда'], [8, 'Аптека'], [9, 'Банкомат'], [10, 'Супермаркет'],
                       [11, 'Гостиница'], [12, 'Метан'], [13, 'Пропан'], [14, 'Метро'], [15, 'Местность, район'],
                       [16, 'ТЦ'], [17, 'Базар'], [18, 'Больница'], [19, 'Вуз'], [20, 'Госучреждение'],
                       [21, 'Вокзал'], [22, 'Аэропорт'], [23, 'Мечеть, храм']];
  const VENUE_WORDS = {};
  VENUE_KINDS.forEach(function (pair) { VENUE_WORDS[pair[0]] = pair[1]; });
  const VENUE_OPS = { add: 'новое место', move: 'сдвинуть место', rename: 'переименовать место',
                      remove: 'убрать место', kind: 'сменить вид места' };
  const HINT_NAMES = { uturn: 'Разворот?', no_left: 'Налево нельзя?', shifted: 'Дорога смещена?',
                       no_road: 'Дороги нет?', no_traffic: 'Проезда нет?' };
  const HINT_COLOURS = { uturn: '#0d9488', no_left: '#0d9488', shifted: '#c026d3', no_road: '#c026d3',
                         no_traffic: '#c026d3' };

  let venuesInFrame = [];
  let housesInFrame = [];
  let hintsInFrame = [];
  let missGroups = [];
  let densityCells = [];
  let cardMarkers = [];        // метки внутри карточки адреса или места: вход, положение

  function words(text) {
    return (text || '').split(/[,;\n]/).map(function (t) { return t.trim(); }).filter(Boolean);
  }

  function clearCardMarkers() {
    cardMarkers.forEach(function (marker) { marker.remove(); });
    cardMarkers = [];
  }

  // Метка, которую тянут прямо на карте: вход в дом, новое место заведения.
  function dragMarker(cls, at, title, onMove) {
    const element = node('div', '', 'handle ' + cls);
    element.title = title;
    element.addEventListener('click', function (e) { e.stopPropagation(); });
    const marker = new maplibregl.Marker({ element: element, draggable: true }).setLngLat(at).addTo(map);
    marker.on('dragend', function () { const ll = marker.getLngLat(); onMove([ll.lng, ll.lat]); });
    cardMarkers.push(marker);
    return marker;
  }

  // Центр дома под щелчком: здание подложки или свой нарисованный дом.
  function buildingCentre(pixel) {
    const found = map.queryRenderedFeatures([[pixel.x - 2, pixel.y - 2], [pixel.x + 2, pixel.y + 2]]);
    for (let i = 0; i < found.length; i += 1) {
      const feature = found[i], id = (feature.layer && feature.layer.id) || '';
      if (id === 'rm-areas-fill' && feature.properties && known[feature.properties.id] &&
          (known[feature.properties.id].props || {}).area === HOUSE_AREA) {
        return centroid(known[feature.properties.id].geom);
      }
      if (id.indexOf('rm-') === 0 || !/building|house/.test(id)) { continue; }
      const g = feature.geometry;
      const ring = g.type === 'Polygon' ? g.coordinates[0] : (g.type === 'MultiPolygon' ? g.coordinates[0][0] : null);
      if (ring && ring.length >= 4) { return centroid(ring.slice(0, -1)); }
    }
    return null;
  }

  function placeAddress(ll, pixel, prefill, miss) {
    const house = pixel ? buildingCentre(pixel) : null;
    const spot = house || ll;
    get('/api/address/near?lat=' + spot[1].toFixed(6) + '&lon=' + spot[0].toFixed(6) +
        (prefill && prefill.street ? '&q=' + encodeURIComponent(prefill.street) : '')).then(function (near) {
      if (!near || near.aborted) { return; }
      showAddressCard({ spot: spot, raw: ll, near: near, prefill: prefill || null, house: !!house, miss: miss || null });
    });
  }

  function showAddressCard(opts) {
    const edit = opts.edit || null;
    const props = edit ? (edit.props || {}) : {};
    const near = opts.near || {};
    const existing = near.existing || null;
    const want = opts.prefill || {};
    const spot = opts.spot;
    closeCard();
    openCard('Адрес дома' + (edit ? ' · #' + edit.id : ''),
             existing ? 'сейчас у дома: ' + existing.street + ', ' + existing.house : 'у дома адреса нет в файлах поиска');
    current = { addressCard: true, kind: 'address', geom: spot, raw: opts.raw || spot, props: props, note: '',
                id: edit ? edit.id : undefined, version: edit ? edit.version : undefined };
    if (edit) { addPipeline(edit); }
    const names = (near.streets || []).map(function (s) { return s.name; });
    const initial = props.street || (want.street && near.match) || want.street || (existing && existing.street) || names[0] || '__other';
    const options = names.map(function (n, i) {
      return [n, n + ' · ' + Math.round(near.streets[i].meters) + ' м'];
    });
    if (initial !== '__other' && names.indexOf(initial) < 0) { options.unshift([initial, initial]); }
    options.push(['__other', 'другая улица…']);
    const street = picker('Улица (ближайшие)', options, initial);
    const other = field('Название улицы', 'text', '');
    other.label.hidden = street.input.value !== '__other';
    const number = field('Номер дома', 'text', props.number || want.number || (existing && existing.house) || '');
    els.card.appendChild(street.label);
    els.card.appendChild(other.label);
    els.card.appendChild(number.label);
    const ask = field('Проверить: как найдёт водитель', 'text', '');
    els.card.appendChild(ask.label);
    const verdict = node('div', '', 'probe muted');
    els.card.appendChild(verdict);
    const entranceBox = check('Вход отдельной точкой — подъезд или въезд (маршрут поведёт к ней)', !!props.entrance);
    els.card.appendChild(entranceBox.label);
    let entrance = props.entrance ? [props.entrance[1], props.entrance[0]] : null;
    function syncEntrance() {
      clearCardMarkers();
      if (!entranceBox.input.checked) { return; }
      if (!entrance) { entrance = offsetPoint(spot, 90, 8); }
      dragMarker('pin', entrance, 'Вход: потяните на подъезд или въезд', function (to) { entrance = to; });
    }
    entranceBox.input.addEventListener('change', syncEntrance);
    syncEntrance();
    els.card.appendChild(node('div', 'Красная точка — вход: маршрут приведёт к ней, а не к середине крыши.', 'muted'));
    function streetName() {
      return street.input.value === '__other' ? other.input.value.trim() : street.input.value;
    }
    let probeTimer = null;
    let askTouched = false;
    function probe() {
      const name = streetName(), num = number.input.value.trim();
      if (!askTouched) { ask.input.value = (name + ' ' + num).trim(); }
      verdict.className = 'probe muted';
      if (!name || !num || !ask.input.value.trim()) { verdict.textContent = ''; return; }
      clearTimeout(probeTimer);
      probeTimer = setTimeout(function () {
        get('/api/address/probe?q=' + encodeURIComponent(ask.input.value.trim()) + '&street=' + encodeURIComponent(name) +
            '&number=' + encodeURIComponent(num) + '&lat=' + spot[1].toFixed(6) + '&lon=' + spot[0].toFixed(6))
          .then(function (data) {
            if (!data || data.aborted || typeof data.found !== 'boolean') { return; }
            const others = (data.others || []).map(function (o) { return o.street + ', ' + o.house; });
            verdict.className = 'probe ' + (data.found ? 'ok' : 'bad');
            verdict.textContent = (data.found ? '✓ Найдётся по запросу «' : '✗ Не найдётся по запросу «') +
              ask.input.value.trim() + '»' + (others.length ? ' · откликнутся ещё: ' + others.join('; ') : '');
          });
      }, 350);
    }
    street.input.addEventListener('change', function () { other.label.hidden = street.input.value !== '__other'; probe(); });
    number.input.addEventListener('input', probe);
    other.input.addEventListener('input', probe);
    ask.input.addEventListener('input', function () { askTouched = true; probe(); });
    probe();
    function submit() {
      const name = streetName(), num = number.input.value.trim();
      if (!name) { hint('Укажите улицу.'); return; }
      if (!num) { hint('Укажите номер дома.'); return; }
      if (name.length > 80 || num.length > 12) { hint('Улица — до 80 знаков, номер — до 12.'); return; }
      const next = { street: name, number: num };
      if (entranceBox.input.checked && entrance) { next.entrance = [entrance[1], entrance[0]]; }
      const before = edit ? known[edit.id] : null;
      const payload = { kind: 'address', geom: spot, raw: opts.raw || spot, props: next, note: '', status: ACCEPTED };
      if (before) { payload.id = before.id; payload.version = before.version; }
      const step = editStep('Адрес · ' + name + ' ' + num, payload, before);
      if (before) { step.hides = before.id; }
      attachMiss(step, opts.miss);
      const warnings = [];
      if (!edit && existing && existing.street === name && String(existing.house) === num) {
        warnings.push('У этого дома уже такой адрес в файлах поиска — правка ничего не изменит.');
      }
      closeCard();
      stageChecked(step, warnings);
    }
    const row = actions();
    row.appendChild(button('Готово', 'primary', submit));
    if (edit) {
      row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(known[edit.id])); closeCard(); }));
    }
    row.appendChild(button('Отмена', 'ghost', closeCard));
    els.card.appendChild(node('div', 'Дойдёт до водителей с обновлением поиска — в течение нескольких часов, без сборки карты.', 'muted'));
  }

  // --- Места ----------------------------------------------------------------

  function placeVenue(ll) {
    showVenueCard({ at: ll });
  }

  function showVenueCard(opts) {
    const edit = opts.edit || null;
    const props = edit ? (edit.props || {}) : {};
    const venue = opts.venue || null;       // место из файлов поиска
    closeCard();
    const op = props.op || (venue ? 'file' : 'add');
    const title = venue ? (venue.name || venue.kindName) : (edit ? (VENUE_OPS[op] || 'Место') : 'Новое место');
    openCard(title + (edit ? ' · #' + edit.id : ''),
             venue ? 'место из файлов поиска · ' + (venue.kindName || kindWord(venue.kind)) :
             (edit ? VENUE_OPS[op] : 'добавится в поиск у водителей'));
    current = { venueCard: true, kind: 'venue', geom: opts.at, raw: opts.at, props: props, note: '',
                id: edit ? edit.id : undefined, version: edit ? edit.version : undefined };
    if (edit) { addPipeline(edit); }
    // Правка не-«add» редактируется только снятием: она описывает одно действие над местом из файла.
    if (edit && op !== 'add') {
      els.card.appendChild(node('div', (props.name ? 'Название: ' + props.name + '. ' : '') +
                                (props.kind ? 'Вид: ' + kindWord(props.kind) + '. ' : '') +
                                'Чтобы изменить решение — отмените правку и откройте место заново.', 'muted'));
      const row = actions();
      row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(known[edit.id])); closeCard(); }));
      row.appendChild(button('Закрыть', 'ghost', closeCard));
      return;
    }
    const startName = edit ? props.name : (venue ? venue.name : (opts.prefillName || ''));
    const name = field('Название', 'text', startName || '');
    const kind = picker('Вид', VENUE_KINDS, edit ? props.kind : (venue ? venue.kind : 7));
    const alts = field('Другие названия (через запятую)', 'text', ((edit ? props.alts : (venue && venue.alts)) || []).join(', '));
    const olds = field('Прежние названия — «бывш.» (через запятую)', 'text', ((edit ? props.olds : (venue && venue.olds)) || []).join(', '));
    [name, kind, alts, olds].forEach(function (f) { els.card.appendChild(f.label); });
    let at = opts.at;
    dragMarker('move', at, 'Положение места: потяните', function (to) { at = to; });
    els.card.appendChild(node('div', 'Синяя точка — положение места: потяните, если оно стоит не там.', 'muted'));
    const probe = node('div', '', 'probe muted');
    els.card.appendChild(probe);
    let probeTimer = null;
    function showProbe() {
      clearTimeout(probeTimer);
      probeTimer = setTimeout(function () {
        const text = name.input.value.trim();
        if (!text) { probe.textContent = ''; return; }
        get('/api/address?q=' + encodeURIComponent(text) + '&lat=' + at[1].toFixed(5) + '&lon=' + at[0].toFixed(5)).then(function (data) {
          if (!data || data.aborted || !Array.isArray(data.venues)) { return; }
          probe.textContent = data.venues.length
            ? 'Сейчас по этому названию находится: ' + data.venues.map(function (v) { return v.title; }).join('; ')
            : 'По этому названию сейчас ничего не находится.';
        });
      }, 400);
    }
    name.input.addEventListener('input', showProbe);
    function read() {
      return { name: name.input.value.trim(), kind: parseInt(kind.input.value, 10),
               alts: words(alts.input.value), olds: words(olds.input.value) };
    }
    function bad(v) {
      if (!v.name && v.kind !== 2) { return 'Укажите название (у парковки оно необязательно).'; }
      if (v.name.length > 100) { return 'Название — до 100 знаков.'; }
      return '';
    }
    function submitNew() {
      const v = read(), problemText = bad(v);
      if (problemText) { hint(problemText); return; }
      const before = edit ? known[edit.id] : null;
      const payload = { kind: 'venue', geom: at, raw: at, status: ACCEPTED, note: '',
                        props: { op: 'add', kind: v.kind, name: v.name, alts: v.alts, olds: v.olds } };
      if (before) { payload.id = before.id; payload.version = before.version; }
      const step = editStep('Место · ' + (v.name || kindWord(v.kind)), payload, before);
      if (before) { step.hides = before.id; }
      attachMiss(step, opts.miss);
      closeCard();
      stage(step);
    }
    // Место из файла: каждое изменение — своя правка по отпечатку места. Порядок
    // важен: название и вид ищут место по старому положению, сдвиг — последним.
    function submitExisting() {
      const v = read(), problemText = bad(v);
      if (problemText) { hint(problemText); return; }
      const steps = [];
      function edit_(opName, extra, label, geom) {
        steps.push(editStep(label, { kind: 'venue', geom: geom || [venue.lon, venue.lat], raw: geom || [venue.lon, venue.lat],
                                     status: ACCEPTED, note: '',
                                     props: Object.assign({ op: opName, ref: venue.ref, alts: v.alts, olds: v.olds }, extra) }, null));
      }
      const renamed = v.name !== (venue.name || '') || v.alts.join('|') !== (venue.alts || []).join('|') ||
                      v.olds.join('|') !== (venue.olds || []).join('|');
      if (renamed) { edit_('rename', { name: v.name || venue.name }, 'Место · ' + (v.name || venue.name)); }
      if (v.kind !== venue.kind) { edit_('kind', { kind: v.kind }, 'Вид места · ' + kindWord(v.kind)); }
      if (metersApart(at, [venue.lon, venue.lat]) > 1) { edit_('move', {}, 'Сдвинуть место · ' + (v.name || venue.name), at); }
      if (!steps.length) { hint('Ничего не изменено.'); return; }
      closeCard();
      stage(steps.length > 1 ? chain('Место · ' + (v.name || venue.name), steps) : steps[0]);
    }
    const row = actions();
    if (venue) {
      row.appendChild(button('Готово', 'primary', submitExisting));
      row.appendChild(button('Убрать место', 'danger', function () {
        const step = editStep('Убрать место · ' + (venue.name || venue.kindName),
                              { kind: 'venue', geom: [venue.lon, venue.lat], raw: [venue.lon, venue.lat], status: ACCEPTED,
                                note: '', props: { op: 'remove', ref: venue.ref, alts: [], olds: [] } }, null);
        closeCard();
        stage(step);
      }));
    } else {
      row.appendChild(button('Готово', 'primary', submitNew));
      if (edit) { row.appendChild(button('Отменить правку', 'danger', function () { stage(withdrawStep(known[edit.id])); closeCard(); })); }
    }
    row.appendChild(button('Отмена', 'ghost', closeCard));
    els.card.appendChild(node('div', 'Дойдёт до водителей с обновлением поиска — в течение нескольких часов, без сборки карты.', 'muted'));
    showProbe();
  }

  function kindWord(code) { return VENUE_WORDS[code] || ('вид ' + code); }

  // --- Слои: места, номера домов, подсказки, «Где ездят» ---------------------

  function placesOn() { return !els.lyrPlaces || els.lyrPlaces.checked; }
  function hintsOn() { return !els.lyrHints || els.lyrHints.checked; }
  function densOn() { return !!(els.lyrDens && els.lyrDens.checked); }

  function renderPlaces() {
    setSource('rm-venues', placesOn() ? venuesInFrame.map(function (v, index) {
      return { type: 'Feature', properties: { index: index, label: v.name || v.kindName },
               geometry: { type: 'Point', coordinates: [v.lon, v.lat] } };
    }) : []);
    setSource('rm-houses', placesOn() ? housesInFrame.map(function (h) {
      return { type: 'Feature', properties: { label: String(h.house) },
               geometry: { type: 'Point', coordinates: [h.lon, h.lat] } };
    }) : []);
  }

  function renderHints() {
    const list = hintsOn() ? hintsInFrame : [];
    setSource('rm-hints', list.map(function (h, index) {
      return { type: 'Feature', properties: { index: index, colour: HINT_COLOURS[h.kind] || '#0d9488', label: HINT_NAMES[h.kind] || '' },
               geometry: { type: 'Point', coordinates: h.point } };
    }));
    setSource('rm-hintlines', list.filter(function (h) { return h.line && h.line.length > 1; }).map(function (h) {
      return { type: 'Feature', properties: { colour: HINT_COLOURS[h.kind] || '#c026d3' },
               geometry: { type: 'LineString', coordinates: h.line } };
    }));
  }

  function renderDensity() {
    setSource('rm-dens', densOn() ? densityCells.map(function (c) {
      return { type: 'Feature', properties: { w: c[2] }, geometry: { type: 'Point', coordinates: [c[1], c[0]] } };
    }) : []);
  }

  function loadPlaces(box, signal) {
    if (!placesOn() || map.getZoom() < 16) {
      venuesInFrame = [];
      housesInFrame = [];
      renderPlaces();
      return;
    }
    get('/api/venues' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      venuesInFrame = data.venues || [];
      renderPlaces();
    });
    if (map.getZoom() >= 18) {
      get('/api/houses' + boxQuery(box), signal).then(function (data) {
        if (!data || data.aborted) { return; }
        housesInFrame = data.houses || [];
        renderPlaces();
      });
    } else {
      housesInFrame = [];
      renderPlaces();
    }
  }

  function loadHints(box, signal) {
    if (!hintsOn() || map.getZoom() < 14) { hintsInFrame = []; renderHints(); return; }
    get('/api/hints' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      hintsInFrame = (data.movements || []).concat(data.density || []);
      renderHints();
    });
  }

  function loadDensity(box, signal) {
    if (!densOn()) { densityCells = []; renderDensity(); setText(els.densSum, ''); return; }
    if (map.getZoom() < 15) {
      densityCells = [];
      renderDensity();
      setText(els.densSum, 'Плотность видна при приближении до улиц — приблизьте карту.');
      return;
    }
    get('/api/density' + boxQuery(box), signal).then(function (data) {
      if (!data || data.aborted) { return; }
      densityCells = data.cells || [];
      renderDensity();
      setText(els.densSum, densityCells.length ? 'Участков с проездами: ' + densityCells.length +
              (data.skipped ? ' · место большое, показана часть' : '')
              : 'Здесь за 30 дней проездов не набралось — или данных о проездах здесь пока нет.');
    });
  }

  function setText(element, text) { if (element) { element.textContent = text || ''; } }

  function onPlacesToggle() { reloadPlacesNow(); }
  function reloadPlacesNow() {
    if (!map) { return; }
    const box = frameBox(0.2);
    loadPlaces(box);
    loadHints(box);
    loadDensity(box);
  }

  function onDensToggle() {
    reloadPlacesNow();
    hint(densOn() ? 'Где ездят: чем плотнее синий — тем больше проездов за 30 дней. Видно при приближении до улиц.'
                  : 'Слой «Где ездят» выключен.');
  }

  function toggleDensity() {
    if (!els.lyrDens) { return; }
    els.lyrDens.checked = !els.lyrDens.checked;
    onDensToggle();
  }

  // --- Подсказки по трекам (этап 7) --------------------------------------------
  //
  // Подсказка — не данные: машина предлагает, человек принимает щелчком, принятое
  // становится обычной правкой и проходит те же проверки. Отказ запоминается.

  function rejectHint(h, then) {
    post('/api/hint/decide', { key: h.key, kind: h.kind, verdict: 'rejected' }).then(function (data) {
      if (data && data.error) { hint(data.error); return; }
      hint('Больше не предлагаем: ' + h.text);
      hintsInFrame = hintsInFrame.filter(function (x) { return x.key !== h.key; });
      queue = queue.filter(function (x) { return !(x.hint && x.hint.key === h.key); });
      renderHints();
      renderTodo();
      if (then) { then(); }
    });
  }

  // Подпись под карточкой: откуда подсказка и «не предлагать».
  function hintFooter(h) {
    const box = node('div', '', 'hintfoot');
    box.appendChild(node('div', 'Подсказка по трекам: ' + h.text + '. Предложение машины — проверьте глазами.', 'muted'));
    const row = node('div', '', 'acts');
    row.appendChild(button('Не предлагать больше', 'ghost', function () { rejectHint(h, closeCard); }));
    box.appendChild(row);
    els.card.appendChild(box);
  }

  // Карточка появляется асинхронно (после ответа сервера): ждём её и дописываем подвал.
  function withCard(fn) {
    let tries = 0;
    const timer = setInterval(function () {
      tries += 1;
      if (!els.card.hidden && els.card.querySelector('h3') && current) { clearInterval(timer); fn(); return; }
      if (tries > 25) { clearInterval(timer); }
    }, 160);
  }

  // Инструмент нужен был только чтобы открыть карточку: дальше карта снова в режиме выбора.
  function quietSelect() {
    tool = 'select';
    document.querySelectorAll('.ri').forEach(function (b) { b.classList.toggle('on', b.getAttribute('data-tool') === 'select'); });
  }

  function openHint(h) {
    walking = true;
    clearTimeout(walkTimer);
    walkTimer = setTimeout(function () { walking = false; }, 1200);
    map.jumpTo({ center: h.point, zoom: Math.max(map.getZoom(), 18) });
    setTimeout(function () { runHint(h); }, 450);
  }

  function runHint(h) {
    closeCard();
    if (h.kind === 'uturn') {
      setTool('u_turn');
      place(h.point, null);
      withCard(function () { quietSelect(); hintFooter(h); });
      return;
    }
    if (h.kind === 'no_left') {
      setTool('turn_ban');
      placeRoute(h.point, h);
      withCard(function () { quietSelect(); hintFooter(h); });
      return;
    }
    snapAt(h.point).then(function (snap) {
      const road = (snap.candidates || [])[0];
      if (h.kind === 'shifted') {
        if (!road) { hint('Дорога под подсказкой не нашлась — сдвиньте карту.'); return; }
        setTool('select');
        startReshape(road);
        const proposed = proposedAxis(road.points, h.line);
        drawing.points = proposed;
        drawing.joins = proposed.map(function () { return []; });
        renderDrawing();
        hint('Предложена ось по трекам (' + h.text + '). Проверьте вершины и нажмите Enter.', true);
        hintFooter(h);
        return;
      }
      if (h.kind === 'no_road') {
        setTool('road:6');
        const pts = h.line.map(function (p) { return [p[0], p[1]]; });
        drawing.points = pts;
        drawing.joins = pts.map(function () { return []; });
        renderDrawing();
        hint('Предложена жилая дорога по трекам (' + h.text + '). Поправьте и нажмите Enter.', true);
        if (els.card.hidden) { openCard('Дорога по трекам', h.text); }
        hintFooter(h);
        return;
      }
      showNoTrafficCard(h, road, snap);
    });
  }

  // Участок, который сборщик нашёл по трекам, подставляется в ось дороги вместо
  // её вершин между концами участка.
  function proposedAxis(road, line) {
    if (!line || line.length < 2) { return road.map(function (p) { return [p[0], p[1]]; }); }
    function nearest(point) {
      let best = 0, bestMeters = Infinity;
      road.forEach(function (p, i) {
        const meters = metersApart(p, point);
        if (meters < bestMeters) { best = i; bestMeters = meters; }
      });
      return best;
    }
    let first = nearest(line[0]), last = nearest(line[line.length - 1]);
    let axis = line;
    if (first > last) { const t = first; first = last; last = t; axis = line.slice().reverse(); }
    if (first === last) { return line.map(function (p) { return [p[0], p[1]]; }); }
    return road.slice(0, first).concat(axis, road.slice(last + 1)).map(function (p) { return [p[0], p[1]]; });
  }

  function showNoTrafficCard(h, road, snap) {
    openCard('Проезда нет?', h.text);
    els.card.appendChild(node('div', 'Дорога есть на карте, а по трекам водителей по ней не ездили, хотя вокруг поток. '
                              + 'Проверьте на панораме: если проезд закрыт — уберите дорогу или поставьте шлагбаум. '
                              + 'Если проезд есть — «Проезд есть».', 'muted'));
    setSource('rm-sel', road ? [{ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: road.points } }] : []);
    const why = picker('Если убрать — почему', REMOVE_WHYS.map(function (t) { return [t, t]; }), REMOVE_WHYS[1]);
    els.card.appendChild(why.label);
    const row = actions();
    row.appendChild(button('Убрать дорогу', 'danger', function () {
      if (!road) { hint('Дорога под подсказкой не нашлась.'); return; }
      closeCard();
      stage(editStep('Убрать: ' + (road.name || className(road.cls)),
                     { kind: 'remove', geom: road.points, raw: road.points[0],
                       props: { why: why.input.value, cls: road.cls }, status: ACCEPTED }, null));
    }));
    row.appendChild(button('Поставить шлагбаум', '', function () { closeCard(); placePoint(h.point, 7); }));
    row.appendChild(button('Проезд есть', 'ghost', function () { rejectHint(h, closeCard); }));
    row.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  // --- Очередь «Адреса»: что искали водители и не нашли -------------------------

  function missRows(list) {
    return (list || []).map(function (g) {
      return { group: 'miss', title: g.text, help: 'искали ' + g.count + ' раз, ' + g.days + ' дн. · последний раз ' + g.last_day,
               point: g.center, miss: g };
    });
  }

  function decideMiss(g, verdict, text) {
    post('/api/hint/decide', { key: g.key, kind: 'miss', verdict: verdict }).then(function (data) {
      if (data && data.error) { hint(data.error); return; }
      hint(text);
      queue = queue.filter(function (x) { return !(x.miss && x.miss.key === g.key); });
      closeCard();
      renderTodo();
    });
  }

  function showMissCard(g) {
    closeCard();
    openCard('«' + g.text + '»', 'искали ' + g.count + ' раз за ' + g.days + ' дн.');
    els.card.appendChild(node('div', 'Водители искали это и не нашли. Найдите точку и добавьте дом или место — '
                              + 'или скажите, что запрос не про адрес.', 'muted'));
    const list = node('div', '', 'misslist');
    els.card.appendChild(list);
    const row = actions();
    row.appendChild(button('Найти точку', 'primary', function () {
      list.innerHTML = '';
      list.appendChild(node('div', 'Ищу…', 'muted'));
      get('/api/geocode?q=' + encodeURIComponent(g.text) + '&' + boxQuery(g.box).slice(1)).then(function (data) {
        list.innerHTML = '';
        const places = (data && data.places) || [];
        if (!places.length) { list.appendChild(node('div', 'Геокодер ничего не нашёл. Найдите дом на карте сами и поставьте адрес инструментом «Адрес».', 'muted')); return; }
        places.slice(0, 5).forEach(function (place) {
          const box = node('div', '', 'missplace');
          box.appendChild(node('b', place.title));
          const acts = node('div', '', 'acts');
          acts.appendChild(button('Показать', 'ghost', function () { map.jumpTo({ center: [place.lon, place.lat], zoom: 19 }); }));
          acts.appendChild(button('Добавить дом здесь', '', function () {
            map.jumpTo({ center: [place.lon, place.lat], zoom: 19 });
            setTool('address');
            setTimeout(function () {
              placeAddress([place.lon, place.lat], null, { street: g.street, number: g.number }, g);
            }, 400);
          }));
          acts.appendChild(button('Добавить место здесь', '', function () {
            map.jumpTo({ center: [place.lon, place.lat], zoom: 19 });
            setTool('venue');
            setTimeout(function () { showVenueCard({ at: [place.lon, place.lat], prefillName: g.text, miss: g }); }, 400);
          }));
          box.appendChild(acts);
          list.appendChild(box);
        });
      });
    }));
    row.appendChild(button('Не адрес', 'ghost', function () { decideMiss(g, 'not_address', 'Скрыто: не адрес.'); }));
    row.appendChild(button('Уже есть', 'ghost', function () { decideMiss(g, 'exists', 'Скрыто: такой адрес уже есть.'); }));
    row.appendChild(button('Закрыть', 'ghost', closeCard));
  }

  // Правка сделана ради группы «адреса нет»: после успешного сохранения группа — «готово».
  function attachMiss(step, group) {
    if (!group) { return; }
    const run = step.run;
    step.run = function () {
      return run().then(function (result) {
        if (result && !result.error) { post('/api/hint/decide', { key: group.key, kind: 'miss', verdict: 'done' }); }
        return result;
      });
    };
  }

  // --- Запуск -------------------------------------------------------------

  markDay();
  hint('Загружаю карту…', true);
  renderPending();
  fetchStyle().then(function (style) {
    const start = placeFromHash() || { center: [69.280, 41.311], zoom: 17 };
    map = new maplibregl.Map({
      container: 'map', style: style, center: start.center, zoom: start.zoom,
      maxZoom: 21, minZoom: 5, dragRotate: false, pitchWithRotate: false,
      attributionControl: { compact: true }, transformRequest: liveRequest,
    });
    map.touchZoomRotate.disableRotation();
    // Двойной щелчок не приближает: контур обводят быстрыми щелчками подряд.
    map.doubleClickZoom.disable();
    // Shift + потянуть — наша рамка выделения, а не приближение рамкой.
    map.boxZoom.disable();
    map.addControl(new maplibregl.NavigationControl({ showCompass: false }), 'bottom-right');
    map.addControl(new maplibregl.ScaleControl({ unit: 'metric' }), 'bottom-left');
    map.on('styleimagemissing', function (e) {
      if (!map.hasImage(e.id)) { map.addImage(e.id, { width: 1, height: 1, data: new Uint8Array(4) }); }
    });
    map.on('style.load', addOverlay);
    // Работа грузится, как только готов стиль, а не по «load»: тот ждёт все
    // тайлы первого кадра, и на медленной сети очередь опаздывала бы.
    map.once('style.load', function () {
      hint(coarse ? 'Нажмите на объект, чтобы выбрать его · инструменты — внизу.'
                  : 'Наведите на значок — подпись скажет, что это · тяните — сдвинуть · правая кнопка — все действия · ? — клавиши.');
      // Ссылка «Подвинуть на карте» из списка камер: #широта,долгота,зум,cНОМЕР.
      const token = (window.location.hash || '').split(',')[3] || '';
      const wanted = token.match(/^c(\d+)$/);
      // «Показать» из выпуска: #широта,долгота,зум,eНОМЕР — карточка правки;
      // #…,p — сразу собрать предпросмотр квартала «как у водителя».
      const wantedEdit = token.match(/^e(\d+)$/);
      writeHash();
      reloadEdits();
      reloadProgress();
      if (wantedEdit) { setTimeout(function () { select(parseInt(wantedEdit[1], 10)); }, 600); }
      offerDraft();
      if (token === 'p') { setTimeout(liveView, 1200); }
      loadCameras().then(function () { if (wanted) { showCamera(parseInt(wanted[1], 10)); } });
      // «Поставить камеру» со страницы камер: #широта,долгота,зум,add.
      if (token === 'add') { setTool('camera'); }
    });
    map.on('error', function (e) {
      const message = e && e.error && e.error.message;
      if (message && !/404|AJAXError/.test(message)) { hint('Карта: ' + message); }
    });
    map.on('click', onMapClick);
    map.on('mousedown', boxDown);
    map.on('mousemove', boxMove);
    map.on('mouseup', boxUp);
    map.on('mousedown', pressDown);
    map.on('mousemove', pressMove);
    map.on('mouseup', pressUp);
    map.on('contextmenu', onContext);
    map.on('movestart', function () { if (!moving) { hideContext(); } });
    map.on('dblclick', function (e) { if (drawing) { e.preventDefault(); finishDrawing(); } });
    map.on('moveend', function () { writeHash(); scheduleLoad(); ensureCameras(); scheduleProgress(); });
    map.on('zoomend', function () { renderCones(); });
    ['rm-handles', 'rm-icons', 'rm-lines-body', 'rm-areas-fill', 'rm-cands-fill', 'rm-picks-line', 'rm-cams', 'rm-live-icon',
     'rm-adds-icon', 'rm-venues-dot', 'rm-hints-dot']
      .concat(Object.keys(BASE_POINT_LAYERS)).forEach(function (id) {
        const grab = id === 'rm-handles' || id === 'rm-cams' || BASE_POINT_LAYERS[id];
        map.on('mouseenter', id, function () {
          if (tool === 'select' && !moving) { map.getCanvas().style.cursor = grab ? 'grab' : 'pointer'; }
        });
        map.on('mouseleave', id, function () { if (!moving) { map.getCanvas().style.cursor = ''; } });
      });
    window.addEventListener('hashchange', function () {
      const target = placeFromHash();
      if (target) { map.jumpTo(target); }
    });
  }, function (error) {
    hint('Карта не загрузилась: ' + error.message + '. Обновите страницу; если повторится — проверьте связь.', true);
  });

  setupTools();
  els.save.addEventListener('click', saveAll);
  els.discard.addEventListener('click', discardAll);
  if (els.viewDay) { els.viewDay.addEventListener('click', toggleDay); }
  if (els.viewSat) { els.viewSat.addEventListener('click', openID); }
  [els.lyrCams, els.lyrMine].forEach(function (box) { if (box) { box.addEventListener('change', applyLayerToggles); } });
  syncFilterControls();
  if (els.editFilter) {
    els.editFilter.addEventListener('change', function () { filters.edits = els.editFilter.value; saveFilters(); renderEdits(); });
  }
  if (els.kindChips) {
    els.kindChips.addEventListener('change', function (e) {
      const kind = e.target && e.target.getAttribute('data-kind');
      if (!kind) { return; }
      filters.kinds[kind] = e.target.checked;
      saveFilters();
      renderEdits();
    });
  }
  if (els.roadsOnly) {
    els.roadsOnly.addEventListener('change', function () { filters.roadsOnly = els.roadsOnly.checked; saveFilters(); applyRoadsOnly(); });
  }
  if (els.todoFilter) {
    els.todoFilter.addEventListener('change', function () { filters.todo = els.todoFilter.value; saveFilters(); renderTodo(); });
  }
  if (els.camFilter) { els.camFilter.addEventListener('change', function () { renderCameras(); renderCones(); }); }
  if (els.lyrCand) { els.lyrCand.addEventListener('change', onCandToggle); }
  if (els.lyrCover) { els.lyrCover.addEventListener('change', onCoverToggle); }
  if (els.lyrPlaces) { els.lyrPlaces.addEventListener('change', onPlacesToggle); }
  if (els.lyrHints) { els.lyrHints.addEventListener('change', onPlacesToggle); }
  if (els.lyrDens) { els.lyrDens.addEventListener('change', onDensToggle); }
  els.worksum.addEventListener('click', function () { setTab('work'); });
  els.minesum.addEventListener('click', function () { setTab('mine'); });
  els.find.addEventListener('keydown', function (e) {
    if (e.key === 'Enter') { e.preventDefault(); search(els.find.value); }
    if (e.key === 'Escape') { els.find.value = ''; els.found.hidden = true; els.find.blur(); }
    e.stopPropagation();
  });
  document.addEventListener('keydown', onKey);
  // Уйти со страницы с несохранённым — только переспросив.
  window.addEventListener('beforeunload', function (e) {
    if (pending.length) { e.preventDefault(); e.returnValue = ''; }
  });
})();
