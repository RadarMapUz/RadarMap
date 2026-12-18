# Кобальт — этапы внедрения (18.12.2026)

Источник: `docs/cobalt_ux_plan_2026-12-18.md` (план владельца). Ветка `feat/cobalt-1218`
от `testflight/2.5.9` (4618a41a), рабочая копия `~/Zafar/RadarMap-wt/cobalt-1218`.
Финал: версия 2.6.0, сборка 200, пуш `testflight/2.6.0` (слово владельца дано 18.12).
Выкладка на сервер, если понадобится, разрешена владельцем 18.12.

Исследовательские этапы плана (0–2, 7: интервью, дневник, A/B, оплата) — не код,
в этот релиз не входят. Этап 6 (переходы) — уже сделан в 2.5.9 (лист камеры).

Проверка каждого этапа: typecheck (app debug+release, tests, widgets, watch),
стенд Catalyst (PaletteTests, DaylightPaletteTests, DesignLint, Motion, RawColorLint
и затронутые наборы). Пороги тестов не снижать.

## Этап 1. Палитра «Кобальт» — числа
- [x] WidgetPalette/Theme: background, surface, surfaceTop(новый), textPrimary/Secondary/Tertiary,
      accent, action/onAction (кобальт днём, светло-синий ночью), actionPressed, accentFill,
      onAccentFillSecondary, selectedSurface/onSelected/outline (новые роли), warning/danger/success/fills.
- [x] RouteColors.body → #1866E3 / #70A8FF (кайма тёмная сохраняется: белая сливается с полотном, 21.10).
- [x] Assets: AccentColor → accent, LaunchBackground → светлый/тёмный.
- [x] PaletteTests: убрать «жёлтое действие» из комментариев/проверок, добавить новые пары плана.
- [x] CarPlay: карточка манёвра (≥7:1 к белому), картинки кнопок CarPlay с action.

Итог этапа 1: ночная лента 3D оставлена на своём числе #1E5DC4 (кобальтовый accentFill сливался
с асфальтом), бирюзовый глиф плитки днём #0070B7 (нейтральный стал сине-серым), правило
«плитка ≠ жёлтое действие» снято — действие теперь синее, кнопку отличает форма.

## Этап 2. Кнопки и общие компоненты
- [x] PrimaryButton по роли (action/onAction, dangerFill, successFill), pressed = actionPressed,
      disabled/loading.
- [x] SecondaryButton, выбранная строка (selectedSurface + галочка), outline у полей.
- [x] «Радар!» (ReportButton/ReportRadarButton): после ухода жёлтого из action — своя заметность,
      пары заливка/глиф во всех вспышках (ok/no/отмена) в обеих темах.
- [x] Reduce Transparency → сплошные поверхности.

Итог этапа 2: PrimaryButton с ролями action/danger/success, нажатие — actionPressed,
недоступная — нейтральная, загрузка — индикатор и запрет повтора. Отказ «Радар!» — обращённая
нейтральная пара. Выбранная строка настроек — selectedSurface + галочка onSelected. Стекла в
приложении уже нет (Reduce Transparency не нужен). Осталось на этап 4: строки Form в
настройках берут системный серый #1C1C1E ночью, а не Theme.surface.

## Этап 3. Основная поездка
- [ ] Строка готовности на карте в покое (реальное состояние: оповещения / звук выключен /
      только на экране / GPS не готов), «Начать поездку» + «Куда едем?» (вариант 1 плана).
- [ ] NavigationHUD/SpeedHUD: нет лимита — нейтрально, без ложного «в норме».
- [ ] ApproachAlertView: полная фиксированная тёмная пара фона и текста.
- [ ] CameraDetailSheet: «Маршрут сюда» = action, «Открыть в Картах» — вторичная; ряд обратной
      связи вертикально на узкой ширине/крупном тексте.

## Этап 4. Остальные поверхности
- [ ] ShareCardShell: фиксированная тёмная пара кобальта; TripMapSnapshot — Theme.route.
- [ ] Виджеты, Live Activity, часы — через WidgetPalette, проверить прямые цвета.
- [ ] Поиск/Мои места/настройки/календарь: выбранное = selectedSurface + галочка.
- [ ] Стиль карты: маршрут в make_style.py (если там свой) → пересобрать JSON (`--app`).

## Этап 5. Проверка и релиз
- [ ] Все пять целей typecheck, стенд, независимое ревью, правки по ревью.
- [ ] 2.6.0 / 200, пуш testflight/2.6.0.
