// Общий скрипт страниц панели. Файлом, а не встроенным: политика страниц
// разрешает только свои скрипты-файлы, и встроенные onclick и <script>
// молча не выполнялись — «Скрыть камеру» срабатывала без вопроса, фильтр
// «Изменений» не работал (14.12.2026).
(function () {
  'use strict';

  // Подтверждение необратимого: кнопка или форма с data-confirm.
  document.addEventListener('submit', function (event) {
    var button = event.submitter;
    var text = (button && button.getAttribute('data-confirm')) ||
      event.target.getAttribute('data-confirm');
    if (text && !window.confirm(text)) {
      event.preventDefault();
    }
  });

  // «Изменения OSM»: поиск по строкам, «выбрать все видимые», счётчик.
  var rows = Array.prototype.slice.call(document.querySelectorAll('.chg'));
  var find = document.getElementById('qfind');
  var picked = document.getElementById('picked');
  var all = document.getElementById('pickall');
  if (!rows.length) { return; }
  function visible(row) { return row.style.display !== 'none'; }
  function count() {
    if (!picked) { return; }
    var n = rows.filter(function (row) {
      var box = row.querySelector('.pick');
      return box && box.checked && visible(row);
    }).length;
    picked.textContent = n ? 'выбрано ' + n : '';
  }
  if (find) {
    find.addEventListener('input', function () {
      var want = find.value.trim().toLowerCase();
      rows.forEach(function (row) {
        row.style.display = !want || row.textContent.toLowerCase().indexOf(want) >= 0 ? '' : 'none';
      });
      count();
    });
  }
  if (all) {
    all.addEventListener('click', function () {
      var shown = rows.filter(visible);
      var turnOn = shown.some(function (row) {
        var box = row.querySelector('.pick');
        return box && !box.checked;
      });
      shown.forEach(function (row) {
        var box = row.querySelector('.pick');
        if (box) { box.checked = turnOn; }
      });
      count();
    });
  }
  rows.forEach(function (row) {
    var box = row.querySelector('.pick');
    if (box) { box.addEventListener('change', count); }
  });
})();
