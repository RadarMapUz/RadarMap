# План 08.12: единый дизайн всех разделов

Только план, код не менялся. Аудит сделан по рабочей копии `169-itogi-redo` 08.12, включая
незакоммиченную работу 169: `DesignSystem/ChartStyle.swift`, `ItogiBarsChart.swift`, строку
`ItogiRow` 16×12 с разделителем от 58. Номера строк даны на эту дату. После влития 169 они
могут сдвинуться — ищите по фрагменту кода из пункта.

Владелец просит: «красиво, единый дизайн, понятный». Эталон языка — новые «Итоги»
(вариант «Карта периода»). Их файлы этот план не трогает.

## 0. Как выполнять

- Каждый этап — своя ветка `plan/<номер>-<имя>` и своя рабочая копия от свежего `main`.
  Начинать **после влития 169**: из него приходят `ChartStyle.swift`, `ItogiBarsChart` и
  строка 16×12.
- Файлы «Итогов» не правим, если этап не называет их явно: `TripStatsSheet*`, `Itogi*`,
  `ItogiPeriodHero`, `MonthCalendarCard`, `TripStatsCards`, `TripHistorySection`,
  `AllTripsSheet`, `SharePreviewSheet`, `StatsInfoSheets`, `PeriodMapSheet`, `PeriodShareCard`,
  `TripShareCard`, `AchievementShareCard`, `WeeklyGoalCard`, `WorkShiftsCard`,
  `Commute{Card,AccuracyCard,LossCard,Questions}`, `MaintenanceCard`, `TripEnergyCard`.
- Не трогать: алерт-движки (`LocationGates`, `AlertEngine`, `AlertPolicy`, `RoadCorridor`,
  `LocationFilter`, `PassTracking`, `AlertPlayer`), `ApproachAlertView` (экран тревоги
  закреплён тёмным, белые прозрачности на графите там законны), стиль движка карты, CI.
- Меняется только облик, поведение то же. Ни одна строка интерфейса не пропадает молча.
  Изменённая или новая строка — это ключ ru и перевод uz в `Shared/Localizable.xcstrings`
  (латиница, апостроф по `UzbekApostropheTests`); старый ключ удалить.
- Коммит — одна строка `style(ui): …` по-русски, без трейлеров. Пуш — только по слову владельца.
- **Проверка каждого этапа** (все три пункта):
  1. Типы. `mcp__xcode__BuildProject`. Если Xcode недоступен — `swiftc -typecheck` по рецепту
     проекта (`-default-isolation MainActor`, `-enable-upcoming-feature MemberImportVisibility`,
     `-F …MapLibre.xcframework…`), в DEBUG и в релизе.
  2. Тесты: `DesignLintTests` (появится в 170), `TypeScaleTests`, `PaletteTests`,
     `UnifiedPaletteTests`, `TapTargetTests`, `TouchFeedbackTests`, `ItogiIconsTests`, плюс
     названные в этапе. Без Xcode — стенд Catalyst `~/RadarMapBuild/stand_recipe/tests.sh`
     (падение `TypeScaleTests` на стенде ложное и известное).
  3. Снимки «до/после» ключами запуска из этапа: iPhone SE (375 pt) и 16 Pro, ночь и день,
     плюс один снимок с системным кеглем AX3 (строки должны переноситься, а не обрезаться).
     Владельцу показывать пары ночью, рабочие снимки держать у себя.

**Механическая замена кегля.** Число вне шкалы в `.rounded/.dense/.numeral/.denseNumeral`
и так прижимается к ступени (`Font.snapType`). Если вписать ступень, которая и так
рисуется, вид не изменится. Скрипт делает это по списку файлов:

```
perl -pi -e 'sub snap{my $s=shift; my @t=(12,15,19,24,30,38,46); return 12 if $s<=12; return 46 if $s>=46; my($b,$g)=(46,1e9); for(@t){my $d=abs($_-$s); if($d<=$g){$g=$d;$b=$_}} $b} s/\.(rounded|dense|numeral|denseNumeral)\((\d+)(?=[,)])/".$1(".snap($2)/ge' ФАЙЛЫ
```

Таблица «вписано → рисуется»: 9–13 → 12; 14, 16 → 15; 17, 18, 20, 21 → **19**; 22, 26 → 24;
28 → 30; 34 → 38; 44 → 46. Из таблицы видна главная беда: подпись `13` рисуется 12, а
соседняя `14` — 15, то есть крупнее заголовка рядом. Заголовок `17` рисуется 19, хотя автор
хотел «чуть больше 15». Поэтому каждый этап делает два шага:
- (а) скрипт, вид не меняется;
- (б) правка по роли из таблицы 1.2 — это и есть видимое выравнивание.

## 1. Единые правила

### 1.1 Цвет — только по смыслу

| Токен | Значит | Где нельзя |
|---|---|---|
| `Theme.accent` (#0B62D0 / ночью #5FA2FF) | нажимаемое, выбранное, маршрут, «своё» | значение справа в строке, подпись, число-факт |
| `Theme.accentFill` + `onAccentFill` | выбранный чип, синяя карточка манёвра | текст на фоне |
| `Theme.action` + `onAction` | одна главная кнопка экрана (`PrimaryButton`) | всё остальное |
| `Theme.danger` / `dangerFill` | камера, штраф, превышение, ошибка, удаление | голосование, украшение, «плохо» без штрафа |
| `Theme.warning` / `warningMark` | внимание, «на грани», деньги (`Theme.Icon.money`) | — |
| `Theme.success` | норма, «в лимите», готово | «да» в вопросе (вопрос — синий/тихий, правило 8 каталога) |
| `textPrimary` / `textSecondary` / `textTertiary` | заголовок / пояснение / подпись, сноска, ось | — |
| `surface` / `background` / `quietFill` | карточка / фон экрана / плашка значка, чип, тихая кнопка | — |
| `stroke` / `edgePanel` / `edgeControl` | разделитель / кромка карточки и панели / кромка круга | — |

- Форму (точку, столбик, кольцо) красят `*Mark`-варианты (`warningMark`,
  `PassVerdict.mark`), текст — обычные токены.
- `Color.white`, `Color.black`, `.foregroundStyle(.white/.black/.secondary/.primary)` вне
  `DesignSystem/` запрещены. Белое на заливке — `Theme.onAccentFill`. Исключения
  (`ApproachAlertView`, картинки для шеринга, эмодзи-аватар) помечаются `// lint:allow <причина>`.
- Глобальный акцент UIKit (`Assets.xcassets/AccentColor`) сейчас неоновый циан #3CDCFF.
  Им красятся системные листы «Поделиться», `UIAlertController`, курсор UIKit. Должен быть
  `Theme.accent` (этап 171).

### 1.2 Шрифт — семь ступеней, роль решает кегль

| Ступень | Роль | Функция |
|---|---|---|
| 46 heavy | главное число экрана, одно (пробег «Итогов», балл в `TripEndCard`) | `numeral` / `denseNumeral` |
| 38 | резерв: число на пустом большом экране | `numeral` |
| 30 heavy | главное число карточки (сумма штрафов, рейтинг в кольце) | `numeral` |
| 24 bold | заголовок своего экрана без навбара (онбординг, мастер, «Что нового»), число второго уровня | `rounded` / `numeral` |
| 19 semibold | текст кнопок `Primary/Secondary/Quiet`, заголовок карточки-героя листа, число в полосе фактов | `rounded` |
| 15 | тело. Заголовок строки: semibold, если строка — объект или переход; regular, если контрол (Toggle, Picker, ползунок). Значение справа. Текст пустого состояния. `PillButton` (semibold) | `rounded` |
| 12 | подпись под заголовком, сноска, ось, легенда, заголовок группы (semibold), `StatusTag` (semibold) | `rounded` |

- Над живой картой (панели, чипы, HUD, CarPlay) — `.dense` / `.denseNumeral`. В листах и на
  экранах — `.rounded` / `.numeral`.
- В коде пишутся только ступени из таблицы. Вне `DesignSystem/` запрещены:
  `.system(size:)`, `.font(.footnote/.subheadline/.caption/.caption2/.headline/.body/.callout/.title*/.largeTitle)`.
  Они идут мимо шкалы и мимо потолков системного кегля. Исключения — `roundedFree` /
  `numeralFree`: рисунок, кегль которого считается от размера фигуры (глиф в кружке,
  аватар, снимок карты, карточка шеринга).
- Цифры, которые меняются, — `.monospacedDigit()`. Цифры, которые меняются каждый фикс, —
  `liveNumber()`, не `numericText`.

### 1.3 Отступы и радиусы

- Шаг 2 pt, нечётного не бывает.
- Экран: поля по бокам 16, между карточками 16. Внутри карточки 16. Строка 16×12. Значок →
  текст 12. Заголовок → подпись 2.
- Радиусы — только токены:
  - `Theme.cornerPanel` 24 — панель во всю ширину над картой;
  - `cornerMedium` 16 — карточка, кнопка, плавающая карточка над картой;
  - `cornerSmall` 12 — поле ввода, плитка, внутренний блок;
  - `cornerControl` 14 — «Радар!» и «Стоп»;
  - **новый `cornerTiny` 6** — элементы мельче 28 pt (ячейки полос, образцы легенды);
  - `Capsule()` — чипы и пилюли.
- Сырые числа 8, 10, 13, 18, 22 и т. п. запрещены.
- `statCard()` по умолчанию становится 16/16 (сейчас радиус по умолчанию 24): эталон «Итогов» —
  карточки радиуса 16. 19 вызовов `statCard(padding: 14, radius: Theme.cornerMedium)` в
  разделах заменяются на `statCard()`.

### 1.4 Значок

- Только SF Symbols. Новые имена — через словарь `Icon` (`DesignSystem/Icons.swift`).
- Плашка `IconBadge` (круг `quietFill`): 30 — в строках и заголовках карточек, 44 — в герое
  и пустом состоянии. Других размеров нет. Сейчас встречаются 29, 32, 34, 36, 40.
- Цвет глифа по умолчанию `textSecondary`. Цвет — только по смыслу (`Theme.Icon`): камера
  красная, время и путь синие, деньги янтарные, своя норма зелёная.
- Камера — `CameraIcon` / `CameraGlyph`: 30 в строке, 44 в шапке листа.
- Плитки настроек (графитовый квадрат 29 с белым глифом, `SettingsIcon`) уходят: тоже `IconBadge 30`.
- Эмодзи и юникод-пиктограммы (✓ ✕ ★ ⚠ ⛽ ₽) в тексте интерфейса запрещены. Разрешены
  разделитель `·`, многоточие `…` и `→` в путях вида «Настройки → Язык».

### 1.5 Строка

Одна строка на всё приложение — `ListRow` (бывшая `ItogiRow`, переезжает в
`DesignSystem/ListRows.swift`):

```
HStack(spacing: 12) {
  IconBadge(30)?                         // необязателен
  VStack(spacing: 2) { title 15 (semibold | regular), caption 12 textTertiary }
  Spacer(minLength: 8)
  value 15 — факт: bold textPrimary monospacedDigit; выбор: regular textSecondary
  chevron 12 semibold textTertiary       // только у строки-перехода
}
.padding(.horizontal, 16).padding(.vertical, 12).frame(minHeight: 44)
```

- Разделитель — `Theme.stroke`. Отступ слева вычисляется:
  `RowMetrics.dividerLeading = 16 + 30 + 12 = 58`, у строки без значка — 16.
- Строка с действием — `Button` + `PressableStyle(.row)`.
- В системном `List`/`Form` строка без своих полей: поля даёт список. Разделитель
  выравнивается так: `.alignmentGuide(.listRowSeparatorLeading) { $0[.leading] + 42 }`.

### 1.6 Карточка и заголовки

- Карточка контента — `statCard()`: `surface`, кромка `edgePanel`, без тени.
- **Заголовок группы** над карточкой — `GroupTitle` (бывший `ItogiGroupTitle`):
  12 semibold `textSecondary`, обычный регистр. В `Form` то же самое даёт `FormHeader`
  (`.textCase(nil)`). Сноска под секцией `Form` — `FormFooter`: 12 `textTertiary`, одно
  предложение. Пояснение внутри секции — `FormNote`: 12 `textSecondary`.
- **Заголовок внутри карточки** — `CardHeader(symbol?, title, caption?, accessory)`:
  `IconBadge 30`, заголовок 15 semibold `textPrimary`, подпись 12 `textSecondary`,
  справа аксессуар. До содержимого 12.
- `SectionHeader` (14 → рисуется 15, `textSecondary`) остаётся только в файлах «Итогов». В
  разделах его заменяет `CardHeader` или `GroupTitle`.
- Список-контролы (настройки, формы ввода) — системный `Form` с модификатором
  `settingsPage()`: шрифт 15, поля 16, интервал секций 16, фон `background`, строки
  `surface`. Скругление секций системное, не подгоняем: переписывать 30 страниц ради
  радиуса — значит потерять клавиатуру, свайп-удаление и встроенные `Picker`.
  Контент (числа, поездки, штрафы) — `ScrollView` + `statCard` / `RowGroup`.

### 1.7 Кнопки

Отклик — только `PressableStyle(роль)`. Вне `DesignSystem/` запрещены
`.buttonStyle(.plain/.bordered/.borderless/.borderedProminent)`. Исключение — кнопка в
строке `List`, если иначе касание забирает вся строка: проверить на симуляторе, затем
`.borderless // lint:allow строка List`.

| Компонент | Облик | Когда |
|---|---|---|
| `PrimaryButton` | жёлтая, 19 semibold, высота 52, радиус 16 | одно главное действие экрана |
| `SecondaryButton` | `surface` + кромка, синий текст | второе действие рядом, согласие в вопросе |
| **`QuietButton`** (новая) | `quietFill`, текст `textPrimary`; `role: .destructive` → текст `danger` | тихий второй ответ, «Не сейчас», «Удалить…» перед подтверждением |
| `PrimaryButton(tint: dangerFill)` | красная, белый текст | необратимое действие без подтверждения |
| **`PillButton`** (новая, из `StatusBanner`) | капсула `quietFill`, 15 semibold синий, высота 44, поля 14 | действие внутри карточки или строки: «Оплатить», «Поправить», «Вернуть», «Сделано» |
| Действие строкой в `Form` | `Button` с текстом 15, цвет из `tint` | «Вернуть все», «Проверить обновления» |
| **`CloseButton`** (новая) | `xmark` 12 bold `textSecondary` в круге 30 `quietFill`, мишень 44, `.cancel` | все крестики панелей, баннеров, шапок меню |

Двух ответов «зелёный / красный» нет: «Стоит» — `SecondaryButton`, «Уже нет» — `QuietButton`
(правило 8 каталога).

### 1.8 Чипы, теги, панели над картой

- **`ChoiceChip`** (выбор): капсула, 15 semibold. Выбран — `accentFill` +
  `onAccentFill`, иначе `quietFill` + `textPrimary`. Рисунок 36, мишень 44,
  `PressableStyle(.choice)`, `.isSelected`. Вариант `.tile` для сеток: глиф 19 над подписью
  12 semibold, `cornerSmall`, высота 56.
- **`StatusTag`** (не нажимается): 12 semibold цветом состояния, глиф `Theme.symbol(level)`,
  капсула `quietFill`, поля 8×4.
- **`MapChip`** (чип над картой): `.mapSurface(Capsule())`. Заголовок `.dense(15, .semibold)`,
  подпись `.dense(12)`. Слева 8, если есть кружок-глиф 28, иначе 14; справа 14.
  `minHeight` 44 у нажимаемого, 36 у справочного.
- **`.mapSurface(shape)`** = `liftedBackground(Theme.surface, in: shape)` +
  `strokeBorder(Theme.edgePanel, 1)`. Это единственная подложка панели и чипа над картой
  (`SolidPanel` — то же для прямоугольника). Сейчас кромки трёх видов: `edgePanel`
  `strokeBorder`, `Theme.stroke` `.stroke`, без кромки.
- Переключатель 2–3 режимов — системный `Picker(.segmented)`, как в «Штрафах» и рейтинге.

### 1.9 Пустое состояние

`EmptyState(symbol, title, message, action?)`:
- `IconBadge 44`, заголовок 15 semibold, текст 15 `textSecondary` по центру, не больше двух строк;
- кнопка — `SecondaryButton`;
- в карточке — `statCard(padding: 24)`;
- в `List` — без карточки, `.listRowBackground(Color.clear)`.

Им заменяется `ContentUnavailableView` (у неё заголовок title2 мимо шкалы) и три самодельных
карточки.

### 1.10 Листы

- Лист — `NavigationStack`, заголовок `.inline`, «Готово» в `.confirmationAction`, фон
  `Theme.background`, поля содержимого 16.
- Короткая справка — `MapShortSheet` (его поля 20 → 16).
- Свой заголовок без навбара — 24 bold.

### 1.11 Тексты

- Сноска под секцией — одно предложение.
- Подробности — в `SettingsExplainer`: не больше трёх пунктов, каждый до двух строк на SE
  (около 110 знаков).
- Пустое состояние — до двух строк.
- Сноска «оценка, не постановление» — одной строкой, остальное в «Как считаем».
- Повторять в сноске то, что уже сказано на экране, нельзя.

### 1.12 Графики — `ChartStyle`

`DesignSystem/ChartStyle.swift` (приходит из 169) — единственный источник облика графиков.
Этап 172 дополняет его:

| Элемент | Правило |
|---|---|
| Столбик | `bar` нейтральный, выбранный — `selected` (= `accent`), остальные при выборе — `barMuted`. Радиус `barRadius` 5, у плотных (≥ 24 столбиков) — `cornerTiny`. Пустой день — заглушка 3 pt `empty`, будущий — пунктир `future`. Цветом состояния столбик не красится: состояние — точка над ним (`over` красная, `edge` жёлтая, диаметр `markDiameter`) |
| Линия | `line` = `accent`, толщина 2, `.monotone`. Площадь под линией — `area` = `accent` 0,12, только у профилей (скорость по пути) |
| Опорная линия («обычно», «норма») | `reference` = `textTertiary`, `referenceStroke` 1 pt, пунктир [4, 4] |
| Полоса диапазона | `band` = `quietFill`; окно-совет — `goodBand` = `success` 0,14 |
| Точка данных | 8 pt `line` с кольцом `surface` 2. Невыбранные или прошлые — прозрачность `faded` 0,35 |
| Событие на линии (проезд камеры) | 10 pt, цвет — `PassVerdict.mark`. Превышение — залитый круг, иначе кольцо 3 pt (второй носитель состояния) |
| Сетка | только горизонтальная, `grid` = `stroke`, 0,5 pt. Не больше 3 подписей по Y (справа) и 5 по X |
| Подписи осей | `axisFont` = 12 semibold (в файле 169 записано 11 — рисуется 12), цвет `axisColor` = `textTertiary`. Единица — в подписи («5 км», «40 мин») |
| Выбор | касание или протяжка: `RuleMark` — `reference`, пунктир; над ним `ChartCallout` (значение `.numeral(12, .semibold)`, подпись 12 `textTertiary`, фон `surface`, `cornerSmall`, кромка `stroke`); `.sensoryFeedback(.selection)` |
| Легенда | `ChartLegend` из `ChartLegendItem` (`.dot`, `.ring`, `.dash`, `.band`). Образец 8 pt, текст 12 `textSecondary`. `ViewThatFits`: строкой, иначе столбиком. Слова состояний — `PassVerdict.word` |
| Высота | `compact` 120, `regular` 160, `tall` 200 |
| Карточка | `statCard()` + `CardHeader`. Подсказка «коснитесь графика» — `ChartHint` (12 `textTertiary`, `hand.tap.fill`) в аксессуаре |
| Мало данных | меньше 2 точек — графика нет, одна строка 12 `textSecondary` |
| Полоса прогресса | `MeterBar(value, tint)`: 6 pt, капсула, дорожка `quietFill`, заливка `accent` или цвет состояния. Заменяет `ProgressView(value:)` |
| Доступность | у графика — `accessibilityLabel` с выводом («Скорость до 72 км/ч, 3 камеры»), у столбика — значение |

Графика «пробки по часам» и графиков «Штрафов» в коде нет (поиск по `Features/` и
`CarPlay/`). Если появятся — только через `ChartStyle`, образец — `ItogiBarsChart`
(единица `.hour`).

### 1.13 Сторож — `DesignLintTests`

Тест читает исходники (как `TapTargetTests` и `UnifiedPaletteTests`) только в путях из
`cleanPaths`. Каждый этап добавляет туда свои папки или файлы.

Правила по строкам, кроме строк-комментариев и строк с `// lint:allow <причина>`:
- **R1** — `\.(rounded|dense|numeral|denseNumeral)\((\d+)` с числом не из {12, 15, 19, 24, 30, 38, 46};
- **R2** — `.system(size:` (вне `RadarMap/DesignSystem/`);
- **R3** — текстовые стили из 1.2;
- **R4** — `.buttonStyle(.plain|.bordered|.borderless|.borderedProminent)`;
- **R5** — `cornerRadius: <цифра>`;
- **R6** — сырые белый и чёрный из 1.1.

Сообщение — `путь:строка: правило`.

## 2. Сводка

| № | Ветка | Этап | Оценка |
|---|---|---|---|
| 170 | `plan/170-ds-rows` | Строка, группа, заголовки, пустое состояние, сторож | 2,5 ч |
| 171 | `plan/171-ds-controls` | Кнопки, крестик, чипы, теги, подложка над картой, акцент UIKit | 2,5 ч |
| 172 | `plan/172-chart-style` | `ChartStyle` целиком + «Скорость по маршруту» | 2,5 ч |
| 173 | `plan/173-charts-adopt` | «Когда выезжать», «Как менялся рейтинг», полосы прогресса | 2 ч |
| 174 | `plan/174-settings-frame` | Настройки: рамка страниц, значки, заголовки секций | 3 ч |
| 175 | `plan/175-settings-vehicle` | «Машина и расходы», журнал, ТО | 2,5 ч |
| 176 | `plan/176-settings-rest` | Остальные страницы настроек | 2,5 ч |
| 177 | `plan/177-settings-texts` | Тексты настроек: без простыней | 1,5 ч |
| 178 | `plan/178-fines` | Штрафы | 3 ч |
| 179 | `plan/179-search-places` | Поиск, «Мои места», выбор на карте | 2,5 ч |
| 180 | `plan/180-map-chrome` | Панели карты: крестики, кромки, радиусы, стили кнопок | 2 ч |
| 181 | `plan/181-map-type` | Панели карты: кегль по шкале | 1,5 ч |
| 182 | `plan/182-map-chips` | Чипы над картой — один `MapChip` | 2 ч |
| 183 | `plan/183-map-sheets` | Листы над картой | 3 ч |
| 184 | `plan/184-trip-screens` | Экран поездки, «Поездка сохранена», проезд, остановки, дорога | 2,5 ч |
| 185 | `plan/185-onboarding` | Онбординг | 2 ч |
| 186 | `plan/186-carplay-drawn` | CarPlay: то, что рисуем сами | 1,5 ч |
| 187 | `plan/187-lint-all` | Сторож на всё приложение, каталог, мёртвый код | 1,5 ч |

Порядок — по заметности для владельца: общие компоненты и графики, затем настройки,
штрафы, поиск, карта, поездка, онбординг, CarPlay. 170–173 обязательны раньше остальных.
Дальше этапы независимы, но 174 должен идти до 175–177. Всего около 40 часов.

## 3. Этапы

### 170. Строка, группа, заголовки, пустое состояние, сторож — `plan/170-ds-rows`

**Сейчас.**
- Строка есть только у «Итогов» (`ItogiRows.swift`). Разделы рисуют свою:
  - `FinesScreen+Possible.swift:96-120` — копия `ItogiRow` с полями 13/11;
  - `EraseHistorySheet.swift:100-122` — глиф без плашки, кегль 17 → 19, разделитель от 40;
  - `SettingsView.swift:294-324` — плитка 29 и интервал 14.
- Заголовков группы два: `SectionHeader` (14 → 15) и `ItogiGroupTitle` (13 → 12).
- Пустых состояний пять видов: `ContentUnavailableView` в `RoutePanel.swift:761`,
  `NearbyCamerasSheet.swift:51,60,63`, `MapScreen+ActionBar.swift:61`; самодельные
  карточки в `FinesScreen.swift:289-302`, `FinesScreen+Possible.swift:79-92`.
- `statCard` по умолчанию радиуса 24, хотя эталон — 16.
- Литералы вне шкалы в `DesignSystem/`:
  - `Components.swift:146` 14, `:190` 17, `:286` и `:315` 17 (кнопки рисуются 19);
  - `MetricsCard.swift:50` 20, `:85` `.system(size: 12)`;
  - `RoadPromptCard.swift:161` 17;
  - `ChartStyle.swift:27` 11.

**Сделать.**
1. `DesignSystem/ListRows.swift`:
   - `enum RowMetrics { horizontal 16, vertical 12, badge 30, gap 12, dividerLeading }`;
   - `struct RowContent` — тело строки по 1.5, без внешних полей; параметры: `symbol`,
     `tint`, `title`, `titleWeight`, `caption`, `value`, `valueKind` (`.fact` / `.choice`),
     `chevron`;
   - перенести из `ItogiRows.swift` `ItogiRowItem` → `ListRowItem`, `ItogiRowGroup` →
     `RowGroup`, `ItogiRow` → `ListRow` (тело через `RowContent`, поля из `RowMetrics`,
     разделитель `RowMetrics.dividerLeading`), `ItogiGroupTitle` → `GroupTitle` (кегль
     вписать `12`);
   - в `ItogiRows.swift` оставить только `typealias ItogiRowItem = ListRowItem` и так далее
     для всех четырёх — вызовы «Итогов» не меняются.
2. Там же `CardHeader` (1.6) и `EmptyState(card: Bool = true)` (1.9).
3. `Components.swift`:
   - `statCard` по умолчанию `radius: Theme.cornerMedium`;
   - литералы `17` → `19`, `14` → `15` (вид не меняется).

   `MetricsCard.swift:50` → `numeral(19…)`, `:85` → `.rounded(12, .medium)`.
   `RoadPromptCard.swift:161` → `19`. `ChartStyle.swift:27` → `12`.
4. `Theme.swift`: добавить `cornerTiny: CGFloat = 6` с комментарием одной строкой.
5. `RadarMapTests/DesignLintTests.swift` по 1.13:
   - `cleanPaths = ["RadarMap/DesignSystem/"]`;
   - R2 в `DesignSystem` не действует;
   - `ShareCardShell.swift`, `SpeedLimitSign.swift`, `Theme.swift` и `OverspeedVignette`
     (`Components.swift:344`) пометить `// lint:allow`.
6. Попробовать новые части на двух местах: `FinesScreen+Possible.swift:96-120` →
   `RowGroup`, `FinesScreen.swift:289-302` → `EmptyState`.
7. `DesignCatalog.swift`: в «Панели и карточки» добавить `ListRow · RowGroup`, `GroupTitle`,
   `CardHeader`, `EmptyState`. В `docs/design_catalog.md` добавить правило 11 «Строка и
   карточка» (одна строка = 1.5).

**Готово, когда:**
- в `ItogiRows.swift` только псевдонимы;
- «Итоги» выглядят как до этапа (кроме карточек с радиусом по умолчанию — 24 → 16);
- `DesignLintTests` зелёный на `DesignSystem/`.

**Проверить:** типы; `DesignLintTests`, `TypeScaleTests`, `ItogiIconsTests`; снимки
`-designCatalog`, `-itogiDemo -showStats` (сравнить с `main`: строки 1:1), `-openScreen fines -demoFines`.

### 171. Кнопки, крестик, чипы, теги, подложка над картой, акцент UIKit — `plan/171-ds-controls`

**Сейчас.**
- Крестиков три облика:
  - `xmark` в круге `Theme.background` с `.plain` — `RoutePanel.swift:133,209,231`,
    `RouteBuildCard.swift:114`, `ArrivalCardView.swift:44`;
  - `xmark.circle.fill` 18–20 — `MapPopoverChrome.swift:46`, `MapPointBar.swift:47,130`;
  - круг `quietFill` 32 — `MapLayersControl.swift:128`;
  - круг `textTertiary` 0,14 — `OfflineOfferCard.swift:150`.
- Компактная кнопка-капсула есть только внутри `StatusBanner.swift:47-58`. Её копии
  высотой около 34 pt — `FinesScreen+Rows.swift:167-180`, `FinesScreen+Possible.swift:253-260`.
- Чипа выбора как компонента нет (в каталоге — «образец»). Чипы высотой 36 —
  `AlongRouteSheet.swift:133`, `LongTripSheet.swift:249`.
- Тег состояния рисуется по-разному: `MaintenancePage.swift:285-300` (поля 8×3),
  `CameraDetailSheet.swift:157-179`, `FinesScreen+Rows.swift:84-92`.
- `AccentColor` — циан `#3CDCFF`.

**Сделать.**
1. `DesignSystem/Controls.swift`: `QuietButton`, `PillButton`, `CloseButton(label:)`,
   `ChoiceChip(style: .chip | .tile)`, `StatusTag` — облик по 1.7 и 1.8. Кегль по
   `@Environment(\.typeDensity)`, как у `PrimaryButton`.
2. `StatusBanner.swift`: кнопка действия → `PillButton`, крестик → `CloseButton`.
3. `Components.swift`:
   - `extension View { func mapSurface<S: InsettableShape>(_ shape: S) -> some View }`;
   - `SolidPanel` переписать через `mapSurface`.
4. `Assets.xcassets/AccentColor.colorset/Contents.json` — две записи:
   - универсальная: sRGB 0.043 / 0.384 / 0.816 (#0B62D0);
   - `appearances: [{appearance: luminosity, value: dark}]`: 0.373 / 0.635 / 1.000 (#5FA2FF).
5. `DesignCatalog.swift`, раздел «Кнопки»: `QuietButton`, `PillButton`, `CloseButton`. В
   «Чипы и значки» образец заменить на `ChoiceChip`, добавить `StatusTag`, `MapChip`-образец
   через `mapSurface(Capsule())`. В `docs/design_catalog.md` — таблицы 1.7 и 1.8.
6. `TapTargetTests`: в список правил добавить `CloseButton` — его `xmark` внутри
   `DesignSystem` с `tapTarget()`.

**Готово, когда:** компоненты в каталоге в обеих темах; `StatusBanner` на них; лист
«Поделиться» (`-shareTrip`) с синими, а не циановыми кнопками.

**Проверить:** типы; `TapTargetTests`, `TouchFeedbackTests`, `DesignLintTests`; снимки
`-designCatalog`, `-forceOffline` (баннер), `-shareTrip`.

### 172. `ChartStyle` целиком и «Скорость по маршруту» — `plan/172-chart-style`

**Сейчас** (`Features/Trip/SpeedProfileChart.swift`):
- подсказка кеглем 9 и 10 (`:90-91`), подписи осей 9 и 10 (`:163`, `:171`);
- сетка X и Y разной прозрачности — 0,35 и 0,6 (`:156`, `:168`);
- линия `Theme.route` 2,5 (`:101-108`);
- точка проезда со сырым `.white.opacity(0.9)` (`:120`);
- выноска своя, кегль 9, радиус 8, фон `background` 0,92 (`:130-145`);
- своя легенда 7 pt / 11 со словами «слегка выше» (`:177-207`) — в «Итогах» это «на грани»;
- цвет точки `warning` (`:68`), а форме положен `warningMark`.

Легенд в приложении три вида: `ItogiLegendDot`, `chartLegendDot`, `CommuteChartCard.LegendItem`.

**Сделать.**
1. `ChartStyle.swift` — добавить из 1.12:
   - `line`, `lineWidth`, `area`, `referenceStroke`, `band`, `goodBand`, `pointDiameter`,
     `eventDiameter`, `faded`, `gridStroke`;
   - `enum Height { compact 120, regular 160, tall 200 }`;
   - помощники `static func gridLine() -> some AxisMark`,
     `static func axisLabel(_ text: String) -> some AxisMark`,
     `static func axisLabel(format: Date.FormatStyle) -> some AxisMark` — шрифт и цвет
     внутри (если какой-то из них не собирается, писать `AxisValueLabel { Text(…).font(axisFont).foregroundStyle(axisColor) }`
     в месте вызова и оставить помощники, которые собрались).
2. `DesignSystem/ChartParts.swift`: `ChartCallout`, `ChartLegend` + `ChartLegendItem`,
   `ChartHint`, `MeterBar` — по 1.12.
3. `SpeedProfileChart`:
   - заголовок → `CardHeader(title: "Скорость по маршруту") { ChartHint() }`;
   - площадь и линия → `ChartStyle.area` / `.line`, толщина `lineWidth`;
   - точки проезда: состояние из `PassStyle.level` (как в строках деталки), цвет
     `level == .attention ? Theme.warningMark : Theme.role(level)`, залитая при `.alarm`,
     кольцо иначе, кант `Theme.surface` 1,5, диаметр `eventDiameter`;
   - выноска → `ChartCallout`; сетка и подписи → помощники; высота → `Height.regular`;
   - легенда → `ChartLegend` с `.dot` / `.ring` и словами `PassVerdict.clean.word`,
     `.edge.word`, `.over.word`. Ключ «слегка выше» удалить из каталога строк.
4. `ItogiKit.swift` (явно разрешено): `ItogiLegendDot` сделать оболочкой над
   `ChartLegendItem(.dot)` — облик тот же.
5. `DesignCatalog.swift`: раздел «Графики» — столбики (`ItogiBarsChart` на демо-данных),
   линия с выбором, легенда, `MeterBar`.

**Готово, когда:** в `SpeedProfileChart` нет литералов шрифта, цветов и толщин; легенда со
словами «Итогов»; `SpeedProfileChart.swift` и `ChartStyle.swift` в `cleanPaths`.

**Проверить:** типы; `DesignLintTests`, `PaletteTests`; снимки
`-itogiDemo -openFirstTrip -scrollChart` (касание графика — выноска не вылезает за край на SE).

### 173. «Когда выезжать», «Как менялся рейтинг», полосы прогресса — `plan/173-charts-adopt`

**Сейчас.**
- `CommuteChartCard.swift`:
  - своя шапка 14 bold (`:23-34`);
  - полоса диапазона `accent` 0,10 (`:40`), у рейтинга такая же полоса — `quietFill`;
  - подписи осей системным шрифтом по умолчанию (`:69`, `:76`);
  - своя легенда (`:94-137`).
- `RatingDetailSheet.swift`:
  - недельные столбики, каждый цветом балла, прошлые с прозрачностью 0,65, радиус 4
    (`:507-532`);
  - подпись «Недели без поездок пропущены» 15 — как основной текст (`:533-535`);
  - линия по дням — точки, ось и полоса нормы своими числами (`:548-597`).
- `ProgressView(value:)` пяти видов: без цвета в `OfflineMapsView.swift:128` и
  `LongTripMapSection.swift:86`; ширина 70 и 56 числом; `.tint` то есть, то нет
  (`MaintenancePage.swift:229`, `OfflineOfferCard.swift:80`, `StatsInfoSheets.swift:200`).

**Сделать.**
1. `CommuteChartCard`:
   - шапка → `CardHeader(symbol: "clock.fill", title: "Когда выезжать", caption: …)`;
   - диапазон → `band`, окно → `goodBand`, «обычно» → `reference` + `referenceStroke`;
   - точки: последняя — `line` диаметром `pointDiameter * 1.5`, остальные — `line` с
     прозрачностью `faded`;
   - оси через помощники; высота `Height.tall`;
   - легенда → `ChartLegend` (`.dot`, `.dash`, `.band` × 2) с теми же словами.
2. `RatingDetailSheet` (после 169, только раздел «Динамика» `:471-598`):
   - столбики недель — `ChartStyle.bar`, последняя неделя — `selected`, радиус `barRadius`;
   - подписи значений `valueFont`: у последней `textPrimary`, у остальных `textSecondary`;
   - цвет балла остаётся у кольца и строк, на столбиках его нет;
   - подпись под графиком → 12 `textTertiary`;
   - линия по дням: `line`, точки по `pointDiameter`, норма `reference`, полоса `band`,
     оси через помощники, высота `Height.compact`;
   - `ContributionBar` (`:606-659`): высота 14 → 12, цвета не менять.
3. Все пять `ProgressView(value:)` → `MeterBar(value:tint:)`. Ширина в строке — по месту,
   число только у `OfflineMapsView` и `LongTripMapSection` (64). Цвет — `accent`, у ТО —
   `MaintenanceText.color(status)`.

**Готово, когда:** во всех трёх графиках вне «Итогов» нет своих цветов, шрифтов и легенд;
`CommuteChartCard.swift` в `cleanPaths`.

**Проверить:** типы; `CommuteTests`, `DesignLintTests`; снимки `-demoCommutes -showCommute`,
`-itogiDemo -showRatingInfo` (оба режима переключателя), `-demoMaintenance -settingsPage maintenance`,
`-settingsPage database` (если идёт загрузка — `OfflineMapsView`).

### 174. Настройки: рамка страниц, значки, заголовки секций — `plan/174-settings-frame`

**Сейчас.**
- В одной секции `Form` рядом стоят системный 17 (метки `Toggle` и `Picker`) и наши 15 и
  13 → 12. Например, `SettingsPages.swift:23-41`: «Звук» 17 рядом с «Прослушать
  оповещение» 14 → 15. Там же `:126-131`: «Радиус оповещения» 17, значение 15 semibold синим,
  хотя оно не нажимается.
- Пояснения в секциях — `.rounded(13)` (`:59-62`, `:69-72`, `:1003-1019`) и `.footnote`
  (`:1080`, `:1099`, `:1111`).
- Заголовков (`header: { Text(…) }`) и сносок около 50 и 80 по папке — системный стиль,
  заглавными на iOS 18.
- Плитка раздела — графитовый квадрат 29 с белым глифом (`SettingsView.swift:280-292`).
  «Помощь» и «Разрешения» — круг `IconBadge 32` синим (`SettingsPages.swift:878`,
  `PermissionsSettingsPage.swift:97`). На двух соседних экранах два языка значков.
- `SettingsExplainer` — текст 14 → 15 (`SettingsView.swift:372`).

**Сделать.**
1. `DesignSystem/FormParts.swift`: `FormHeader(_:)`, `FormFooter(_:)`, `FormNote(_:tint:)` по 1.6.
2. `SettingsView.swift`, `settingsPage()`:
   - добавить `.font(.rounded(15))`, `.listSectionSpacing(16)`,
     `.contentMargins(.horizontal, 16, for: .scrollContent)`;
   - `SettingsIcon` удалить, `SettingsRow` → `RowContent(symbol: item.symbol, tint: item.tint, title:, value: value, valueKind: .choice)`;
     `SettingsItem.title` для этого вернуть `String` (`String(localized: "…")` с теми же ключами);
   - `SettingsItem.tint`: `.alerts` → `Theme.Icon.camera`, иначе `Theme.textSecondary`;
   - если `Theme.settingsTile` больше нигде не используется — удалить токен и его проверку
     в `PaletteTests`.
3. Во всех `Form` папки `Features/Settings/`: `header: { Text("…") }` → `FormHeader("…")`,
   `footer:` → `FormFooter`. Текст сноски длиннее предложения — первое предложение в
   `FormFooter`, остальное — пунктом в `SettingsExplainer` этой секции.
4. `SettingsPages.swift`:
   - пояснения `.rounded(13)` / `.footnote` → `FormNote`;
   - «Прослушать оповещение» — действие строкой (`Label` без своего кегля, цвет из `tint`);
   - значение радиуса → 15 semibold `textPrimary` `.monospacedDigit()`;
   - «Помощь» (`:877-882`) → `RowContent(symbol: item.icon, title: …)` (`IconBadge 30` серый),
     ответ 15 `textSecondary`, последняя секция (`:891-893`) → `FormFooter`;
   - `HiddenCamerasPage` (`:926-941`): кнопка «Вернуть» → `PillButton`;
   - `NotificationsOffNote` → `RowContent(symbol: "bell.slash.fill", tint: Theme.warning, …)`;
   - `ServerPausedNote` → `FormNote(tint: Theme.textSecondary)` со значком.
5. `PermissionsSettingsPage.swift:97` → `IconBadge 30`, `tint: Theme.textSecondary`, кроме
   строки, которая требует внимания: у неё `Theme.warning`.
6. `cleanPaths` += `SettingsView.swift`, `SettingsPages.swift`, `PermissionsSettingsPage.swift`.

**Готово, когда:** на корне настроек и всех страницах из `SettingsPages.swift` один кегль
строк 15, круглые серые значки (красный только у «Оповещений»), заголовки секций 12 semibold
обычным регистром.

**Проверить:** типы; `DesignLintTests`, `PaletteTests`; снимки `-openScreen settings`,
`-settingsPage alerts|alerts-more|speed|trip|route|map|places|learning|advanced|privacy|database|language|help`,
`-settingsPage fines`; AX3 на `alerts` и `help`.

### 175. «Машина и расходы», журнал, ТО — `plan/175-settings-vehicle`

**Сейчас.**
- `EnergyEditors.swift`:
  - карточка выбора: `IconBadge 44`, заголовок 17 → 19, подпись 13 → 12,
    галочка `.system(size: 22)`, поля 14 (`:21-62`);
  - заголовок блока `EnergyBlockTitle` 15 semibold серым (`:65-74`) — третий вид
    заголовка группы;
  - поле числа — поля 14/10 (`:106-110`);
  - предупреждения 13 (`:113`, `:118`, `:151`, `:161`, `:180`, `:216`);
  - `statCard(padding: 14, …)` (`:195`, `:221`).
- `EnergyCheckView.swift:119-122, 141, 144, 149, 173` — то же.
- `EnergySettingsPage.swift`:
  - шапка `IconBadge 44` + 17 + 13 (`:243-260`);
  - карточка гибрида `IconBadge 40` + 17 + 13 (`:365-389`);
  - свои точки-пункты вместо `SettingsExplainer` (`:405-415`).
- `EnergyWizard.swift`: «Шаг» 13 (`:100`), заголовок 26 → 24 (`:103`), подписи 13 (`:221`).
- `EnergyJournalPage.swift`: 17 (`:128`), 16 (`:140`, `:143`), 13 (`:98`, `:102`,
  `:162`, `:165`), 18 bold (`:209`).
- `MaintenancePage.swift`:
  - «Пробег» `.rounded(17)` → 19 рядом с числом `numeral(20)` → 19 (`:154-158`);
  - `IconBadge 34` (`:213`); заголовок 16 (`:274`); подписи 13 (`:164`, `:234`);
  - `.plain` (`:241`); кнопка «Сделано» `.borderless` с отступом 46 (`:258-264`);
  - `MaintenanceChip` (`:285-300`).
- `MaintenanceEditSheet.swift:41-43`: `IconBadge 40` + 22 bold.
- `JournalEntrySheet.swift:182`: 13 semibold.

**Сделать.**
1. Скрипт кегля по всем `Energy*.swift`, `Journal*.swift`, `Maintenance*.swift`.
2. По роли:
   - `EnergyChoiceCard` → `IconBadge 30`, 15 semibold, 12, галочка `.rounded(19, .semibold)`,
     `padding(16)`, выбранная — кромка `accent` 2;
   - `EnergyBlockTitle` удалить, вызовы → `GroupTitle`;
   - поле числа — поля 16/12;
   - все `statCard(padding: 14, radius: Theme.cornerMedium)` → `statCard()`;
   - шапки «Машина» и «ТО» (`EnergySettingsPage:243`, `MaintenanceEditSheet:41`) —
     `IconBadge 44`, заголовок 19 semibold, подпись 12;
   - карточка гибрида → `RowContent` (30 / 15 / 12);
   - `EnergySettingsPage:401-415` → `SettingsExplainer` с теми же строками;
   - заголовки строк журнала и ТО → 15 semibold; «Пробег» — 15 regular, число
     `numeral(19, .bold)`;
   - `MaintenancePage:213` → 30; `:241` → `PressableStyle(.row)`; `:258-264` → `PillButton`
     с отступом `RowMetrics.badge + RowMetrics.gap`; `MaintenanceChip` → `StatusTag`;
   - подписи и предупреждения → 12.
3. Заголовки и сноски `Form` в этих файлах → `FormHeader` / `FormFooter`.
4. `cleanPaths` += эти файлы.

**Готово, когда:** мастер, сводка, журнал и ТО — на тех же строке, карточке и заголовке
группы, что «Итоги»; ни одного 13/17/22/26 в файлах.

**Проверить:** типы; `EnergyIconsTests`, `DesignLintTests`, тесты `Energy*`, `Maintenance*`;
снимки `-energyWizard -energyStep 0…3`, `-settingsPage energy -demoEnergy`, `-energyEdit`,
`-settingsPage journal -demoJournal`, `-journalEntry`, `-settingsPage maintenance -demoMaintenance`,
`-maintenanceEdit`; AX3 на мастере (SE).

### 176. Остальные страницы настроек — `plan/176-settings-rest`

**Сейчас.**
- `OfflineMapsView.swift`:
  - область — 17 + 13 (`:77-80`);
  - глиф загрузки `.rounded(26)` (`:120`), `.plain` (`:123`, `:137`);
  - отмена — `xmark` 22 (`:133-134`); `.bordered` (`:143-144`).
- `FeedbackFormView.swift`:
  - поля 20 / 12 / 14 (`:37`, `:74`, `:92`);
  - подписи 14 и 16 (`:65`, `:99`, `:120`);
  - знак успеха `.rounded(44)` со свечением `.shadow` у глифа (`:115-117`) — нарушает
    правило теней.
- `FamilyShareSettingsPage.swift`: 16 + 13 (`:145-148`), аватар `.system(size:)` (`:188`).
- `FamilyRecipientPage.swift`: 14 ×4 (`:63`, `:89`, `:95`, `:100`); эмодзи
  `.system(size: 26)` + `.plain` (`:155-160`).
- `CursorStylePicker.swift:86` — `.plain`.
- `EraseHistorySheet.swift`:
  - заголовок 22 (`:83`);
  - самодельная группа строк: глиф 17 без плашки, текст 17 → 19, разделитель от 40,
    поля 14 (`:100-122`).
- `CarLinkSettingsSection.swift`: карточка-предложение — 17 semibold + `.subheadline`
  (`:22-25`); `.borderless` (`:60`); `.footnote` (`:80`); `.subheadline` (`:92`).
- `CloudSyncSection.swift`: `.subheadline` (`:77`, `:160`), 17 semibold (`:157`).
- `LicensesPages.swift`: `.footnote` (`:184`), 13 и 14 (`:61`, `:118`, `:174`).
- `BackupSection.swift`, `TripHistorySettingsPage.swift` — заголовки и сноски `Form`.

**Сделать.**
1. Скрипт кегля по перечисленным файлам.
2. По роли:
   - строки областей и семьи → 15 semibold / 12;
   - загрузка: глиф `.rounded(24)` в `PressableStyle`, полоса — `MeterBar` (из 173),
     отмена — `CloseButton(label: "Отменить загрузку")`, `.bordered` → `PillButton`;
   - `FeedbackFormView`: поля экрана 16; подпись над полем 12 `textSecondary`; поле 16/12,
     `cornerSmall`; знак успеха — `IconBadge(size: 44)` с цветом состояния, без `.shadow`;
     заголовок успеха 19 semibold;
   - аватар — `.roundedFree(size * 0.55)`, эмодзи — `.roundedFree(26) // lint:allow эмодзи`,
     `.plain` → `PressableStyle(.choice)`;
   - `CursorStylePicker` → `PressableStyle(.choice)`;
   - `EraseHistorySheet`: заголовок 24 bold, группа → `RowGroup` из `ListRowItem` без
     действия (значок 30 цвета `tint`, текст 15);
   - карточки-предложения CarLink и iCloud → `CardHeader(symbol:, title:)` + текст 15
     `textSecondary` + `PrimaryButton` / `SecondaryButton`; `.borderless` → `PillButton`;
   - `.footnote` / `.subheadline` → `FormNote` или 15 по роли.
3. Заголовки и сноски `Form` → `FormHeader` / `FormFooter`.
4. `cleanPaths` += вся папка `RadarMap/Features/Settings/`.

**Готово, когда:** `DesignLintTests` зелёный на всей папке `Settings`.

**Проверить:** типы; `DesignLintTests`, `CloudSyncTests`; снимки `-settingsPage backup|history|family|sources|licenses`,
`-confirmErase`, `-eraseSheetLarge`, `-cloudOffer`, `-carOnlyOffer`, `-demoFamily`, форма
связи из корня настроек.

### 177. Тексты настроек без простыней — `plan/177-settings-texts`

**Сейчас.**
- Пункты `SettingsExplainer` по два-три предложения: «Погода» (`SettingsPages.swift:194-198`),
  «Дальняя дорога» (`:211-215`), «Голос» (`:111-116`), «Дополнительно» (`:176-179`).
- Ответы «Помощи» — абзац на 4–5 предложений (`:836`, `:840`, `:857`, `:859`, `:861`).
- Предложение CarLink — три предложения (`CarLinkSettingsSection.swift:24`).

**Сделать.**
1. «Погода» — три пункта:
   - «На карте — значок и температура. В опасный день — карточка и одна фраза при старте поездки.»
   - «Гололёд считаем по температуре дороги и осадкам; предупреждение Узгидромета важнее расчёта.»
   - «„Погода утром“ — уведомление за 30 минут до обычного выезда. Время выезда остаётся на телефоне.»
2. «Дальняя дорога» — два пункта:
   - «Перед Камчиком, Тахтакарачой и на равнинах M39 и A373 — одна фраза о снеге, гололёде, тумане или ветре за 20–40 км.»
   - «Фраза не перебивает предупреждение о камере. Прогноз Open-Meteo раз в полчаса; где вы, сервер не знает.»
3. Ответы «Помощи» → массив коротких строк (до 2 строк каждая), показ как в
   `SettingsExplainer` (точки, интервал 10). Смысл и все пути «Настройки → …» сохранить.
4. CarLink: «Поездка начнётся при подключении к машине и закончится при отключении. Такси
   и автобус не запишутся.»
5. Каждый изменённый ключ — перевод uz в `Localizable.xcstrings`, старые ключи удалить.

**Готово, когда:** на SE ни один пункт объяснения не длиннее двух строк; в каталоге строк
нет осиротевших ключей.

**Проверить:** `UzbekApostropheTests`, `DesignLintTests`; снимки `-settingsPage alerts-more|help`
(раскрыть по одному пункту) на ru и uz (`defaults write uz.radarmap.ios AppleLanguages -array uz`).

### 178. Штрафы — `plan/178-fines`

**Сейчас.**
- `FinesScreen.swift`:
  - поля экрана 20, между блоками 12 (`:95`, `:116`) — в «Итогах» 16 и 16;
  - шапка: окно 15, метка 13 → 12, сумма 30, пояснение 15 (`:185-202`); во второй шапке
    метка 13 и сумма 28 → 30 (`:223-228`);
  - `figure` — 12 / 17 → 19 / 11 (`:253-271`): число «Пришли: 2» крупнее метки «К оплате»
    выше по иерархии;
  - сноска — три предложения кеглем 11 (`:304-318`).
- `FinesScreen+Rows.swift`:
  - карточки `statCard(padding: 14, …)` (`:53`, `:143`);
  - заголовок проезда 14 + дата 11 (`:151-155`);
  - кнопки-капсулы 11×7 ниже 44 (`:167-180`);
  - статус 12 + «Напомним» 11 (`:84-92`);
  - `ReceivedFineHeader`: 14, 11, 12 или 15 по условию, 11, 11 semibold (`:201-232`);
  - `.plain` (`:26`).
- `FinesScreen+Possible.swift`: пустое состояние своё (`:79-92`); строка-пояснение —
  копия `ItogiRow` (`:96-120`); строка проезда 14 / 11 / 12 / 15 / 11 (`:142-172`);
  `.plain` (`:118`, `:177`); кнопки исхода 11×7 (`:253-260`).
- `FineEntrySheet*` — заголовки и сноски `Form`; `xmark` (`FineEntrySheet+Sections.swift:201`).

**Сделать.**
1. Скрипт кегля по `Features/Fines/*.swift`.
2. `FinesScreen`:
   - `LazyVStack(spacing: 16)`, `.padding(.horizontal, 16).padding(.vertical, 16)`;
   - шапки: окно — `GroupTitle`-стиль над карточкой; внутри метка 12 semibold `textSecondary`,
     сумма `numeral(30, .heavy)`, пояснение 12 `textSecondary`;
   - `figure` — метка 12 `textTertiary`, значение 15 bold `.monospacedDigit()`, подпись 12;
   - сноска → одна строка 12 `textTertiary` («Оценка, не постановления. Хранится только
     на телефоне») + `SettingsExplainer(["…сроки…", "…хранение…"])` с текстом из `:306-311`.
3. Строки проезда и пришедшего штрафа:
   - шапка — `RowContent` (`CameraIcon 30` или `IconBadge 30`, заголовок 15 semibold, дата 12);
   - сумма — значение `.fact` (красная, если к оплате);
   - статус — `StatusTag`; «Напомним…» — 12 `textTertiary`.
4. Кнопки действий — `PillButton`; пара «Пришёл / Не пришёл» — `PillButton` + капсула
   `QuietButton`-облика (`PillButton(style: .quiet)` — добавить вариант в `Controls.swift`).
   Все `.plain` → `PressableStyle(.row)` / `(.card)`.
5. Пустые состояния → `EmptyState`; строка-пояснение → `RowGroup` (если не сделано в 170).
6. `FineEntrySheet*`: `FormHeader` / `FormFooter`, крестик → `CloseButton`.
7. Карточки → `statCard()`; `cleanPaths` += `RadarMap/Features/Fines/`.

**Готово, когда:** экран штрафов совпадает с «Итогами» по полям, строке и заголовкам; ни
одной кнопки ниже 44.

**Проверить:** типы; `FineTextParserTests`, тесты `Fine*`, `DesignLintTests`; снимки
`-openScreen fines -demoFines` (обе вкладки), `-showReceivedFines`, `-finePasteDemo`, пустые
вкладки без `-demoFines`; AX3.

### 179. Поиск, «Мои места», выбор на карте — `plan/179-search-places`

**Сейчас.** Три облика значка строки:
- залитый круг 36 (`accentFill` или `stroke`) — `SearchView.swift:130-138, 338-344`,
  `MyPlacesSheet.swift:176-179, 262-264`, `PlacePickerMap.swift:274-276`;
- голый глиф 13 → 12 в рамке 24 — `SearchView.swift:244-247, 451-453, 538-540, 566-568`;
- голый глиф 15 в рамке 36 — `MyPlacesSheet.swift:221-223`.

Прочее:
- плитки категорий: глиф 17 → 19, подпись 11 → 12, поля 9, `.plain` (`SearchView.swift:184-205`);
- баннер назначения 14 / 13 (`:347-378`); 14 (`:406-410`);
- `.plain` / `.borderless` — `SearchView.swift:204, 287, 324, 333, 362, 417, 551`,
  `MyPlacesSheet.swift:128, 367`;
- `PlacePickerMap.swift:198` 17.

**Сделать.**
1. Скрипт кегля по `Features/Search/*.swift`.
2. Все строки результатов, заведений, «моего», категорий и мест → `RowContent`:
   - `IconBadge 30`, глиф `textSecondary`;
   - Дом / Работа заданы — глиф `Theme.Icon.home` / `.work`, не задано — `textTertiary`;
   - заголовок 15 semibold, подпись 12;
   - справа стрелка маршрута `.rounded(24)` `accent` с `tapTarget()` или `+` «Заехать по пути»;
   - разделитель по 1.5 (`listRowSeparatorLeading`).
3. Плитки категорий → `ChoiceChip(style: .tile)` в той же сетке.
4. Баннер назначения → `CardHeader(symbol:, title:)` + `PillButton`.
5. `.plain` / `.borderless` → `PressableStyle(.row)` / `(.regular)`. Проверить на симуляторе,
   что касание стрелки не открывает строку и наоборот. Где открывает — вернуть
   `.borderless // lint:allow строка List`.
6. `MyPlacesSheet`, «Найти адрес» (`:292-298`) — действие строкой. `PlacePickerMap:198` → 19
   semibold (это заголовок героя), шапка выбранного места — `RowContent`.
7. Заголовки и сноски списков → `FormHeader` / `FormFooter`. `cleanPaths` += `RadarMap/Features/Search/`.

**Готово, когда:** в поиске и «Моих местах» один облик строки и значка; Дом / Работа
различаются цветом глифа, а не залитым кругом.

**Проверить:** типы; тесты `Search*`, `DesignLintTests`; снимки `-openScreen search` (пусто,
категория «АЗС», результат Apple), `-openScreen places`, `-showMyPlaces`, `-pickHome`;
касания в строках на симуляторе.

### 180. Панели карты: крестики, кромки, радиусы, стили кнопок — `plan/180-map-chrome`

**Сейчас.**
- Крестики — семь мест (см. 171).
- Кромки разные:
  - `Theme.stroke` `.stroke` — `TripLiveBar.swift:66`, `ArrivalCardView.swift:98`,
    `RoutePanel.swift:714`, `MapScreen.swift:526`, `FamilyTripViews.swift:93`;
  - без кромки — `RoutePanel.swift:46, 56, 67`, `MapScreen+TopPanels.swift:268`;
  - остальные — `edgePanel` `strokeBorder`.
- Сырые радиусы: `RoutePanel.swift:588, 630` (8), `:638` (10), `:705` (6),
  `CarPlayHandoffView.swift:135-136` (18).
- `.plain`: `TripLiveBar.swift:159, 276`, `RoutePanel.swift:140, 216, 238`,
  `OfflineOfferCard.swift:157`, `RouteBuildCard.swift:121`, `ArrivalCardView.swift:51`,
  `FamilyTripViews.swift:44`, `StopTripButton.swift:107`.
- Тени на составном виде: `AddCameraBar.swift:193, 208`, `RoutePanel.swift:399`.

**Сделать.**
1. Крестики `RoutePanel` ×3, `RouteBuildCard`, `ArrivalCardView`, `OfflineOfferCard`,
   `MapPointBar` ×2, `MapPopoverHeader`, `MapLayersControl` → `CloseButton(label:)` с нынешними
   подписями VoiceOver («Сбросить маршрут», «Убрать время выезда», «Не сейчас», «Закрыть»).
2. Каждая пара `liftedBackground(Theme.surface, in: X)` + `overlay(stroke…)` → `.mapSurface(X)`.
   Где кромки не было — теперь она есть.
3. Радиусы: ячейки полос (`:588`, `:630`, `:705`) → `Theme.cornerTiny`, контейнер полос
   (`:638`) → `cornerSmall`, `CarPlayHandoffView` → `cornerMedium`.
4. `.plain` → `PressableStyle(.regular)` или `(.cancel)` у закрытия. `StopTripButton`: если
   действие идёт своим жестом (взвод / удержание) — `PressableStyle(.ownFeedback)`, и
   проверить на симуляторе, что взвод не сломан; если ломается — `.plain // lint:allow своя механика «Стоп»`.
5. Тени: перенести внутрь `.background { shape.fill(…).shadow(…) }` той же формы.
6. `MapShortSheet.swift`: поля 20 → 16.

**Готово, когда:** у каждой панели и чипа над картой одна подложка `mapSurface`; крестики
одного вида; `RoutePanel`, `RouteBuildCard`, `ArrivalCardView`, `OfflineOfferCard`,
`MapPointBar`, `MapPopoverChrome`, `TripLiveBar`, `StopTripButton` проходят R4–R6.

**Проверить:** типы; `TapTargetTests`, `TouchFeedbackTests`, `DesignLintTests` (пока по
списку этих файлов); снимки `-demoRoute` (выбор варианта, время выезда), `-demoArrival`,
`-demoOfflineOffer`, `-driveDemo` (панель поездки, «Стоп» взводится), `-mapMenu`, `-openLayers`,
`-addCamera`.

### 181. Панели карты: кегль по шкале — `plan/181-map-type`

**Сейчас.**
- 133 литерала вне шкалы в `Features/Map`. В `RoutePanel.swift` 13 разных кеглей (10–30).
- `TripLiveBar.swift:132-142` — числа 19 / 21 / 19: среднее задумано крупнее, а рисуется
  тем же 19. `:187, :212, :224` 22 → 24.
- `MapLayersControl.swift` и `TripEndCard.swift` над картой набраны `.rounded` (кегль листа):
  на крупном шрифте разъезжаются.
- `.system(size:)` — `SpeedHUDView.swift:128` (9), `NearestCameraReadout.swift:65` (10),
  `ReportButton.swift:71, 89, 95, 100, 104`, `CameraIconSheet.swift:25`, `WeatherTodayViews.swift:22`,
  `CarPlayHandoffView.swift:48`.

**Сделать.**
1. Скрипт кегля по всем `Features/Map/*.swift`, кроме `Engine/`, `*Debug*`, `*Demo*` и
   `ApproachAlertView.swift`. Вид не меняется — в панелях, выверенных на SE, по роли не
   правим. Исключение — пункт 2.
2. `TripLiveBar.swift:137` → `denseNumeral(24, .heavy)` (как задумано); проверить на SE с
   длинным временем «23:59» и тремя цифрами камер — не переносится.
3. `MapLayersControl.swift`: `.rounded` → `.dense` (кроме `numeral`). `TripEndCard.swift` —
   тоже `.dense` (это 184, если 184 идёт раньше — пропустить здесь).
4. `.system(size:)`:
   - `SpeedHUDView:128` → `.dense(12)`; `NearestCameraReadout:65` → `.dense(12, .bold)`;
   - `ReportButton` — глифы внутри кнопки 56 pt → `.dense(12/19, …)` по месту, `xmark`
     вспышки отказа → `.dense(19, .bold)`;
   - `WeatherTodayViews:22` → `.roundedFree(size * 0.5, .semibold)`;
   - `CameraIconSheet:25` → `.dense(12, .medium)`, фон `Color.white` (`:50`) → `Theme.Scene.mapDay`;
   - `CarPlayHandoffView:48` → `.rounded(38, .semibold)`, фон `Color.black` → `// lint:allow экран передачи в машину`.
5. `cleanPaths` += `RadarMap/Features/Map/`, кроме `Engine/`, `ApproachAlertView.swift`, отладки.

**Готово, когда:** `DesignLintTests` зелёный на `Features/Map`; HUD и панель поездки на SE
не изменились, кроме среднего числа панели поездки.

**Проверить:** типы; `DesignLintTests`, `PerformanceBudgetTests`, `TripScreenLayout`-тесты;
снимки `-driveDemo`, `-demoRoute`, `-quickToggles`, `-openLayers`, `-demoWeatherToday`,
`-carScene` / `-handoffPreview`; AX3 на `-driveDemo`.

### 182. Чипы над картой — один `MapChip` — `plan/182-map-chips`

**Сейчас.** Десять своих чипов, у всех разные поля, высота и кромка:
- `FamilyLiveChip` и `FamilyNoticeChip` (`FamilyTripViews.swift:13, 77`);
- `DrivingHintChip` (`MapTickGates.swift:132`);
- `HintChip` (`MapScreen.swift:516`, поля 14×8, кромка `stroke`);
- `TripCameraChip` (`NavigationHUD.swift:81`, поля 7/14/5, 44);
- `TrafficScoreChip` (`TrafficLegendViews.swift:171`);
- `WeatherTodayChip` (`WeatherTodayViews.swift:38`, поля 8/12);
- `IdleCameraChip` (поля 7/14/5);
- `ParkedCarChip` (поля 8/14/7, кружок 24, 11 / 14 / 13);
- `StreetNamePill` (`edgeControl`).

**Сделать.**
1. `DesignSystem/MapChip.swift`: `MapChip(glyph: MapChip.Glyph?, title:, caption:, action:)`.
   `Glyph` — кружок 28 (`accentFill` + `onAccentFill` или `quietFill` + цвет), значок камеры
   или температура. Облик по 1.8.
2. Перевести все десять. Содержимое и логика те же, меняются подложка, поля, кегль
   (заголовок 15 semibold, подпись 12) и высота (44 у нажимаемых: `TripCameraChip`,
   `WeatherTodayChip`, `IdleCameraChip`, `ParkedCarChip`, `FamilyLiveChip`; 36 у справочных).
3. `StreetNamePill`: крупный вариант (CarPlay) остаётся 19 / 16×8, кромка → `edgePanel`.
4. Каталог: `MapChip` — нажимаемый и справочный, день / ночь.

**Готово, когда:** в `Features/Map` нет `liftedBackground(…, in: Capsule())` вне `MapChip`;
все чипы одной высоты в своём классе.

**Проверить:** типы; `DesignLintTests`, `TapTargetTests`; снимки `-demoParkedCar`,
`-demoFamilyLive`, `-demoFamilyNotice`, `-demoWeatherToday`, `-driveDemo` (чип камеры),
`-trafficTapDemo`, простой экран (чип камеры рядом).

### 183. Листы над картой — `plan/183-map-sheets`

**Сейчас.**
- `CameraDetailSheet.swift`:
  - поля 20 (`:72`); шапка 18 → 19 + 13 (`:142-146`);
  - теги 12 medium своими капсулами (`:157-179`);
  - заголовки блоков 14 semibold (`:215`, `:381`);
  - голосование «Стоит» зелёным и «Уже нет» красным на `quietFill` без `PressableStyle`
    (`:311-333`); «Стоит не там» — 14 на `surface` (`:340-354`);
  - плитки жалоб — глиф 18, подпись 12, высота 30 (`:428-456`), `.plain` (`:434`);
  - удаление — свой `destructiveButton` (`:505-513`).
- `NearbyCamerasSheet.swift`: камера 40 (`:80`), расстояние 13 (`:97`),
  `ContentUnavailableView` ×3.
- `AlongRouteSheet.swift` и `LongTripSheet.swift`:
  - чипы 14 высотой 36 (`AlongRouteSheet:129-139`, `LongTripSheet:249`);
  - строка — глиф в 36 (`AlongRouteSheet:240-242`), стрелка 22;
  - `.plain` ×3 в каждом.
- `LongTripMapSection.swift:143` — своя синяя кнопка.
- `TripodPlaceSheet` — 13 / 17 / 20.
- `WhatsNewSheet` — 14 / 16 / 28.
- `TrafficLegendViews` (листы) — 13 / 15 / 17 / 20.

**Сделать.**
1. Скрипт кегля по этим файлам (если 181 уже прошёл — только правки по роли).
2. `CameraDetailSheet`:
   - поля 16; шапка — `CameraIcon 44`, 19 semibold, 12;
   - теги → `StatusTag`; заголовки блоков → `GroupTitle`;
   - «Стоит» → `SecondaryButton`, «Уже нет» и «Стоит не там» → `QuietButton`;
   - удаление → `QuietButton(role: .destructive)`, подтверждение остаётся;
   - плитки жалоб → `ChoiceChip(style: .tile)` в сетке; исход отправки — `statePanel` с
     текстом 15.
3. `NearbyCamerasSheet`: `RowContent` (`CameraIcon 30`, расстояние — значение `.fact`),
   пустые → `EmptyState(card: false)`. То же для `RoutePanel.swift:761` и
   `MapScreen+ActionBar.swift:61`.
4. `AlongRouteSheet` / `LongTripSheet`: чипы → `ChoiceChip`, строки → `RowContent` со
   стрелкой `.rounded(24)`, `.plain` → `PressableStyle(.row)`.
   `LongTripMapSection:143` → `PillButton`.
5. `TripodPlaceSheet`, `TrafficLegendViews`: заголовок 19 semibold, текст 15, подписи 12.
   `WhatsNewSheet`: заголовок 24 bold, пункты — `RowContent`.

**Готово, когда:** в листах над картой ни одного `ContentUnavailableView`, зелёно-красного
голосования и чипа ниже 44.

**Проверить:** типы; `DesignLintTests`, `TapTargetTests`; снимки `-openScreen camera` / `-showCameraDetail`
(база, своя, отметка водителей — `-demoMobileTrust`), `-openScreen nearby` (с камерами и без),
`-openAlong` / `-alongLarge`, `-openLongTrip` / `-longTripSection`, `-demoHotspots` (тренога),
`-whatsNew`, `-showTrafficLegend`, `-trafficTapDemo`.

### 184. Экран поездки, «Поездка сохранена», проезд, остановки, дорога — `plan/184-trip-screens`

Файлы: `TripEndCard.swift`, `TripDetailSheet.swift`, `PassMapSheet.swift`,
`TripStopsSection.swift`, `CommuteDetailSheet.swift`.

**Сейчас.**
- `TripEndCard` лежит над картой, а набран `.rounded`:
  - поля 12 и 10 (`:67`, `:399`, `:431`, `:498`);
  - кегли 11 / 13 / 14 (`:239`, `:294`, `:391`, `:396`, `:418`, `:425`, `:450`, `:467`);
  - глиф 30 bold на плашке (`:251`).
- `TripDetailSheet`:
  - 14 / 11 / 13 (`:61`, `:65`, `:117`, `:567-590`);
  - `.plain` (`:140`, `:612`, `:720`);
  - `statCard(padding: 18 | 12, …)` (`:457`, `:717`);
  - `SectionHeader` «Пройденные камеры» (`:692`).
- `PassMapSheet`: 13 / 11 / 16 / 14 (`:273`, `:286`, `:380`, `:475`, `:519`, `:538`, `:575`);
  `.plain` (`:130`, `:581`).
- `TripStopsSection`: 14 / 17 (`:74`, `:87`).
- `CommuteDetailSheet`: 14 / 13 (`:124`, `:146`, `:164`).

**Сделать.**
1. Скрипт кегля по пяти файлам.
2. `TripEndCard`:
   - `.rounded` → `.dense`, `.numeral` → `.denseNumeral`;
   - поля карточки 16, внутренние блоки 12;
   - 46 остаётся одним числом-героем;
   - глиф на плашке → `IconBadge(size: 44)`;
   - кнопки — `PillButton` / `PrimaryButton` по роли (одна жёлтая).
3. `TripDetailSheet`, `PassMapSheet`:
   - шапки блоков → `CardHeader`, «Пройденные камеры» → `GroupTitle` + `RowGroup`;
   - `statCard(padding: 18 | 12, …)` → `statCard()`; `.plain` → `PressableStyle(.row)` / `(.card)`;
   - подписи 12, заголовки строк 15 semibold.
4. `TripStopsSection` и `CommuteDetailSheet`: строки → `RowContent`, «8:10 → 8:52» —
   значение `.fact`.
5. `cleanPaths` += эти пять файлов и `SpeedProfileChart.swift` (если не добавлен в 172).

**Готово, когда:** карточка «Поездка сохранена» на крупном шрифте не выходит за экран SE;
деталка поездки и проезд — на строках и заголовках «Итогов».

**Проверить:** типы; `DesignLintTests`, `TripTrackTests`, `DrivingScoreTests`; снимки
`-demoTripEnd`, `-demoMergePair`, `-demoMissedAlert`, `-itogiDemo -openFirstTrip`,
`-openFirstPass`, `-showCommute -demoCommutes`; AX3 на `-demoTripEnd`.

### 185. Онбординг — `plan/185-onboarding`

**Сейчас.**
- Заголовки 26 → 24 (`OnboardingView.swift:257, 294`, `OnboardingSetup.swift:82`).
- Языки — кнопки 44×36, ниже мишени (`OnboardingView.swift:232-234`).
- Значки 34 и 40 (`:276`, `:428`), подписи 14 / 13 (`:278`, `:321`, `:473`), поля 12 (`:445`).
- `OnboardingSegment` — белый `Color.white` на выбранном (`OnboardingSetup.swift:47`).
- Строка выбора — голый глиф 17 в 26, высота 60, поля 14 (`:166-184`).
- Пузырь голоса — радиус 14 числом и `.shadow` на составном виде (`:263-265`); 14 (`:271`).

**Сделать.**
1. Скрипт кегля по `OnboardingView.swift`, `OnboardingSetup.swift`. `OnboardingScenes.swift`
   (иллюстрации) не трогать, кроме R6 — `Color.black` в макете телефона → `// lint:allow рисунок`.
2. Заголовки страниц 24 bold, подзаголовок 15 `textSecondary`.
3. Языки: `.frame(width: 44, height: 36).tapTarget()`, кегль 12 bold.
4. Значки → `IconBadge 30` в строках разрешений, 44 в герое страницы. Карточка разрешения →
   `RowContent` в `statCard(padding: 0)` с полями 16×12; подпись-статус — `StatusTag`.
5. `OnboardingSegment`: белый → `Theme.onAccentFill`, глиф 12, высота сегмента не ниже 44.
6. Пузырь голоса: радиус `cornerMedium`, тень внутрь `.background { shape.fill(Theme.surface).shadow(…) }`.
7. Проверить «одна жёлтая на страницу» (`OnboardingView.swift:173-200`); второе действие —
   `SecondaryButton` или текстовая кнопка 15 semibold `accent` в `PressableStyle`.
8. `cleanPaths` += `RadarMap/Features/Onboarding/`.

**Готово, когда:** четыре страницы на SE без обрезки на ru и uz, все мишени не меньше 44.

**Проверить:** типы; `DesignLintTests`, `TapTargetTests`; снимки
`-showOnboarding -onboardingPage 0…3` (ru, uz, ночь, день, AX3 на SE).

### 186. CarPlay — то, что рисуем сами — `plan/186-carplay-drawn`

Файлы: `CarPlayOverlay.swift`, `CarPlayDashboardView.swift`, `Components/CarPlayStatusChips.swift`.
Системные шаблоны (`CPMapTemplate`, баннеры, списки) не трогаем — их рисует система.

**Сейчас.**
- Радиусы числом: капсула низа 22 (`CarPlayOverlay.swift:188-191`), плитка глифа 12
  (`:210`), плашка манёвра 13 (`:253`), карточка манёвра 18 (`:268-270`).
- Кегли 13 / 16 / 17 / 22 / 26 (`CarPlayOverlay.swift:206, 226, 257, 408, 435, 439`;
  `CarPlayDashboardView.swift:158, 175, 185, 188, 208, 216, 239`;
  `CarPlayStatusChips.swift:134`).
- Чипы состояния — фон 0,88 (`CarPlayStatusChips.swift:144`), капсулы низа — 0,94.

**Сделать.**
1. Скрипт кегля по трём файлам. Вид не меняется, по роли не правим: экран машины выверен
   по кадрам.
2. Радиусы: 22 → `Theme.cornerPanel`, 12 и 13 → `cornerSmall`, 18 → `cornerMedium`.
3. Фон чипов состояния → тот же `Theme.background.opacity(0.94)`, что у капсул низа: одна
   подложка над картой машины. Кромка цветом состояния остаётся.
4. `Color.black` / `Color.white` в `CarPlayLift` (`:470-471`) → `// lint:allow подъём без размытия`.
5. `cleanPaths` += эти три файла.

**Готово, когда:** кадры машины совпадают с `main` попиксельно, кроме радиусов (±2 pt).

**Проверить:** типы; `CarPlay*Tests`, `DesignLintTests`; кадры `-carplayPreview`,
`-carplayPreview -carplayWide`, `-carplayDashboard`, `-carplayConnected -demoRoute`.
В машину новый код попадает только через TestFlight — по слову владельца.

### 187. Сторож на всё приложение, каталог, мёртвый код — `plan/187-lint-all`

**Сделать.**
1. Скрипт кегля по оставшимся файлам `Features/Trip` («Итоги»): вид не меняется. Только
   если нет открытой ветки по «Итогам»; иначе исключить их списком.
2. `DesignLintTests.cleanPaths` → `RadarMap/Features/`, `RadarMap/CarPlay/`,
   `RadarMap/DesignSystem/`. Исключения — списком в тесте с причиной: `Engine/`,
   `ApproachAlertView.swift`, отладочные `*Debug*` / `*Demo*`, картинки шеринга.
3. Periphery (`.periphery.yml`): удалить осиротевшее — `SettingsIcon`, `EnergyBlockTitle`,
   `chartLegendDot`, `CommuteChartCard.LegendItem`, `MaintenanceChip`, `destructiveButton`,
   `Theme.settingsTile` и прочее, что найдёт.
4. `docs/design_catalog.md`: правила 1.1–1.13 короткими пунктами со ссылкой на этот план.
   В `CLAUDE.md`, раздел UI — одна фраза: облик проверяет `DesignLintTests`, строка — `ListRow`,
   графики — `ChartStyle`.
5. Итоговый лист владельцу: по одному снимку «до/после» на раздел, ночью, SE.

**Готово, когда:** `DesignLintTests` зелёный на всём приложении; Periphery не находит новых
мёртвых видов; каталог показывает все компоненты из 1.5–1.12.

**Проверить:** типы всех пяти целей (`tc.sh all`, `watch.sh` — правки `Shared/` и
`DesignSystem` видны часам и виджетам); полный прогон тестов.
