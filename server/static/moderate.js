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
                 extend: 'Метка продлена', block: 'Источник заблокирован', unblock: 'Источник разблокирован' };
  let map = null;
  let selected = null;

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
    ['q-items', 'q-sel', 'q-points'].forEach(function (id) {
      if (!map.getSource(id)) { map.addSource(id, JSON.parse(JSON.stringify(empty))); }
    });
    map.addLayer({ id: 'q-points', type: 'circle', source: 'q-points',
                   paint: { 'circle-radius': 4, 'circle-color': '#5b616b', 'circle-opacity': 0.7,
                            'circle-stroke-color': '#fff', 'circle-stroke-width': 1 } });
    map.addLayer({ id: 'q-sel', type: 'circle', source: 'q-sel',
                   paint: { 'circle-radius': 15, 'circle-color': '#0b62d0', 'circle-opacity': 0.18,
                            'circle-stroke-color': '#0b62d0', 'circle-stroke-width': 2 } });
    map.addLayer({ id: 'q-items', type: 'circle', source: 'q-items',
                   paint: { 'circle-radius': ['interpolate', ['linear'], ['zoom'], 9, 4, 17, 8],
                            'circle-color': ['get', 'colour'],
                            'circle-stroke-color': '#fff', 'circle-stroke-width': 2 } });
    setData('q-items', features());
    if (selected) { select(selected, false); }
  }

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
    const text = target.getAttribute('data-confirm');
    if (text && !window.confirm(text)) { return; }
    const action = target.getAttribute('data-act');
    const id = holder.getAttribute('data-id');
    target.disabled = true;
    fetch(BASE + (ACT_URL[kind] || ACT_URL.cameras), {
      method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: id, action: action }),
    }).then(function (r) { return r.json().then(function (body) { return { ok: r.ok, body: body }; }); })
      .then(function (answer) {
        if (!answer.ok || answer.body.error) {
          target.disabled = false;
          window.alert('Не получилось: ' + (answer.body.error || 'сервер не ответил'));
          return;
        }
        const it = itemOf(id);
        if (it) { it.gone = true; }
        setData('q-items', features());
        const acts = holder.querySelector('.acts');
        if (acts) { acts.innerHTML = '<span class="tag ok">' + (DONE[action] || 'Готово') + '</span>'; }
        holder.classList.add('done');
        holder.style.opacity = '0.55';
      }, function () {
        target.disabled = false;
        window.alert('Нет связи с сервером.');
      });
  });
})();
