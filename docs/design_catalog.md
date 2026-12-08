# Каталог компонентов и правила интерфейса

Каталог — DEBUG-экран: ключ запуска `-designCatalog` (Xcode → Scheme → Arguments
или `simctl launch … -designCatalog`). Код — `RadarMap/DesignSystem/DesignCatalog.swift`,
там же `#Preview` на 375 pt (SE), ru/uz, день/ночь. Каждый компонент подписан
именем и правилом применения; переключатель «День / Ночь / Обе» вверху.

## Правила

1. **Одно главное действие на экран.** Жёлтая `PrimaryButton` — одна. Второе
   действие рядом — `SecondaryButton`; «Отмена» — `SecondaryButton(touch: .cancel)`.
   Необратимое — `PrimaryButton(tint: Theme.dangerFill)`.
2. **Мишень 44 pt.** Круги над картой — `controlCircle()` / `CircleControl`
   (`Theme.controlSize`); мелкая подпись-кнопка — `tapTarget()`. Растёт область
   касания, не глиф.
3. **Отклик — только `PressableStyle(роль)`.** Второго стиля нажатия не заводить,
   `UIImpactFeedbackGenerator` в действии кнопки не писать — силу даёт роль:

   | Роль | Вибрация | Где |
   |---|---|---|
   | `.regular` | лёгкая | круг над картой, док, плашка, второе действие |
   | `.primary` | средняя | «Поехали», «Начать поездку», «Отметить», тип отметки |
   | `.cancel` | мягкая | «✕», «Отмена», «Не сейчас» (`Button(role: .cancel)` — сам) |
   | `.choice` | щелчок выбора | чип варианта, режим, день календаря, период |
   | `.card` | лёгкая | карточка «Итогов» с переходом |
   | `.row` | щелчок выбора, без сжатия | строка списка |
   | `.ownFeedback` | нет | действие отвечает само: «Стоп», экран оповещения, «успех» |

   Вибрация — генератором UIKit (подготовлен на касании вниз), когда кнопка
   сработала, и ДО действия: кнопка, которая действием убирает себя с экрана
   (старт поездки, тип отметки), иначе осталась бы без неё; прокрутка списка не
   «жужжит». Недоступная кнопка приглушена стилем — своей `.opacity` к
   `.disabled` не добавлять. Исход действия (ушло / отказ / сохранено) — отдельным
   `UINotificationFeedbackGenerator` в действии; если он звучит сразу, кнопке —
   `.ownFeedback`, иначе две вибрации сливаются в дребезг. «Уменьшение движения» —
   без масштаба, только затемнение; системные вибрации выключены — молчит система.
   Чистое правило — `Models/TouchFeedback.swift`, тест `TouchFeedbackTests`.
4. **Не на горячем пути.** Ни анимаций, ни вибраций на тиках GPS. Вибрацию
   оповещения о камере (`AlertPlayer.haptic(level:)`) ничто не перекрывает:
   кнопки экрана оповещения — `.ownFeedback`.
5. **SF Symbols-эффекты — только о событии**: галочка ушедшей отметки (`bounce`),
   отказ «Отметить» (`wiggle`). Не для украшения.
6. **Тень — на фоне-форме**, никогда на составном виде: `statCard` (без тени),
   `liftedBackground`, `controlCircle`, `SolidPanel`. Без стекла и материалов над
   движущейся картой. Часто меняющиеся числа — `liveNumber()`.
7. **Цвета — только из `Theme`.** Хексов в экранах нет. Синий `accent` — текст и
   ссылки, `accentFill` — выбранное, жёлтый `action` — главное действие. Красный
   на карте — только камера. Новый токен — в `PaletteTests`.
8. **Вопрос на ходу — только `RoadPromptCard` через очередь `RoadPromptPolicy`.**
   На экране один вопрос; камера выше всех, под ней отсчёт стоит. В поездке
   вопросом становится панель поездки, «Стоп» на это время скрыт. Синяя —
   согласие, тихая — второе, строка «промолчите — …» всегда.
9. **«…» — плитки `TripMenuPanel` в слое меню над картой**, не `Menu` и не
   лист: места постоянные (`TripMenuSlots`), неприменимая плитка бледнеет.
10. **«Итоги» — один язык значков и три состояния проезда** (аудит 05.11,
    вариант A). Значок строки — только SF Symbol из словаря `Icon`
    (`DesignSystem/Icons.swift`, список `Icon.itogiSymbols` проверяет
    `ItogiIconsTests`) в одной плашке `IconBadge` (круг `Theme.quietFill`, 30 pt
    в строках, 26 pt в полосах фактов); камера — глифом камеры (`CameraGlyph`)
    и цветом `Theme.Icon.camera`. Эмодзи и юникод-значков (₽ ✉ ⌂ ≋ ⛽ ⇢ ☺ ∞ 〰 ◉
    ✓) в разделе нет; на снимках карты галочка — `MapPicture.Dot.symbol`, а не
    «✓» шрифтом. Состояние проезда — `PassVerdict` (в лимите / на грани /
    превышение / лимит неизвестен): цвет `PassVerdict.tint` (через
    `Theme.role`), глиф `PassVerdict.symbol`, слово `PassVerdict.word`, легенда —
    `ItogiLegendDot` / `ChartLegend` (на графике «на грани» — полый красный
    кружок `ChartLegendItem.ring`). Синий `accent` — только у нажимаемого.
    Детали раздела — `Features/Trip/` (каркас 08.12):

    | Компонент | Где |
    |---|---|
    | `ItogiPeriodHero` | герой: «Пробег» км 38, «за рулём · поездки», «из них … в пробках ›», чип выбранного дня, график и строка «Карта проездов» |
    | `ItogiBarsChart` | километры по дням: «—» у пустого прошедшего дня, пунктир среднего, точки и легенда, у месяца — линия максимума |
    | `ItogiCalendarPage` | один календарь: клетка «дата / км / точка», рамка — сегодня |
    | `ItogiRowGroup` / `ItogiRow` | строки разделов с разделителями |
    | `ItogiGroupTitle` | подпись группы, у строк другого окна окно подписано |
    | `RatingRing` | кольцо 0–100 с подписью «из 100» (у поездки — «балл поездки» рядом) |

11. **Строка и карточка — одни на всё приложение** (план 08.12, п. 1.5–1.6).
    Строка — `ListRow` (`DesignSystem/ListRows.swift`; в «Итогах» тот же тип под
    именем `ItogiRow`): `IconBadge` 30 (необязателен) → зазор 12 → заголовок 15
    (semibold у объекта и перехода, regular у контрола) с подписью 12
    `textTertiary` → значение 15 (факт — bold `textPrimary`, выбор — regular
    `textSecondary`) → шеврон 12 только у перехода. Поля 16×12, высота от 44,
    разделитель `Theme.stroke` с отступом `RowMetrics.dividerLeading` (58, без
    значка — 16). Группа строк — `RowGroup`; тело без полей — `RowContent` (для
    `List`/`Form`). Заголовок группы над карточкой — `GroupTitle` (12 semibold),
    внутри карточки — `CardHeader`, пустое состояние — `EmptyState`. Карточка
    контента — `statCard()` (радиус 16, `Theme.cornerMedium`); радиусы — только
    токены `Theme.corner*`, мельче 28 pt — `cornerTiny`. Сторож —
    `DesignLintTests`: кегль только из шкалы 12/15/19/24/30/38/46.

## Кнопки (`DesignSystem/Controls.swift`, `Components.swift`)

Отклик — только `PressableStyle(роль)`; `.buttonStyle(.plain/.bordered/…)` вне `DesignSystem/` не пишем.

| Компонент | Облик | Когда |
|---|---|---|
| `PrimaryButton` | жёлтая, 19 semibold, высота 52, радиус 16 | одно главное действие экрана |
| `SecondaryButton` | `surface` + кромка, синий текст | второе действие рядом, согласие в вопросе |
| `QuietButton` | `quietFill`, текст `textPrimary`; `role: .destructive` — текст `danger` | тихий второй ответ, «Не сейчас», «Удалить…» перед подтверждением |
| `PrimaryButton(tint: dangerFill)` | красная, белый текст | необратимое действие без подтверждения |
| `PillButton` | капсула `quietFill`, 15 semibold синий, высота 44, поля 14 | действие внутри карточки или строки: «Оплатить», «Поправить», «Вернуть» |
| `CloseButton(label:)` | `xmark` 12 bold `textSecondary` в круге 30 `quietFill`, мишень 44, `.cancel` | все крестики панелей, баннеров, шапок меню |

«Зелёный / красный» вторым ответом не бывает: «Стоит» — `SecondaryButton`, «Уже нет» — `QuietButton`.

## Чипы, теги, панели над картой

- `ChoiceChip` (выбор): капсула, 15 semibold; выбран — `accentFill` + `onAccentFill`, иначе
  `quietFill` + `textPrimary`; рисунок 36, мишень 44, `PressableStyle(.choice)`, `.isSelected`.
  `style: .tile` для сеток: глиф 19 над подписью 12, `cornerSmall`, высота 56.
- `StatusTag` (не нажимается): 12 semibold цветом состояния, глиф `Theme.symbol(level)`,
  капсула `quietFill`, поля 8×4.
- Чип над картой (`MapChip`): `.mapSurface(Capsule())`; заголовок `.dense(15, .semibold)`, подпись
  `.dense(12)`; `minHeight` 44 у нажимаемого, 36 у справочного.
- `.mapSurface(shape)` — единственная подложка панели и чипа над картой:
  `liftedBackground(Theme.surface)` + `strokeBorder(Theme.edgePanel, 1)`. `SolidPanel` — то же
  для прямоугольника.
- Переключатель 2–3 режимов — системный `Picker(.segmented)`.

## Единые правила 1.1–1.13

Полный текст и причины — в `docs/plan_design_unify_2026-12-08.md`, раздел 1.

1. **1.1 Цвет — по смыслу.** `accent` — нажимаемое и «своё», `action` — одна главная кнопка,
   `danger` — камера, штраф, ошибка, `warning` — внимание и деньги, `success` — норма. Форму
   красят `*Mark`, текст — обычные токены. Белое на заливке — `Theme.onAccentFill`; сырые
   `Color.white/.black`, `.foregroundStyle(.white/.black/.secondary/.primary)` вне `DesignSystem/`
   запрещены (исключение — `// lint:allow <причина>`).
2. **1.2 Шрифт — семь ступеней** 12 / 15 / 19 / 24 / 30 / 38 / 46. Над живой картой — `.dense`,
   в листах — `.rounded`. `.system(size:)` и системные текстовые стили вне `DesignSystem/`
   запрещены; рисунок от размера фигуры — `roundedFree` / `numeralFree`.
3. **1.3 Отступы и радиусы.** Шаг 2 pt; поля 16; строка 16×12. Радиусы — токены `Theme.corner*`
   (`Panel` 24, `Medium` 16, `Small` 12, `Control` 14, `Tiny` 6, чипы — `Capsule()`).
4. **1.4 Значок.** Только SF Symbols через `Icon`; плашка `IconBadge` 30 (в герое 44); цвет глифа
   `textSecondary`, цветной — только по смыслу `Theme.Icon`. Эмодзи в тексте нет.
5. **1.5 Строка** — `ListRow`: 16×12, значок → текст 12, значение справа 15, шеврон только у перехода.
6. **1.6 Карточка и заголовки.** `statCard()`, группа — `GroupTitle` / `FormHeader`, внутри
   карточки — `CardHeader`. Настройки — `Form` + `settingsPage()`.
7. **1.7 Кнопки.** Отклик — только `PressableStyle(роль)`. `PrimaryButton`, `SecondaryButton`,
   `QuietButton`, `PillButton`, `CloseButton`. Кнопка в строке `List` рядом с другой —
   `.borderless // lint:allow строка List`.
8. **1.8 Чипы, теги, панели над картой.** `ChoiceChip`, `StatusTag`, `MapChip`, подложка —
   `.mapSurface(shape)`; переключатель 2–3 режимов — `Picker(.segmented)`.
9. **1.9 Пустое состояние** — `EmptyState` (значок 44, заголовок 15 semibold, не больше двух строк).
10. **1.10 Листы.** `NavigationStack`, заголовок `.inline`, «Готово», фон `Theme.background`,
    короткая справка — `MapShortSheet`.
11. **1.11 Тексты.** Сноска — одно предложение; подробности — в `SettingsExplainer`; пустое
    состояние — до двух строк; сказанное на экране в сноске не повторяем.
12. **1.12 Графики** — только `ChartStyle` (`ChartLegend`, `ChartCallout`, `MeterBar`); образец —
    `ItogiBarsChart`.
13. **1.13 Сторож.** `DesignLintTests` читает `Features/`, `CarPlay/`, `DesignSystem/` целиком;
    исключения (`Engine/`, `ApproachAlertView`, `*Debug*`, `*Demo*`, картинки шеринга,
    `TripMapSnapshot`) перечислены в тесте с причиной. Правила R1–R6; строка с
    `// lint:allow <причина>` не проверяется.
