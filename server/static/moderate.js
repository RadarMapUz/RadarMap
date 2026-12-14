// Очередь со списком слева и картой справа: камеры, кандидаты, метки.
//
// Карта — наша, как у водителя (/api/style). Щелчок по карточке показывает
// объект на карте, щелчок по точке на карте — карточку в списке. Решения
// уходят без перезагрузки страницы: место в очереди не теряется, а карточка
// гаснет и говорит, что сделано.
(function () {
  'use strict';
  const main = document.getElementById('qmain');
  if (!main || typeof maplibregl === 'undefined') { return; }
  const BASE = document.body.getAttribute('data-base') || '';
  const kind = main.getAttribute('data-kind') || '';
  let items = [];
  try { items = JSON.parse(main.getAttribute('data-items') || '[]'); } catch (e) { items = []; }
  const TONES = { bad: '#c62828', warn: '#d39a00', ok: '#177a41', plain: '#5b616b' };
  // Куда уходит решение по виду очереди.
  const ACT_URL = { cameras: '/api/camera/act', candidates: '/api/candidate/act', mobile: '/api/mobile/act' };
  const DONE = { hide: 'Скрыта — ждёт публикации', restore: 'Возвращена как в базе', reject: 'Жалобы отклонены',
                 resolve: 'Разобрано', snooze: 'Отложено на 30 дней', kill: 'Метка снята',
                 extend: 'Метка продлена', block: 'Источник заблокирован', unblock: 'Источник разблокирован',
                 snap: 'Посажена на дорогу — ждёт публикации' };
  let map = null;
  let selected = null;
  const moves = {};   // id камеры → подсказка «куда посадить»

  function absolute(url) {
    return typeof url === 'string' && url.charAt(0) === '/' ? window.location.origin + url : url;
  }

  function card(id) { return document.querySelector('.card[data-id="' + id + '"]'); }
  function itemOf(id) { return items.filter(function (it) { return String(it.id) === String(id); })[0]; }

  function features() {
    return items.filter(function (it) { return it.lat !== null && it.lat !== undefined && !it.gone; })
      .map(function (it) {
        return { type: 'Feature', properties: { id: String(it.id), colour: TONES[it.tone] || TONES.plain },
                 geometry: { type: 'Point', coordinates: [it.lon, it.lat] } };
      });
  }

  function setData(id, list) {
    if (map && map.getSource(id)) { map.getSource(id).setData({ type: 'FeatureCollection', features: list }); }
  }

  function select(id, fly) {
    selected = String(id);
    document.querySelectorAll('.card.on').forEach(function (c) { c.classList.remove('on'); });
    const element = card(id);
    if (element) {
      element.classList.add('on');
      if (!fly) { element.scrollIntoView({ block: 'nearest', behavior: 'smooth' }); }
    }
    const it = itemOf(id);
    if (!it || !map) { return; }
    setData('q-sel', it.lat === null ? [] : [{ type: 'Feature', properties: {},
                                              geometry: { type: 'Point', coordinates: [it.lon, it.lat] } }]);
    setData('q-points', (it.points || []).map(function (p) {
      return { type: 'Feature', properties: {}, geometry: { type: 'Point', coordinates: p } };
    }));
    if (fly && it.lat !== null) {
      const zoom = Math.max(map.getZoom(), 16.5);
      map.easeTo({ center: [it.lon, it.lat], zoom: zoom, duration: 500 });
    }
  }

  function addLayers() {
    const empty = { type: 'geojson', data: { type: 'FeatureCollection', features: [] } };
    ['q-items', 'q-sel', 'q-points', 'q-moves'].forEach(function (id) {
      if (!map.getSource(id)) { map.addSource(id, JSON.parse(JSON.stringify(empty))); }
    });
    map.addLayer({ id: 'q-points', type: 'circle', source: 'q-points',
                   paint: { 'circle-radius': 4, 'circle-color': '#5b616b', 'circle-opacity': 0.7,
                            'circle-stroke-color': '#fff', 'circle-stroke-width': 1 } });
    map.addLayer({ id: 'q-moves', type: 'line', source: 'q-moves',
                   paint: { 'line-color': '#0b62d0', 'line-width': 2, 'line-dasharray': [2, 1.5] } });
    map.addLayer({ id: 'q-sel', type: 'circle', source: 'q-sel',
                   paint: { 'circle-radius': 15, 'circle-color': '#0b62d0', 'circle-opacity': 0.18,
                            'circle-stroke-color': '#0b62d0', 'circle-stroke-width': 2 } });
    map.addLayer({ id: 'q-items', type: 'circle', source: 'q-items',
                   paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 9, 4, 17, 8],
                            'circle-color': ['get', 'colour'],
                            'circle-stroke-color': '#fff', 'circle-stroke-width': 2 } });
    setData('q-items', features());
    renderMoves();
    if (selected) { select(selected, false); }
  }

  function renderMoves() {
    setData('q-moves', Object.keys(moves).filter(function (id) { return !moves[id].done; }).map(function (id) {
      return { type: 'Feature', properties: {},
               geometry: { type: 'LineString', coordinates: [moves[id].from, moves[id].point] } };
    }));
  }

  // «Под вопросом»: для каждой камеры сервер подбирает место на оси улицы с
  // тем же именем. Подбираем по очереди, а не пачкой: сотня запросов разом
  // упёрлась бы в ограничение частоты.
  function loadSuggestions() {
    const notes = Array.prototype.slice.call(document.querySelectorAll('.snapnote'));
    let named = 0;
    const allButton = document.getElementById('snapall');
    function next(index) {
      if (index >= notes.length) {
        if (allButton) {
          allButton.disabled = !named;
          allButton.textContent = named ? 'Посадить все совпадения по имени · ' + named
                                        : 'Совпадений по имени нет';
        }
        return;
      }
      const note = notes[index];
      const holder = note.closest('.card[data-id]');
      const id = holder.getAttribute('data-id');
      fetch(BASE + '/api/camera/' + id + '/snap', { credentials: 'same-origin' })
        .then(function (r) { return r.json(); })
        .then(function (found) {
          if (!found || found.error) {
            note.textContent = 'Дороги рядом не нашлось — поставьте руками в конструкторе.';
            return;
          }
          moves[id] = found;
          if (found.byName) { named += 1; }
          note.textContent = (found.name ? 'На ось «' + found.name + '»' : 'На ближайшую проезжую часть') +
            ' · ' + found.meters + ' м' + (found.byName ? ' · совпало по имени' : ' · имя не совпало, проверьте');
          const acts = holder.querySelector('.acts');
          const go = document.createElement('button');
          go.className = found.byName ? 'primary' : '';
          go.setAttribute('data-act', 'snap');
          go.textContent = found.meters < 3 ? 'Пересчитать профиль' : 'Посадить';
          go.title = found.meters < 3 ? 'Камера уже на оси: перенос на месте отдаст её на пересъёмку профиля дороги'
                                      : 'Перенести на ось улицы';
          acts.insertBefore(go, acts.firstChild);
          renderMoves();
        }, function () { note.textContent = 'Подсказка не загрузилась.'; })
        .then(function () { next(index + 1); });
    }
    next(0);
    if (allButton) {
      allButton.addEventListener('click', function () {
        const ids = Object.keys(moves).filter(function (id) { return moves[id].byName && !moves[id].done; });
        if (!ids.length || !window.confirm('Посадить на свои улицы камер: ' + ids.length + '?')) { return; }
        allButton.disabled = true;
        (function go(i) {
          if (i >= ids.length) { allButton.textContent = 'Готово'; return; }
          const button = document.querySelector('.card[data-id="' + ids[i] + '"] button[data-act="snap"]');
          if (button) { button.click(); }
          setTimeout(function () { go(i + 1); }, 250);
        })(0);
      });
    }
  }

  // --- Все камеры базы на карте (страница «Камеры») ------------------------
  //
  // Очередь — это несколько точек, а модератору нужно видеть ВСЕ камеры
  // вокруг: где стоит соседняя, не дубль ли жалоба, куда ставить новую.
  // Значки те же, что в конструкторе и в приложении: стационарные — красный
  // круг (радар — волны, камера — камера), тренога — графитовый ромб.
  const KIND_NAMES = { c: 'Камера', r: 'Радар', i: 'Интеллектуальная камера', t: 'Тренога' };
  const GLYPH = {
    c: '<rect x="7.5" y="10" width="10" height="8" rx="1.6" fill="#fff"/><path d="M17.5 12.5l4-2.2v7.4l-4-2.2z" fill="#fff"/>',
    r: '<circle cx="9.5" cy="14" r="2" fill="#fff"/><path d="M13 10.2a5.4 5.4 0 0 1 0 7.6M16.2 7.6a9.2 9.2 0 0 1 0 12.8" ' +
       'fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round"/>',
    i: '<rect x="6.5" y="11.5" width="9" height="7" rx="1.4" fill="#fff"/><path d="M15.5 13.6l3.4-1.9v6.4l-3.4-1.9z" fill="#fff"/>' +
       '<path d="M9 8.8a5 5 0 0 1 6 0M10.8 6.4a8.4 8.4 0 0 1 2.4 0" fill="none" stroke="#fff" stroke-width="1.6" stroke-linecap="round"/>',
    t: '<path d="M14 8.5v5M14 13.5l-4.2 6.5M14 13.5l4.2 6.5M14 13.5v6.5" stroke="#fff" stroke-width="1.9" stroke-linecap="round"/>' +
       '<rect x="11" y="6.2" width="6" height="3.8" rx="1" fill="#fff"/>',
  };

  function iconSvg(kind) {
    if (kind === 'x') {
      // Скрытая камера: серая, перечёркнутая — видно без щелчка.
      return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(
        '<svg xmlns="http://www.w3.org/2000/svg" width="56" height="56" viewBox="0 0 28 28"><g opacity="0.85">' +
        '<circle cx="14" cy="14" r="12" fill="#9aa0a6" stroke="#fff" stroke-width="2"/>' + GLYPH.c +
        '</g><path d="M5 23L23 5" stroke="#c62828" stroke-width="3" stroke-linecap="round"/></svg>');
    }
    const shape = kind === 't'
      ? '<rect x="5" y="5" width="18" height="18" rx="3.5" transform="rotate(45 14 14)" fill="#3D4652" stroke="#fff" stroke-width="2"/>'
      : '<circle cx="14" cy="14" r="12" fill="#D93025" stroke="#fff" stroke-width="2"/>';
    return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" width="56" height="56" viewBox="0 0 28 28">' + shape + GLYPH[kind] + '</svg>');
  }

  const POST_GLYPH = '<path d="M14 7l5.5 2.2v4.3c0 3.6-2.3 6-5.5 7.3-3.2-1.3-5.5-3.7-5.5-7.3V9.2z" fill="#fff"/>';
  function markSvg(type, fill) {
    const body = type === 'post'
      ? '<circle cx="14" cy="14" r="12" fill="' + fill + '" stroke="#fff" stroke-width="2"/>' + POST_GLYPH
      : '<rect x="5" y="5" width="18" height="18" rx="3.5" transform="rotate(45 14 14)" fill="' + fill +
        '" stroke="#fff" stroke-width="2"/>' + (type === 'radar' ? GLYPH.r : GLYPH.t);
    return 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" width="56" height="56" viewBox="0 0 28 28">' + body + '</svg>');
  }

  function addAllCameras() {
    ['tripod', 'radar', 'post'].forEach(function (type) {
      [['q-mark-' + type, type === 'post' ? '#1a5fb4' : '#3D4652'], ['q-mark-' + type + '-p', '#0b62d0']].forEach(function (v) {
        const image = new Image(56, 56);
        image.onload = function () { if (!map.hasImage(v[0])) { map.addImage(v[0], image, { pixelRatio: 2 }); } };
        image.src = markSvg(type, v[1]);
      });
    });
    Object.keys(GLYPH).concat(['x']).forEach(function (kind) {
      const image = new Image(56, 56);
      image.onload = function () { if (!map.hasImage('q-cam-' + kind)) { map.addImage('q-cam-' + kind, image, { pixelRatio: 2 }); } };
      image.src = iconSvg(kind);
    });
    map.addSource('q-all', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
    // Под очередью: свои точки очереди остаются сверху и крупнее.
    const before = map.getLayer('q-points') ? 'q-points' : undefined;
    map.addLayer({ id: 'q-all-dot', type: 'circle', source: 'q-all', maxzoom: 14,
                   paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 9, 2.2, 14, 4.5],
                            'circle-color': ['case', ['==', ['get', 'kind'], 't'], '#3D4652', '#D93025'],
                            'circle-stroke-color': '#fff', 'circle-stroke-width': 1 } }, before);
    // Жёлтое кольцо — сдвинута или изменена, ждёт выпуска.
    map.addLayer({ id: 'q-all-ring', type: 'circle', source: 'q-all', minzoom: 14, filter: ['==', ['get', 'ring'], true],
                   paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 14, 10, 18, 19],
                            'circle-color': '#ffb020', 'circle-opacity': 0.5 } }, before);
    map.addLayer({ id: 'q-all-icon', type: 'symbol', source: 'q-all', minzoom: 14,
                   layout: { 'icon-image': ['case', ['get', 'hidden'], 'q-cam-x', ['concat', 'q-cam-', ['get', 'kind']]],
                             'icon-allow-overlap': true, 'icon-ignore-placement': true,
                             'icon-size': ['interpolate', ['linear'], ['zoom'], 14, 0.55, 18, 0.95] } }, before);
    refreshCameras();
    ['q-all-dot', 'q-all-icon'].forEach(function (layer) {
      map.on('click', layer, function (e) {
        const f = e.features && e.features[0];
        if (!f || adding || marking) { return; }
        if (card(f.properties.id)) { select(f.properties.id, false); return; }
        showPopup(f);
      });
      map.on('mouseenter', layer, function () { map.getCanvas().style.cursor = 'pointer'; });
      map.on('mouseleave', layer, function () { map.getCanvas().style.cursor = ''; });
    });
  }

  let popup = null;
  function showPopup(feature) {
    const id = feature.properties.id;
    const at = feature.geometry.coordinates;
    const box = document.createElement('div');
    const title = document.createElement('b');
    title.textContent = (KIND_NAMES[feature.properties.kind] || 'Камера') + ' #' + id;
    const where = document.createElement('div');
    where.className = 'muted';
    where.textContent = 'загружаю адрес…';
    const row = baseCameras.filter(function (c) { return c[0] === id; })[0] || [];
    const pendingEdit = baseEdits[String(id)];
    const stateRow = baseCameras.filter(function (c) { return c[0] === id; })[0] || [];
    if (stateRow[3] === 4) { title.textContent += ' · скрыта, ждёт выпуска'; }
    if (stateRow[3] === 5) { title.textContent += ' · сдвинута, ждёт выпуска'; }
    const sideDir = pendingEdit && pendingEdit.dir !== null && pendingEdit.dir !== undefined ? pendingEdit.dir : row[5];
    const sideCovers = pendingEdit ? pendingEdit.covers : row[6];
    const checksNow = (pendingEdit && pendingEdit.checks) || row[7];
    const side = el('div', (pendingEdit ? 'Есть правка, ждёт выпуска базы: ' : '') +
                           (sideDir !== null && sideDir !== undefined
                             ? sideWords(sideDir) + (sideCovers === 'both' ? ' Снимает обе стороны.' : '')
                             : 'Сторона неизвестна — приложение предупреждает в обе.') +
                           (checksNow && checksNow.length ? ' Фиксирует: ' + RMCamForm.words(checksNow) + '.' : ''), 'muted');
    const link = document.createElement('a');

    link.href = BASE + '/editor#' + at[1].toFixed(5) + ',' + at[0].toFixed(5) + ',18.5,c' + id;
    const acts = document.createElement('div');
    acts.className = 'popacts';
    const editBtn = document.createElement('button');
    editBtn.type = 'button';
    editBtn.className = 'primary';
    editBtn.textContent = 'Изменить';
    editBtn.addEventListener('click', function () { editBase(id, at); });
    acts.appendChild(editBtn);
    const moveBtn = document.createElement('button');
    moveBtn.type = 'button';
    moveBtn.textContent = 'Сдвинуть';
    moveBtn.addEventListener('click', function () { startMove(id, at, feature.properties.kind); });
    const hideBtn = document.createElement('button');
    hideBtn.type = 'button';
    hideBtn.className = 'danger';
    hideBtn.textContent = 'Скрыть';
    hideBtn.addEventListener('click', function () { hideCamera(id); });
    link.className = 'btn ghost';
    link.textContent = 'В конструкторе';
    acts.appendChild(moveBtn);
    acts.appendChild(hideBtn);
    acts.appendChild(link);
    box.appendChild(title);
    box.appendChild(where);
    box.appendChild(side);
    box.appendChild(acts);
    if (popup) { popup.remove(); }
    popup = new maplibregl.Popup({ closeButton: true, maxWidth: '280px' }).setLngLat(at).setDOMContent(box).addTo(map);
    fetch(BASE + '/api/camera/' + id, { credentials: 'same-origin' })
      .then(function (r) { return r.json(); })
      .then(function (cam) { where.textContent = (cam && cam.title) || ''; }, function () { where.textContent = ''; });
  }

  // --- Камера прямо на этой карте: поставить, сдвинуть, скрыть ------------
  //
  // Страница «Камеры» — место, где о камерах думают, поэтому всё, что с ними
  // делают, делается здесь же, без перехода в конструктор (владелец, 14.12).

  function post(url, body) {
    return fetch(BASE + url, { method: 'POST', credentials: 'same-origin',
                               headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) })
      .then(function (r) { return r.json().then(function (b) { return r.ok ? b : Object.assign({ error: 'сервер не ответил' }, b); }); },
            function () { return { error: 'нет связи с сервером' }; });
  }
  function getJson(url) {
    return fetch(BASE + url, { credentials: 'same-origin' }).then(function (r) { return r.json(); }, function () { return {}; });
  }
  function el(tag, text, cls) {
    const n = document.createElement(tag);
    if (text) { n.textContent = text; }
    if (cls) { n.className = cls; }
    return n;
  }
  function metersApart(a, b) {
    const lat = (a[1] + b[1]) / 2 * Math.PI / 180;
    return Math.hypot((b[1] - a[1]) * 111320, (b[0] - a[0]) * 111320 * Math.cos(lat));
  }

  const panel = el('div', '', 'card livecard');
  panel.hidden = true;
  const listTop = document.getElementById('qlist');
  const addRow = listTop.querySelector('.addrow');
  if (addRow) { addRow.after(panel); }

  // Черновик живёт, пока открыта его карточка: другая карточка — черновик
  // убираем, иначе на карте оставалась «камера», по которой ничего не
  // открыть (владелец, 14.12).
  let panelSeq = 0;
  // Сообщение «готово» прячется само, но только если за это время не открыли
  // другую карточку — иначе таймер закрывал бы уже её.
  function hideLater(ms) {
    const mine = panelSeq;
    setTimeout(function () { if (panelSeq === mine) { hidePanel(); } }, ms);
  }

  function showPanel(title, nodes, keepDraft) {
    panelSeq += 1;
    if (!keepDraft && draft) {
      closeCamForm();
      draft = null;
      renderNew();
    }
    panel.innerHTML = '';
    panel.appendChild(el('b', title));
    nodes.forEach(function (n) { if (n) { panel.appendChild(n); } });
    panel.hidden = false;
    listTop.scrollTop = 0;
  }
  function hidePanel() {
    panel.hidden = true;
    panel.innerHTML = '';
    closeCamForm();
    if (draft) { draft = null; renderNew(); }
  }

  function segmented(options, value, onPick) {
    const row = el('div', '', 'seg');
    options.forEach(function (o) {
      const b = el('button', '', value === o[0] ? 'on' : '');
      b.type = 'button';
      b.appendChild(el('b', o[1]));
      if (o[2]) { b.appendChild(el('span', o[2])); }
      b.addEventListener('click', function () {
        row.querySelectorAll('button').forEach(function (x) { x.classList.remove('on'); });
        b.classList.add('on');
        onPick(o[0]);
      });
      row.appendChild(b);
    });
    return row;
  }

  // Слой «новые камеры» и черновик ставящейся.
  let additions = [];
  let draft = null;
  // Сектор обзора камеры — как в конструкторе: синий — то, что ставится,
  // жёлтый — новая ждёт выпуска базы, серый — сторона, известная базе.
  const CONE_SPREAD = 26;
  // Длина сектора — постоянная на экране (~110 px), а не в метрах: на крупном
  // масштабе 55 м уезжали под панель, и ручку было не достать.
  function coneMeters(scale) {
    if (!map) { return 55; }
    const c = map.getCenter();
    const perPixel = 78271.517 * Math.cos(c.lat * Math.PI / 180) / Math.pow(2, map.getZoom());
    return Math.max(12, Math.min(400, 110 * perPixel * (scale || 1)));
  }
  const COMPASS = ['север', 'северо-восток', 'восток', 'юго-восток', 'юг', 'юго-запад', 'запад', 'северо-запад'];
  function compass(deg) { return COMPASS[Math.round((((deg % 360) + 360) % 360) / 45) % 8]; }
  function offsetPoint(point, bearing, meters) {
    const rad = bearing * Math.PI / 180;
    const k = Math.cos(point[1] * Math.PI / 180);
    return [point[0] + Math.sin(rad) * meters / (111320 * k), point[1] + Math.cos(rad) * meters / 111320];
  }
  function bearingOf(a, b) {
    const k = Math.cos(a[1] * Math.PI / 180);
    return (Math.atan2((b[0] - a[0]) * k, b[1] - a[1]) * 180 / Math.PI + 360) % 360;
  }
  function cone(point, facing, colour, live, meters) {
    const ring = [point];
    for (let a = -CONE_SPREAD; a <= CONE_SPREAD; a += 6.5) { ring.push(offsetPoint(point, facing + a, meters || coneMeters())); }
    ring.push(point);
    return { type: 'Feature', properties: { colour: colour, live: !!live }, geometry: { type: 'Polygon', coordinates: [ring] } };
  }
  function facingOf(dir) { return (dir + 180) % 360; }
  function sideWords(dir) {
    return 'Смотрит на ' + compass(facingOf(dir)) + ' — снимает машины, которые едут на ' + compass(dir) + '.';
  }
  let baseCameras = [];
  let baseEdits = {};    // id камеры → правка, ждущая выпуска базы

  function loadEdits() {
    getJson('/api/camera/edits').then(function (data) {
      baseEdits = (data && data.edits) || {};
      renderNew();
    });
  }

  // Значки и секторы — из одного ответа сервера: после переноса сектор
  // оставался на старом месте, потому что значки обновляли, а секторы нет.
  function refreshCameras() {
    return getJson('/api/cameras').then(function (data) {
      baseCameras = (data && data.cameras) || [];
      renderCones();
      setData('q-all', baseCameras.map(function (c) {
          return { type: 'Feature', properties: { id: c[0], kind: c[4] || 'c', hidden: c[3] === 4,
                                                  ring: c[3] === 3 || c[3] === 5 || c[3] === 6 },
                   geometry: { type: 'Point', coordinates: [c[2], c[1]] } };
      }));
    });
  }

  function pushCones(out, point, specs, colour, live, baseScale) {
    specs.forEach(function (spec) {
      out.push(cone(point, spec.facing, colour, live && !spec.pale, coneMeters((baseScale || 1) * spec.scale)));
    });
  }

  function renderCones() {
    const out = [];
    baseCameras.forEach(function (c) {
      if (draft && draft.base === c[0]) { return; }
      const edit = baseEdits[String(c[0])];
      if (edit) {
        if (edit.dir !== null && edit.dir !== undefined) { pushCones(out, [c[2], c[1]], RMCamForm.coneSpecsOf(edit.dir, edit.covers), '#d39a00', false, 1); }
        return;
      }
      if (c[5] !== null && c[5] !== undefined) { pushCones(out, [c[2], c[1]], RMCamForm.coneSpecsOf(c[5], c[6]), '#6b7280', false, 0.7); }
    });
    additions.forEach(function (a) {
      if (a.dir !== null && a.dir !== undefined && !(draft && draft.id === a.id)) {
        pushCones(out, a.point, RMCamForm.coneSpecsOf(a.dir, a.covers), '#d39a00', false, 1);
      }
    });
    if (draft && draft.point) { pushCones(out, draft.point, RMCamForm.coneSpecs(draft), '#0b62d0', true, 1); }
    setData('q-cones', out);
  }

  // Ручка на конце сектора: тянут — камера поворачивается; у оси дороги
  // прилипает к ней.
  let coneHandle = null;
  let turning = false;
  function placeConeHandle() {
    if (turning) { return; }
    if (!draft || draft.dir === null || draft.dir === undefined || !draft.point) {
      if (coneHandle) { coneHandle.remove(); coneHandle = null; }
      return;
    }
    const tip = offsetPoint(draft.point, facingOf(draft.dir), coneMeters());
    if (coneHandle) { coneHandle.setLngLat(tip); return; }
    const element = el('div', '↻', 'conehandle');
    element.title = 'Тяните — повернуть камеру. R — развернуть.';
    coneHandle = new maplibregl.Marker({ element: element, draggable: true }).setLngLat(tip).addTo(map);
    coneHandle.on('drag', function () {
      const p = coneHandle.getLngLat();
      let facing = bearingOf(draft.point, [p.lng, p.lat]);
      [draft.axis, (draft.axis + 180) % 360].forEach(function (axisDir) {
        if (Math.abs(((facing - axisDir + 540) % 360) - 180) < 30) { facing = axisDir; }
      });
      draft.dir = Math.round(facingOf(facing)) % 360;
      draft.bearing = draft.dir;
      draft.lensSet = true;
      turning = true;
      renderCones();
      turning = false;
      if (draft.onTurn) { draft.onTurn(); }
    });
    coneHandle.on('dragend', placeConeHandle);
  }

  function flipDraft() {
    if (!draft || draft.dir === null || draft.dir === undefined) { return false; }
    draft.dir = (draft.dir + 180) % 360;
    draft.bearing = draft.dir;
    draft.lensSet = true;
    renderNew();
    if (draft.onTurn) { draft.onTurn(); }
    return true;
  }

  // Камера, которую сейчас правят или двигают, на карте ОДНА: её прежний
  // значок прячем, пока она «в руке» (владелец, 14.12: «их две — непонятно»).
  function hideBase(id) {
    if (!map) { return; }
    const not = id ? ['!=', ['get', 'id'], id] : null;
    ['q-all-dot', 'q-all-icon'].forEach(function (layer) {
      if (map.getLayer(layer)) { map.setFilter(layer, not); }
    });
    if (map.getLayer('q-all-ring')) {
      map.setFilter('q-all-ring', not ? ['all', ['==', ['get', 'ring'], true], not] : ['==', ['get', 'ring'], true]);
    }
  }

  function renderNew() {
    hideBase(draft && draft.base ? draft.base : (mover ? mover.baseId : null));
    const out = additions.filter(function (a) { return !(draft && draft.id === a.id); }).map(function (a) {
      const p = { id: a.id, kind: a.type, halo: a.status === 'released' ? '#2fb36b' : '#ffb020' };
      return { type: 'Feature', properties: p, geometry: { type: 'Point', coordinates: a.point } };
    });
    // Изменённые существующие отдельным значком НЕ рисуем: у самой камеры
    // жёлтое кольцо (состояние с сервера) — второй значок рядом читался как
    // вторая камера (владелец, 14.12).
    if (draft && draft.point) {
      out.push({ type: 'Feature', properties: { id: -1, kind: draft.type, halo: '#3b82f6' },
                 geometry: { type: 'Point', coordinates: draft.point } });
    }
    setData('q-new', out);
    renderCones();
    placeConeHandle();
  }
  function loadAdditions() {
    getJson('/api/camera/additions?south=37&west=55.9&north=45.7&east=73.2').then(function (data) {
      additions = (data && data.additions) || [];
      renderNew();
    });
  }
  function addNewLayers() {
    map.addSource('q-cones', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
    map.addLayer({ id: 'q-cones-fill', type: 'fill', source: 'q-cones', minzoom: 13,
                   paint: { 'fill-color': ['get', 'colour'], 'fill-opacity': ['case', ['get', 'live'], 0.28, 0.16] } });
    map.addLayer({ id: 'q-cones-line', type: 'line', source: 'q-cones', minzoom: 13,
                   paint: { 'line-color': ['get', 'colour'], 'line-width': ['case', ['get', 'live'], 2, 1], 'line-opacity': 0.8 } });
    map.addSource('q-new', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
    map.addSource('q-ghost', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
    map.addLayer({ id: 'q-new-halo', type: 'circle', source: 'q-new',
                   paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 10, 6, 18, 19],
                            'circle-color': ['get', 'halo'], 'circle-opacity': 0.5 } });
    map.addLayer({ id: 'q-new-icon', type: 'symbol', source: 'q-new',
                   layout: { 'icon-image': ['concat', 'q-cam-', ['get', 'kind']], 'icon-allow-overlap': true,
                             'icon-ignore-placement': true,
                             'icon-size': ['interpolate', ['linear'], ['zoom'], 10, 0.5, 18, 0.95] } });
    // Черновик (новая или правящаяся новая камера) тянут прямо за значок.
    let dragging = false;
    map.on('mouseenter', 'q-new-icon', function (e) {
      const f = e.features && e.features[0];
      if (f && f.properties.id === -1 && draft && !draft.base) { map.getCanvas().style.cursor = 'grab'; }
    });
    map.on('mouseleave', 'q-new-icon', function () { if (!dragging) { map.getCanvas().style.cursor = adding ? 'crosshair' : ''; } });
    map.on('mousedown', 'q-new-icon', function (e) {
      const f = e.features && e.features[0];
      if (!f || f.properties.id !== -1 || !draft || draft.base) { return; }
      e.preventDefault();
      dragging = true;
      map.dragPan.disable();
      map.getCanvas().style.cursor = 'grabbing';
    });
    map.on('mousemove', function (e) {
      if (!dragging || !draft) { return; }
      draft.point = [e.lngLat.lng, e.lngLat.lat];
      renderNew();
    });
    map.on('mouseup', function () {
      if (!dragging) { return; }
      dragging = false;
      map.dragPan.enable();
      map.getCanvas().style.cursor = '';
      if (!draft) { return; }
      // На новом месте — ось той дороги: сторона съёмки остаётся «вдоль дороги».
      post('/api/snap', { lat: draft.point[1], lon: draft.point[0] }).then(function (snap) {
        const road = ((snap && snap.candidates) || [])[0];
        if (!road || !road.anchor || !draft) { return; }
        const axis = Math.round(road.anchor.bearing) % 360;
        if (draft.lensSet) {
          const diff = Math.abs(((draft.dir - axis + 540) % 360) - 180);
          draft.dir = diff <= 90 ? axis : (axis + 180) % 360;
          draft.bearing = draft.dir;
        } else {
          draft.bearing = axis;
          draft.dir = axis;
        }
        draft.axis = axis;
        renderNew();
        if (draft.onTurn) { draft.onTurn(); }
      });
    });
    // «Поставить камеру»: значок едет под курсором — видно, куда встанет.
    map.addLayer({ id: 'q-ghost', type: 'symbol', source: 'q-ghost',
                   layout: { 'icon-image': ['coalesce', ['get', 'icon'], 'q-cam-r'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                             'icon-size': 0.95 },
                   paint: { 'icon-opacity': 0.8 } });
    map.on('mousemove', function (e) {
      const want = marking || (adding && !(draft && draft.point));
      if (want) {
        setData('q-ghost', [{ type: 'Feature', properties: { icon: marking ? 'q-mark-' + (marking === 'spot' ? 'tripod' : marking) + '-p' : 'q-cam-r' },
                              geometry: { type: 'Point', coordinates: [e.lngLat.lng, e.lngLat.lat] } }]);
      } else if (ghostOn) {
        setData('q-ghost', []);
      }
      ghostOn = !!want;
    });
    map.getCanvas().addEventListener('mouseleave', function () { setData('q-ghost', []); });
    map.on('click', 'q-new-icon', function (e) {
      const f = e.features && e.features[0];
      // Щелчок по черновику — снова его карточка (если её закрыли или прокрутили).
      if (f && f.properties.id === -1 && draft && draft.form) {
        cameraForm(draft.form.street, draft.form.road, draft.form.existing);
        return;
      }
      if (!f || f.properties.id < 0 || adding) { return; }
      const a = additions.filter(function (x) { return x.id === f.properties.id; })[0];
      if (a) { showAddition(a); }
    });
    loadAdditions();
    loadEdits();
    addMarkLayers();
  }

  // --- Метки на сегодня: тренога, передвижной радар, пост ---------------------
  // Метка из панели сразу подтверждена голосом модератора: водители видят её
  // обычной (не «?») через 1–2 мин, живёт 3 ч. Снять — щелчком по ней.
  const MARK_NAMES = { tripod: 'Тренога', radar: 'Передвижной радар', post: 'Пост ДПС' };
  let marking = null;
  let marks = [];

  function addMarkLayers() {
    // Места на месяц — пунктирный круг 200 м, как зона у водителя.
    map.addSource('q-spots', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
    map.addLayer({ id: 'q-spots-fill', type: 'fill', source: 'q-spots', minzoom: 11,
                   paint: { 'fill-color': '#3D4652', 'fill-opacity': 0.1 } });
    map.addLayer({ id: 'q-spots-line', type: 'line', source: 'q-spots', minzoom: 11,
                   paint: { 'line-color': ['case', ['get', 'published'], '#3D4652', '#d39a00'],
                            'line-width': 2, 'line-dasharray': [2, 1.5] } });
    map.addLayer({ id: 'q-spots-label', type: 'symbol', source: 'q-spots', minzoom: 13,
                   layout: { 'text-field': ['get', 'label'], 'text-font': ['Noto Sans Regular'], 'text-size': 11,
                             'symbol-placement': 'point', 'text-allow-overlap': false },
                   paint: { 'text-color': '#3D4652', 'text-halo-color': '#fff', 'text-halo-width': 1.5 } });
    map.on('click', 'q-spots-fill', function (e) {
      const f = e.features && e.features[0];
      if (!f || adding || marking) { return; }
      // Метка и камера внутри зоны важнее самой зоны.
      if (map.queryRenderedFeatures(e.point, { layers: ['q-marks-icon', 'q-all-icon', 'q-all-dot'].filter(function (l) {
        return map.getLayer(l); }) }).length) { return; }
      const spot = spots.filter(function (x) { return x.id === f.properties.id; })[0];
      if (spot) { spotCard(spot); }
    });
    map.addSource('q-marks', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
    map.addLayer({ id: 'q-marks-icon', type: 'symbol', source: 'q-marks', minzoom: 11,
                   layout: { 'icon-image': ['get', 'icon'], 'icon-allow-overlap': true, 'icon-ignore-placement': true,
                             'icon-size': ['interpolate', ['linear'], ['zoom'], 11, 0.55, 18, 1],
                             'text-field': ['get', 'left'], 'text-font': ['Noto Sans Regular'], 'text-size': 11,
                             'text-offset': [0, 1.5], 'text-anchor': 'top', 'text-optional': true },
                   paint: { 'text-color': '#1f2328', 'text-halo-color': '#fff', 'text-halo-width': 1.5 } });
    map.on('click', 'q-marks-icon', function (e) {
      const f = e.features && e.features[0];
      if (!f || adding || marking) { return; }
      const m = marks.filter(function (x) { return x.id === f.properties.id; })[0];
      if (m) { markCard(m); }
    });
    map.on('mouseenter', 'q-marks-icon', function () { if (!adding && !marking) { map.getCanvas().style.cursor = 'pointer'; } });
    map.on('mouseleave', 'q-marks-icon', function () { if (!adding && !marking) { map.getCanvas().style.cursor = ''; } });
    map.on('moveend', loadMarks);
    loadMarks();
    loadSpots();
  }

  let spots = [];
  function circle(point, meters) {
    const ring = [];
    for (let a = 0; a <= 360; a += 10) { ring.push(offsetPoint(point, a, meters)); }
    return ring;
  }
  function daysWords(days) {
    return days >= 1 ? 'ещё ' + days + ' дн.' : 'меньше суток';
  }
  function loadSpots() {
    return getJson('/api/spots').then(function (data) {
      spots = (data && data.spots) || [];
      setData('q-spots', spots.map(function (spot) {
        return { type: 'Feature',
                 properties: { id: spot.id, published: !!spot.published,
                               label: 'место треноги · ' + (spot.published ? daysWords(spot.days) : 'ждёт выкатки') },
                 geometry: { type: 'Polygon', coordinates: [circle(spot.point, 200)] } };
      }));
    });
  }
  function spotCard(spot) {
    if (popup) { popup.remove(); }
    const state = spot.published
      ? 'У водителей: пунктирная зона «здесь часто ставят треногу». Голосом — только тем, кто превышает. ' + daysWords(spot.days) + '.'
      : 'Ждёт выкатки — водители увидят зону после «Выкатки» (канал «Места треног»).';
    const extend = el('button', 'Продлить на месяц', 'primary');
    const remove = el('button', 'Убрать', 'ghost');
    [extend, remove].forEach(function (b) { b.type = 'button'; });
    function act(action, done) {
      post('/api/spot/act', { id: spot.id, action: action }).then(function (r) {
        if (r && r.error) { window.alert('Не получилось: ' + r.error); return; }
        showPanel(done, [el('div', 'Уйдёт к водителям со следующей выкаткой (канал «Места треног»).', 'muted'), releaseLink()]);
        hideLater(6000);
        loadSpots();
      });
    }
    extend.addEventListener('click', function () { act('extend', 'Место продлено на месяц'); });
    remove.addEventListener('click', function () { act('remove', 'Место убрано'); });
    const row = el('div', '', 'popacts');
    row.appendChild(extend);
    row.appendChild(remove);
    showPanel('Место треноги' + (spot.street ? ' · ' + spot.street : ''), [el('div', state, 'muted'), row]);
  }
  function releaseLink() {
    const a = el('a', 'Открыть «Выкатку» →', '');
    a.href = BASE + '/release';
    return a;
  }

  function leftWords(minutes) {
    const h = Math.floor(minutes / 60), m = minutes % 60;
    return 'ещё ' + (h ? h + ' ч ' : '') + (m || !h ? m + ' мин' : '');
  }

  function loadMarks() {
    if (!map || map.getZoom() < 11) { marks = []; setData('q-marks', []); return Promise.resolve(); }
    const b = map.getBounds();
    return getJson('/api/marks?south=' + b.getSouth().toFixed(6) + '&west=' + b.getWest().toFixed(6) +
                   '&north=' + b.getNorth().toFixed(6) + '&east=' + b.getEast().toFixed(6)).then(function (data) {
      marks = (data && data.marks) || [];
      setData('q-marks', marks.map(function (m) {
        return { type: 'Feature', properties: { id: m.id, icon: 'q-mark-' + m.type, left: leftWords(m.minutes) },
                 geometry: { type: 'Point', coordinates: m.point } };
      }));
    });
  }

  function markCard(m) {
    if (popup) { popup.remove(); }
    const who = m.panel ? 'поставил модератор' : m.confirmed ? 'от водителей, подтверждена' : 'от водителей, не подтверждена — у водителей с «?»';
    const extend = el('button', 'Продлить на 3 ч', 'primary');
    const kill = el('button', 'Снять', 'ghost');
    [extend, kill].forEach(function (b) { b.type = 'button'; });
    function act(action, done) {
      post('/api/mobile/act', { id: m.id, action: action }).then(function (r) {
        if (r && r.error) { window.alert('Не получилось: ' + r.error); return; }
        showPanel(done, [el('div', 'У водителей — через 1–2 мин.', 'muted')]);
        hideLater(4000);
        loadMarks();
      });
    }
    extend.addEventListener('click', function () { act('extend', MARK_NAMES[m.type] + ' продлена'); });
    kill.addEventListener('click', function () { act('kill', MARK_NAMES[m.type] + ' снята'); });
    const row = el('div', '', 'popacts');
    row.appendChild(extend);
    row.appendChild(kill);
    showPanel(MARK_NAMES[m.type] + ' · ' + leftWords(m.minutes), [el('div', who, 'muted'), row]);
  }

  function startMarking(type) {
    if (!map) { return; }
    if (adding) { stopAdding(); }
    marking = type;
    if (popup) { popup.remove(); }
    map.getCanvas().style.cursor = 'crosshair';
    const month = type === 'spot';
    const mode = el('div', '', 'seg');
    [['tripod', 'Стоит сейчас', 'метка на 3 ч'], ['spot', 'Ставят часто', 'место на месяц']].forEach(function (m) {
      const b = el('button', m[1], (m[0] === 'spot') === month ? 'on' : '');
      b.type = 'button';
      b.appendChild(el('span', m[2]));
      b.addEventListener('click', function () { startMarking(m[0]); });
      mode.appendChild(b);
    });
    const nodes = [mode];
    if (!month) {
      const picker = el('div', '', 'seg');
      Object.keys(MARK_NAMES).forEach(function (t) {
        const b = el('button', MARK_NAMES[t], t === type ? 'on' : '');
        b.type = 'button';
        b.addEventListener('click', function () { startMarking(t); });
        picker.appendChild(b);
      });
      nodes.push(picker);
    }
    nodes.push(el('div', month
      ? 'Щёлкните у дороги, где треногу ставят в разные дни. Водители увидят пунктирную зону «здесь часто ставят треногу» на месяц, после «Выкатки»; голосом — только тем, кто превышает.'
      : 'Щёлкните у дороги, где стоит. Водители увидят её через 1–2 мин, без «?», на 3 часа.', 'muted'));
    const cancel = el('button', 'Отмена', 'ghost');
    cancel.type = 'button';
    cancel.addEventListener('click', stopMarking);
    nodes.push(cancel);
    showPanel('Тренога', nodes);
  }

  function stopMarking() {
    marking = null;
    setData('q-ghost', []);
    if (map) { map.getCanvas().style.cursor = ''; }
    hidePanel();
  }

  function markAt(lngLat) {
    const type = marking;
    const ll = [lngLat.lng, lngLat.lat];
    post('/api/snap', { lat: ll[1], lon: ll[0] }).then(function (snap) {
      if (!marking) { return; }
      if (snap.error || !(snap.onRoad || ((snap.candidates || []).length))) {
        showPanel('Метка на сегодня', [el('div', 'Далеко от дороги — щёлкните ближе к проезжей части.', 'warnline'),
                                       (function () { const b = el('button', 'Ещё раз', 'ghost'); b.type = 'button';
                                         b.addEventListener('click', function () { startMarking(type); }); return b; })()]);
        return;
      }
      if (type === 'spot') {
        const named = (snap.candidates || []).filter(function (r) { return r.name; })[0];
        post('/api/spot/place', { lat: ll[1], lon: ll[0], street: (named && named.name) || '' }).then(function (r) {
          marking = null;
          setData('q-ghost', []);
          map.getCanvas().style.cursor = '';
          if (r && r.error) { showPanel('Не получилось', [el('div', r.error, 'warnline')]); return; }
          const more = el('button', 'Отметить ещё', 'ghost');
          more.type = 'button';
          more.addEventListener('click', function () { startMarking('spot'); });
          const row = el('div', '', 'popacts');
          row.appendChild(more);
          showPanel(r.merged ? 'Место уже было рядом — продлено на месяц' : 'Место треноги отмечено на месяц',
                    [el('div', 'Водители увидят зону после «Выкатки» (канал «Места треног»).', 'muted'), row, releaseLink()]);
          loadSpots();
        });
        return;
      }
      post('/api/mobile/place', { lat: ll[1], lon: ll[0], type: type, hours: 3 }).then(function (r) {
        marking = null;
        setData('q-ghost', []);
        map.getCanvas().style.cursor = '';
        if (r && r.error) { showPanel('Не получилось', [el('div', r.error, 'warnline')]); return; }
        const undo = el('button', 'Снять', 'ghost');
        undo.type = 'button';
        undo.addEventListener('click', function () {
          post('/api/mobile/act', { id: r.id, action: 'kill' }).then(function () { hidePanel(); loadMarks(); });
        });
        const more = el('button', 'Поставить ещё', 'ghost');
        more.type = 'button';
        more.addEventListener('click', function () { startMarking(type); });
        const row = el('div', '', 'popacts');
        row.appendChild(more);
        if (!r.merged) { row.appendChild(undo); }
        showPanel(MARK_NAMES[type] + (r.merged ? ' уже стояла рядом — подтвердил и продлил' : ' стоит'),
                  [el('div', 'Водители увидят её через 1–2 мин, на 3 часа.', 'muted'), row]);
        loadMarks();
      });
    });
  }

  // Постановка: кнопка → щелчок по дороге → карточка слева.
  let adding = false;
  let ghostOn = false;
  const TYPES = [['r', 'Радар', 'стационарный радар скорости'], ['c', 'Камера', 'нарушения, без радара'],
                 ['i', 'Интеллект.', 'камера + радар, новое поколение']];
  const LIMITS = [20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120];

  function startAdding() {
    if (!map) { return; }
    adding = true;
    if (popup) { popup.remove(); }
    map.getCanvas().style.cursor = 'crosshair';
    const cancel = el('button', 'Отмена', 'ghost');
    cancel.type = 'button';
    cancel.addEventListener('click', stopAdding);
    showPanel('Новая камера', [el('div', 'Щёлкните на карте по дороге — там, где стоит камера. Приблизьте карту, чтобы попасть точно.', 'muted'), cancel]);
  }
  function stopAdding() {
    adding = false;
    closeCamForm();
    draft = null;
    setData('q-ghost', []);
    renderNew();
    if (map) { map.getCanvas().style.cursor = ''; }
    hidePanel();
  }

  function placeAt(lngLat) {
    const ll = [lngLat.lng, lngLat.lat];
    post('/api/snap', { lat: ll[1], lon: ll[0] }).then(function (snap) {
      const roads = (snap && snap.candidates) || [];
      if (snap.error || !roads.length) {
        showPanel('Новая камера', [el('div', snap.error ? 'Не получилось: ' + snap.error
                                       : 'Здесь нет дороги. Щёлкните точнее по проезжей части (приблизьте карту).', 'warnline'),
                                   (function () { const b = el('button', 'Отмена', 'ghost'); b.type = 'button';
                                                  b.addEventListener('click', stopAdding); return b; })()]);
        return;
      }
      const road = roads[0];
      const named = roads.filter(function (r) { return r.name; })[0];
      const street = road.name || (named && named.name) || '';
      const bearing = road.anchor ? road.anchor.bearing : 0;
      draft = { id: 0, point: ll, type: 'r', dir: Math.round(bearing) % 360, covers: 'both', lensSet: false, checks: [], zone: null,
                hours: null, bearing: bearing, axis: Math.round(bearing) % 360, limit: null };
      renderNew();
      cameraForm(street, road, null);
    });
  }

  var camForm = null;

  function closeCamForm() {
    if (camForm) { camForm.destroy(); camForm = null; }
  }

  function cardWords() {
    const parts = [draft.checks.length ? RMCamForm.words(draft.checks) : ({ r: 'радар', c: 'камера', i: 'интеллектуальная' }[draft.type])];
    parts.push(draft.covers === 'both' ? 'обе стороны' : 'одна сторона');
    return parts.join(', ');
  }

  function cameraForm(street, road, existing) {
    closeCamForm();
    const nodes = [el('div', street || 'улица без названия', 'muted')];
    if (!(existing && existing.base)) {
      nodes.push(el('div', 'Сдвинуть: потяните саму камеру на карте (синий кружок).', 'facing small'));
    } else {
      const moveIt = el('button', 'Сдвинуть камеру', 'ghost');
      moveIt.type = 'button';
      moveIt.addEventListener('click', function () {
        const base = existing.base, at = draft.point, kindOf = draft.type;
        closeCamForm();
        draft = null;
        startMove(base, at, kindOf);
      });
      nodes.push(moveIt);
    }
    nodes.push(el('div', 'Тип', 'fieldcap'));
    nodes.push(segmented(TYPES, draft.type, function (v) { draft.type = v; renderNew(); if (camForm) { camForm.refresh(); } }));
    const limitHolder = el('div');
    const limitCap = el('div', 'Ограничение скорости у камеры', 'fieldcap');
    const limit = document.createElement('select');
    [['', 'не знаю']].concat(LIMITS.map(function (v) { return [v, v + ' км/ч']; })).forEach(function (o) {
      const opt = document.createElement('option');
      opt.value = String(o[0]);
      opt.textContent = o[1];
      limit.appendChild(opt);
    });
    if (draft.limit) { limit.value = String(draft.limit); }
    limit.addEventListener('change', function () {
      draft.limit = limit.value ? parseInt(limit.value, 10) : null;
      if (camForm) { camForm.refresh(); }
    });
    const limitNote = el('div', '', 'muted');
    limitHolder.appendChild(limitCap);
    limitHolder.appendChild(limit);
    limitHolder.appendChild(limitNote);
    camForm = RMCamForm.mount({
      map: map, draft: draft, base: existing && existing.base ? existing.base : null, redraw: renderNew, get: getJson, post: post,
      editorUrl: function (p) { return BASE + '/editor#' + p[1].toFixed(5) + ',' + p[0].toFixed(5) + ',19'; },
      onLimit: function (visible) { limitHolder.hidden = !visible; },
    });
    camForm.nodes.forEach(function (n) { nodes.push(n); });
    nodes.push(limitHolder);
    if (!existing || (existing.base && !draft.limit)) {
      getJson('/api/limit?lat=' + draft.point[1].toFixed(6) + '&lon=' + draft.point[0].toFixed(6) +
              '&bearing=' + Math.round(draft.bearing)).then(function (now) {
        if (now && now.limit && !limit.value && draft) {
          limit.value = String(now.limit);
          draft.limit = now.limit;
          limitNote.textContent = 'Подставлено со знака на этой дороге — поправьте, если на месте другой.';
          if (camForm) { camForm.refresh(); }
        }
      });
    }
    nodes.push(el('div', existing && existing.base
      ? 'Изменения дойдут до водителей со следующим выпуском базы камер (его подписывает владелец).'
      : 'Камера попадёт к водителям со следующим выпуском базы камер (его подписывает владелец).', 'muted'));
    const row = el('div', '', 'acts');
    const ok = el('button', existing ? 'Сохранить' : 'Поставить камеру', 'primary');
    ok.type = 'button';
    ok.addEventListener('click', function () {
      const fault = camForm.problem();
      if (fault) { window.alert(fault); return; }
      ok.disabled = true;
      const card = camForm.payload();
      const wantLimit = camForm.limitVisible();
      const body = Object.assign({ lat: draft.point[1], lon: draft.point[0], type: draft.type,
                     speedLimit: wantLimit ? draft.limit : null, street: street,
                     cls: road ? road.cls : null, lanes: road ? road.lanes : null,
                     axis: road && road.anchor ? Math.round(road.anchor.bearing) % 180 : null }, card);
      const request = existing && existing.base
        ? post('/api/camera/edit', Object.assign({ id: existing.base, type: draft.type, speedLimit: wantLimit ? draft.limit : null }, card))
        : existing ? post('/api/camera/addition/act', Object.assign({ id: existing.id, action: 'update' }, body))
                   : post('/api/camera/add', body);
      request.then(function (answer) {
        if (answer.error) { ok.disabled = false; window.alert('Не получилось: ' + answer.error); return; }
        adding = false;
        closeCamForm();
        draft = null;
        map.getCanvas().style.cursor = '';
        showPanel(answer.unchanged ? 'Ничего не изменилось' : existing ? 'Камера изменена' : 'Камера поставлена', [
          el('div', answer.unchanged ? 'Всё как в базе — правка снята.'
                                     : 'Ждёт выпуска базы камер — на карте она с жёлтым кружком. Уйдёт к водителям со следующей выкаткой (раздел «Выкатка»).', 'muted')]);
        hideLater(6000);
        loadAdditions();
        loadEdits();
        refreshCameras();
      });
    });
    const cancel = el('button', 'Отмена', 'ghost');
    cancel.type = 'button';
    cancel.addEventListener('click', function () { closeCamForm(); stopAdding(); renderNew(); });
    row.appendChild(ok);
    row.appendChild(cancel);
    nodes.push(row);
    draft.form = { street: street, road: road, existing: existing };
    showPanel(existing && existing.base ? existing.title : existing ? 'Новая камера · №' + existing.id : 'Новая камера', nodes, true);
  }

  function showAddition(a) {
    if (a.status === 'released') {
      showPanel('Новая камера · уже в базе', [el('div', 'Вписана в базу как #' + a.baseId + ' (v' + a.baseVersion +
                                                  '). Дальше — как с обычной камерой.', 'muted')]);
      return;
    }
    const hasLens = a.dir !== null && a.dir !== undefined;
    const known = hasLens ? a.dir : (a.axis || 0);
    draft = { id: a.id, point: a.point, type: a.type, dir: Math.round(known) % 360, covers: a.covers || (hasLens ? 'own' : 'both'),
              lensSet: hasLens, checks: a.checks ? a.checks.slice() : [], zone: a.zone || null, hours: a.hours || null,
              bearing: known, axis: Math.round(known) % 360, limit: a.speedLimit };
    renderNew();
    cameraForm(a.street, null, a);
    const remove = el('button', 'Удалить эту камеру', 'danger');
    remove.type = 'button';
    remove.addEventListener('click', function () {
      if (!window.confirm('Убрать новую камеру №' + a.id + '? Она ещё не в базе — водители её не потеряют.')) { return; }
      post('/api/camera/addition/act', { id: a.id, action: 'withdraw' }).then(function (answer) {
        if (answer.error) { window.alert('Не получилось: ' + answer.error); return; }
        draft = null;
        showPanel('Камера убрана', []);
        hideLater(3000);
        loadAdditions();
      });
    });
    panel.appendChild(remove);
  }

  // Перенос существующей: значок становится перетаскиваемым, отпустили —
  // спрашиваем «перенести на N м?», дальше то же решение, что и в очереди.
  let mover = null;
  function startMove(id, at, kindOf) {
    if (popup) { popup.remove(); }
    if (mover) { mover.remove(); }
    // Тянут сам значок камеры (с синим ободком «в руке»), а не отдельную ручку.
    const handle = el('div', '', 'qmove');
    handle.style.backgroundImage = 'url("' + iconSvg(kindOf || 'c') + '")';
    handle.title = 'Тяните — перенести камеру';
    mover = new maplibregl.Marker({ element: handle, draggable: true }).setLngLat(at).addTo(map);
    mover.baseId = id;
    hideBase(id);
    const cancel = el('button', 'Отмена', 'ghost');
    cancel.type = 'button';
    cancel.addEventListener('click', function () { mover.remove(); mover = null; hideBase(null); hidePanel(); });
    showPanel('Перенос камеры #' + id, [el('div', 'Потяните камеру на карте (она в синем кольце) туда, где она стоит на самом деле. До 500 м. Для точного переноса приблизьте карту.', 'muted'), cancel]);
    mover.on('dragend', function () {
      const p = mover.getLngLat();
      const far = Math.round(metersApart(at, [p.lng, p.lat]));
      if (far > 500) {
        window.alert('Дальше 500 м телефоны перенос не примут — верните ближе.');
        mover.setLngLat(at);
        return;
      }
      if (!window.confirm('Перенести камеру #' + id + ' на ' + far + ' м? Она потеряет измеренный профиль дороги и будет предупреждать в обе стороны.')) {
        mover.setLngLat(at);
        return;
      }
      post('/api/move', { id: id, lat: p.lat, lon: p.lng }).then(function (answer) {
        if (answer.error) { window.alert('Не получилось: ' + answer.error); mover.setLngLat(at); return; }
        mover.remove();
        mover = null;
        hideBase(null);
        showPanel('Камера #' + id + ' перенесена на ' + far + ' м', [el('div', 'Ждёт публикации решений владельцем.', 'muted')]);
        hideLater(5000);
        refreshCameras();
      });
    });
  }

  function editBase(id, at) {
    if (popup) { popup.remove(); }
    getJson('/api/camera/' + id).then(function (cam) {
      if (!cam || !cam.id) { window.alert('Камера не загрузилась.'); return; }
      const edit = cam.edit;
      const lens = edit && edit.dir !== null && edit.dir !== undefined ? edit.dir : cam.lens;
      const known = lens !== null && lens !== undefined ? lens : (cam.axis !== null && cam.axis !== undefined ? cam.axis : 0);
      draft = { base: id, point: at, type: (edit && edit.type) || cam.kind || 'c', dir: Math.round(known) % 360,
                covers: (edit && edit.covers) || cam.covers || 'both', lensSet: lens !== null && lens !== undefined,
                checks: ((edit && edit.checks) || cam.checks || []).slice(), zone: (edit && edit.zone) || cam.zone || null,
                hours: (edit && edit.hours) || cam.hours || null,
                bearing: known, axis: Math.round(known) % 360,
                limit: (edit && edit.clearLimit) ? null : ((edit && edit.speedLimit) || cam.speedLimit || null) };
      renderNew();
      cameraForm(cam.title, null, { base: id, title: 'Камера #' + id });
      if (edit) {
        const undo = el('button', 'Отменить правку — оставить как в базе', 'ghost');
        undo.type = 'button';
        undo.addEventListener('click', function () {
          post('/api/camera/edit/cancel', { id: id }).then(function () {
            draft = null;
            showPanel('Правка снята', [el('div', 'Камера останется как в базе.', 'muted')]);
            hideLater(3000);
            loadEdits();
          });
        });
        panel.appendChild(undo);
      }
    });
  }

  function hideCamera(id) {
    if (!window.confirm('Скрыть камеру #' + id + ' у всех водителей? Она перестанет предупреждать.')) { return; }
    post('/api/camera/act', { id: id, action: 'hide' }).then(function (answer) {
      if (answer.error) { window.alert('Не получилось: ' + answer.error); return; }
      if (popup) { popup.remove(); }
      showPanel(answer.approval ? 'Скрытие ждёт второго модератора' : 'Камера #' + id + ' скрыта',
                [el('div', answer.approval ? 'Заявка ушла на «На подтверждение».' : 'Ждёт публикации решений владельцем.', 'muted')]);
      hideLater(5000);
    });
  }

  const addButton = document.getElementById('addcamera');
  if (addButton) {
    addButton.addEventListener('click', function (e) { e.preventDefault(); if (marking) { stopMarking(); } startAdding(); });
  }
  const markButton = document.getElementById('addmark');
  if (markButton) {
    markButton.addEventListener('click', function (e) { e.preventDefault(); startMarking('tripod'); });
  }
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape' && marking) { stopMarking(); }
    if (e.key === 'Escape' && (adding || draft)) { stopAdding(); }
    const tag = e.target && e.target.tagName;
    if ((e.key === 'r' || e.key === 'к') && tag !== 'INPUT' && tag !== 'SELECT' && tag !== 'TEXTAREA' && flipDraft()) {
      e.preventDefault();
    }
  });

  function bounds() {
    const placed = items.filter(function (it) { return it.lat !== null && it.lat !== undefined; });
    if (!placed.length) { return null; }
    const b = new maplibregl.LngLatBounds();
    placed.forEach(function (it) { b.extend([it.lon, it.lat]); });
    return b;
  }

  fetch(BASE + '/api/style?theme=light', { credentials: 'same-origin' })
    .then(function (r) { return r.json(); })
    .then(function (style) {
      if (!style || !style.sources) { throw new Error((style && style.error) || 'нет стиля'); }
      Object.keys(style.sources).forEach(function (name) {
        const source = style.sources[name];
        if (Array.isArray(source.tiles)) { source.tiles = source.tiles.map(absolute); }
      });
      if (style.glyphs) { style.glyphs = absolute(style.glyphs); }
      if (typeof style.sprite === 'string') { style.sprite = absolute(style.sprite); }
      ['center', 'zoom', 'bearing', 'pitch'].forEach(function (key) { delete style[key]; });
      map = new maplibregl.Map({ container: 'qmap', style: style, center: [69.28, 41.31], zoom: 11,
                                 dragRotate: false, attributionControl: { compact: true } });
      map.touchZoomRotate.disableRotation();
      map.addControl(new maplibregl.NavigationControl({ showCompass: false }), 'bottom-right');
      map.on('styleimagemissing', function (e) {
        if (!map.hasImage(e.id)) { map.addImage(e.id, { width: 1, height: 1, data: new Uint8Array(4) }); }
      });
      map.once('style.load', function () {
        addLayers();
        if (kind === 'cameras') {
          addAllCameras();
          addNewLayers();
          map.on('click', function (e) {
            if (marking) { markAt(e.lngLat); return; }
            if (adding) { placeAt(e.lngLat); }
          });
          map.on('zoomend', function () { renderCones(); placeConeHandle(); });
        }
        const b = bounds();
        if (b) { map.fitBounds(b, { padding: 60, maxZoom: 15, duration: 0 }); }
      });
      map.on('click', 'q-items', function (e) {
        const f = e.features && e.features[0];
        if (f) { select(f.properties.id, false); }
      });
      map.on('mouseenter', 'q-items', function () { map.getCanvas().style.cursor = 'pointer'; });
      map.on('mouseleave', 'q-items', function () { map.getCanvas().style.cursor = ''; });
    })
    .catch(function (error) {
      document.getElementById('qmap').innerHTML =
        '<div class="empty">Карта не загрузилась: ' + String(error.message || error) + '</div>';
    });

  if (document.querySelector('.snapnote')) { loadSuggestions(); }

  // Щелчок по карточке — показать на карте; по кнопке — решение.
  document.getElementById('qlist').addEventListener('click', function (e) {
    const target = e.target.closest('button[data-act]');
    const holder = e.target.closest('.card[data-id]');
    if (!holder) { return; }
    if (!target) {
      if (!e.target.closest('a, button, summary, input, select')) { select(holder.getAttribute('data-id'), true); }
      return;
    }
    e.preventDefault();
    if (target.getAttribute('data-act') === 'refine') {
      const it = itemOf(holder.getAttribute('data-id'));
      select(holder.getAttribute('data-id'), true);
      if (it && it.lat !== null) { editBase(parseInt(holder.getAttribute('data-id'), 10), [it.lon, it.lat]); }
      return;
    }
    const text = target.getAttribute('data-confirm');
    if (text && !window.confirm(text)) { return; }
    const action = target.getAttribute('data-act');
    const id = holder.getAttribute('data-id');
    target.disabled = true;
    const move = action === 'snap' ? moves[id] : null;
    fetch(BASE + (move ? '/api/move' : (ACT_URL[kind] || ACT_URL.cameras)), {
      method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(move ? { id: id, lat: move.point[1], lon: move.point[0] } : { id: id, action: action }),
    }).then(function (r) { return r.json().then(function (body) { return { ok: r.ok, body: body }; }); })
      .then(function (answer) {
        if (!answer.ok || answer.body.error) {
          target.disabled = false;
          window.alert('Не получилось: ' + (answer.body.error || 'сервер не ответил'));
          return;
        }
        const it = itemOf(id);
        if (it) { it.gone = true; }
        if (move) { move.done = true; renderMoves(); }
        setData('q-items', features());
        const acts = holder.querySelector('.acts');
        const text = answer.body.approval ? 'Ждёт подтверждения второго модератора' : (DONE[action] || 'Готово');
        if (acts) { acts.innerHTML = '<span class="tag ' + (answer.body.approval ? 'warn' : 'ok') + '">' + text + '</span>'; }
        holder.classList.add('done');
        holder.style.opacity = '0.55';
      }, function () {
        target.disabled = false;
        window.alert('Нет связи с сервером.');
      });
  });
})();
