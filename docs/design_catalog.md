# Каталог компонентов

Правила интерфейса — **`docs/design_language.md`** (утверждён владельцем 10.12):
принципы, сетка, три радиуса, роли кеглей и три веса, цвет по смыслу, значки и
плитки, экран за экраном, план внедрения. Здесь — только справочник: какой
компонент что рисует и как его проверяют. Где этот файл и язык дизайна
расходятся, прав язык дизайна.

Каталог — DEBUG-экран: ключ запуска `-designCatalog` (Xcode → Scheme → Arguments
или `simctl launch … -designCatalog`). Код — `RadarMap/DesignSystem/DesignCatalog.swift`,
там же `#Preview` на 375 pt (SE), ru/uz, день/ночь; переключатель «День / Ночь / Обе».

## Токены (`DesignSystem/Theme.swift`)

| Что | Токены |
|---|---|
| Сетка (2.1) | `Theme.Space.tight` 4 · `gap` 8 · `inset` 12 · `edge` 16 · `section` 24; строка — `RowMetrics` (16×12) |
| Радиусы (2.2) | `Theme.cornerPanel` 20 · `cornerInner` 12 · `cornerSmall` 8; круг — кнопки карты (`controlCircle`, 44) и монета камеры; капсула — только чипы выбора |
| Кегли (2.3) | шкала 12/15/19/24/30/38/46, роли — `TypeRole` (`hero` 46 … `axis` 12); текст — `Font.ui` (листы) и `Font.dense` (над картой), цифры — `numeral` / `denseNumeral`; рисунок от размера фигуры — `uiFree` / `numeralFree` |
| Веса (2.3) | `.bold`, `.semibold`, `.regular` |
| Цвет (2.4) | `Theme.*`; тон «требует внимания» — `Theme.attentionTone` |
| Кромка | `Theme.edgeOverMap` — панели и круги над картой (телефон и машина, днём 18 %), `Theme.edgePanel` — карточки в листах; теней нет |

## Значки и плитки (`IconTone`, раздел 3)

`IconBadge` 30 (в герое 44) рисует плитку тона: глиф тона (semibold) на мягкой
подложке, `IconTile`, радиус `cornerSmall` (от 44 — `cornerInner`). Тон задаётся
**только явно** (`tone:` у `RowContent`/`ListRowItem`/`CardHeader`/`EmptyState`/`ChoiceChip`);
без тона — нейтральная плитка. Выбора тона по символу или по цвету нет.

| Тон | Группа | Подложка день / ночь | Глиф день / ночь |
|---|---|---|---|
| `neutral` | всё, что не группа (корень Настроек и т.п.) | `quietFill` (#F2F2F2 / #313131 поверх листа) | `textSecondary` |
| `blue` | Дом, бензин, транспорт | #DBECFF / #183557 | #0163D7 / #5C9EFF |
| `teal` | метан | #DDF5FF / #184956 | #0274A1 / #0FC0F3 |
| `green` | ток (это топливо, а не «норма»), здоровье | #DBFBE8 / #18502E | #037F31 / #33D05F |
| `amber` | Работа, пропан, еда и покупки; «требует внимания» | #FFEDDC / #573418 | #AC5304 / #FF8745 |
| `red` | камера, «Добавить камеру», просрочено | #FFDCDF / #56181F | #CC0316 / #FE6358 |

Виды мест — `Venue.Kind.tone`, топливо машины — `VehicleEnergy.tone`, Дом/Работа —
`PlaceSlot.tone`. Глиф типа камеры (и явный `.red` с глифом типа) — монета
`CameraEmblem` (`CameraCoinView`), а не плитка. `textTertiary` — неприменимое:
тихий круг. На выбранном чипе (`accentFill`) плитка белая, глиф — дневной глиф
тона. Глиф без плитки (чип дока) — `tone.ink`. Проверки — `PaletteTests`
(глиф ≥ 4,5:1 к подложке и на белой плитке, чернила ≥ 4,5:1 к листу и тихой
плашке, ΔE ≥ 25 к цветам камер и жёлтому, тона различимы, цветной тон есть только
у групп) и `UnifiedPaletteTests` (ночь не неон).

## Отклик (`Pressable.swift`)

Отклик — только `PressableStyle(роль)`; второго стиля нажатия не заводить,
`UIImpactFeedbackGenerator` в действии кнопки не писать.

| Роль | Вибрация | Где |
|---|---|---|
| `.regular` | лёгкая | круг над картой, док, плашка, второе действие |
| `.primary` | средняя | «Поехали», «Начать поездку», «Отметить», тип отметки |
| `.cancel` | мягкая | «✕», «Отмена», «Не сейчас» |
| `.choice` | щелчок выбора | чип варианта, режим, день календаря, период |
| `.card` | лёгкая | карточка «Итогов» с переходом |
| `.row` | щелчок выбора, без сжатия | строка списка |
| `.ownFeedback` | нет | действие отвечает само: «Стоп», экран оповещения, «успех» |

Вибрация — до действия; недоступная кнопка приглушена стилем (своей `.opacity` не
добавлять); исход действия — отдельный `UINotificationFeedbackGenerator`, тогда
кнопке `.ownFeedback`. Чистое правило — `Models/TouchFeedback.swift`
(`TouchFeedbackTests`). Ни анимаций, ни вибраций на тиках GPS; вибрацию оповещения
о камере ничто не перекрывает. SF Symbols-эффекты — только о событии.

## Кнопки (`Controls.swift`, `Components.swift`)

| Компонент | Облик | Когда |
|---|---|---|
| `PrimaryButton` | жёлтая, 19 semibold, высота 52, `cornerInner` | одно главное действие экрана |
| `SecondaryButton` | `surface` + кромка, синий текст, `cornerInner` | второе действие рядом |
| `QuietButton` | `quietFill`, текст `textPrimary`; `.destructive` — текст `danger` | тихий второй ответ, «Не сейчас» |
| `PrimaryButton(tint: dangerFill)` | красная, белый текст | необратимое действие без подтверждения |
| `PillButton` | `quietFill`, `cornerInner`, 15 semibold, высота 44 | действие внутри карточки или строки |
| `CloseButton(label:)` | `xmark` в круге 30 `quietFill`, мишень 44 | все крестики |

## Строки, карточки, листы

- Строка — `ListRow` / `RowContent` (`ListRows.swift`): плитка 30 → зазор 12 →
  заголовок 15 → значение справа 15 (факт — bold, выбор — regular) → шеврон только
  у перехода; поля 16×12, высота от 44; группа — `RowGroup`, заголовок —
  `GroupTitle`, внутри карточки — `CardHeader`, пустое состояние — `EmptyState`.
- Карточка контента — `statCard()` (`cornerPanel`, поле `Space.edge`, кромка, без тени).
- Строки с действиями — `ActionRowGroup` + `rowHead()` + `RowFooter` + `RowDivider`.
- Лист — `SheetHeader` / `SheetPage` (заголовок 24 слева, «Готово» или крестик),
  короткая справка — `MapShortSheet`; страницы внутри листа — push в том же
  `NavigationStack` (у корня строка навигации скрыта, у вложенных — системная).
  Поиск под шапкой — `SheetSearchField` (поиск мест — сразу в фокусе, Настройки).
- Строка места — `PlaceRow` + `PlaceActions`: касание — одно действие (с маршрутом —
  заезд, без — маршрут, без геопозиции — карта), остальное — контекстное меню;
  стрелки в строке нет. Дом/Работа/Избранное — `MyPlacesList` (лист и Настройки).
- Страница Настроек — одна сноска и внизу `SettingsHelpLink` (вопрос «Помощи»,
  маршрут `help:<id>`); «Как это работает» в секциях нет.
- Графики — только `ChartStyle` (`ChartLegend`, `ChartCallout`, `MeterBar`).
- «Итоги»: вердикт у камер — `CameraVerdict` (Shared) и `ItogiVerdictLine`, одна
  формулировка в листе, «Поездка сохранена», виджете и Live Activity; балл —
  `ScoreWord` («86 · хорошо»), кольцо `RatingRing` — только в разборе рейтинга и
  на шеринге; «Как считаем» — одна страница `ItogiMethodPage` (вход `ItogiMethodLink`).
- Шеринг — `ShareCardShell` + `ShareHero` (тот же герой, что в «Итогах»).
- Вопрос на ходу — `RoadPromptCard` через очередь `RoadPromptPolicy`.

## Над картой

- `.mapSurface(shape)` — единственная подложка панели и чипа над картой: `Theme.surface`
  и кромка `edgePanel`, без тени и стекла; `SolidPanel` — то же для панели `cornerPanel`.
- `controlCircle()` / `CircleControl` — круг 44 с кромкой `edgeControl`.
- `MapChip` — `.mapSurface(Capsule())`, заголовок `.dense(15, .semibold)`.
- `ChoiceChip` — капсула; выбран — `accentFill`; `style: .tile` — `cornerInner`, высота 56.
- `StatusTag` — 12 semibold цветом состояния, глиф `Theme.symbol(level)`, `cornerSmall`.
- `.carPanel(shape)` (CarPlay) — та же подложка в машине.
- Док покоя — `IdleDockContent`: поле «Куда едем?» (`cornerInner`, 56) и
  нейтральная плитка «Итоги» с подписью, ниже чипы мест (капсула, мини-плитка
  22 тона места); не влезли — столбиком.
- «Ещё» — `TripMenuPanel`: шапка `MapPopoverHeader` (19 bold, крестик), строки
  текстом без плиток, подпись 15 — только если меняет решение. Какие строки —
  `TripMenuSlots` (в покое — только то, чего нет на экране).
- Погода — `WeatherTodayCard` (квадратная плитка, «Ливень · 6°») до «Понятно»,
  потом `WeatherTodayChip` в строке камеры; одна погода за раз.
- Часто меняющееся число — `liveNumber()`, не `.contentTransition(.numericText)`.

## Виджеты, Live Activity, часы

- `Font.widget` / `widgetNumeral` / `widgetFigure` (`Shared/WidgetType.swift`) — шкала
  12 / 15 / 19 / 24 / 30 / 38.
- Сетка и радиусы в расширениях — зеркало `Theme` (`Theme.Space`, `cornerPanel/Inner/Small`)
  в `RadarMapWidgets/WidgetStyle.swift` и `RadarWatch/WatchTheme.swift`.
- Столбики виджета — `WidgetDayBars`, кодировка графика героя «Итогов».
- `AlertLadder` — один тон тревоги для Live Activity, острова и часов.
- `WatchLink` — без связи расстояние и «Радар!» гаснут.
- `VoiceMode.title` — «Обо всех» / «При превышении» / «Без голоса» — везде; `AlertMode` —
  «Длина фраз: Авто / Коротко / Подробно».

## Сторож — `DesignLintTests`

Читает `Features/`, `CarPlay/`, `DesignSystem/`, `RadarMapWidgets/`, `RadarWatch/`.
Исключения (`Engine/`, `*Debug*`, `*Demo*`, картинки шеринга, `TripMapSnapshot`) —
в тесте с причиной; шеринг и снимок проверяются только на тени.

| Правило | Что ловит |
|---|---|
| R1 | кегль вне шкалы в `.ui/.dense/.numeral/.denseNumeral` (тернарник тоже); у `.widget/.widgetNumeral` — мини-шкала |
| R2 | `.system(size:)` вне `DesignSystem/` |
| R3 | системные текстовые стили |
| R4 | `.buttonStyle(.plain/.bordered/…)`; в виджетах и на часах `.plain` разрешён |
| R5 | радиус не из трёх токенов: число, переменная, арифметика с числом, прежние синонимы `Theme.corner*` |
| R6 | сырой белый и чёрный |
| R7 | вес `.heavy` / `.medium` / `.black` (шрифт, `weight:`, `fontWeight`, `.weight`) |
| R8 | `.shadow(` и `setShadow(` — везде, и в картинках шеринга; растры значков для движка — `lint:allow-file R8` |
| R9 | отступ числом в `padding`, `safeAreaPadding`, `contentMargins`, `listSectionSpacing`, `listRowInsets`, `spacing:` / `horizontalSpacing:` / `verticalSpacing:`, `Spacer(minLength:)` (ноль — не отступ) |
| R10 | цветной `tint:` у плитки (`IconBadge`, `RowContent`, `ListRowItem`, `CardHeader`, `EmptyState`, `PlaceRow`) без облика `.glyph`: цвет плитки — только `tone:` |
| R11 | капсула как форма поверхности вне `ChoiceChip` и `MapChip`; другой чип выбора — `// lint:allow чип выбора` |

Строка с `// lint:allow <причина>` не проверяется; `// lint:allow-file <причина>` снимает
файл целиком (рисунок: значок «я», знак лимита, отладка), `// lint:allow-file R6 <причина>` —
только своё правило. Нарушения, которые чистят этапы 1–6, — в `DesignLintTests.pending`
(правило → файл → этап); новый файл туда не попадает, вычищенный обязан уйти
(`testPendingListIsNotStale`); путь с опечаткой — тоже ошибка (кроме файлов виджетов и часов, которых нет на стенде).
