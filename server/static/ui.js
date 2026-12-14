// Компоненты панели на Alpine (сборка без eval — работает с нашей CSP: в
// разметке только имена свойств и методов, логика — здесь).
//
//   <div x-data="dialog"> <button @click="show">…</button>
//     <div class="dialog" x-show="open" x-cloak> … <button @click="hide">Отмена</button> </div> </div>
//
//   <details x-data="menu" @click.outside="close"> — меню «Ещё», закрывается щелчком мимо.
document.addEventListener('alpine:init', function () {
  'use strict';
  /* global Alpine */
  Alpine.data('dialog', function () {
    return {
      open: false,
      show: function () { this.open = true; },
      hide: function () { this.open = false; },
      onKey: function (e) { if (e.key === 'Escape') { this.open = false; } },
    };
  });
  Alpine.data('menu', function () {
    return {
      close: function () { this.$el.removeAttribute('open'); },
    };
  });
  // Выбор каналов выпуска: кнопка показывает, сколько выбрано, и гаснет при нуле.
  Alpine.data('picker', function () {
    return {
      count: 0,
      init: function () { this.recount(); },
      recount: function () {
        this.count = this.$el.querySelectorAll('input[type=checkbox][name=channel]:checked').length;
      },
      get none() { return this.count === 0; },
      get label() { return this.count ? 'Выкатить выбранное (' + this.count + ')' : 'Выберите, что выкатить'; },
    };
  });
});
