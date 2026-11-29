# Списки к этапу Б (порядок в папке и рабочих копиях), 29.11.2026

Только списки — ничего не удалено и не перенесено. Каждое действие — после «да» владельца.

## Б.2–Б.3. Папка `~/Zafar/RadarMap`

Ветка `plan/2-energy-a` (19.10), позади `main` на 1455 коммитов. Незакоммиченное:

| Файл | Сравнение с `main` | Что предлагаю |
|---|---|---|
| `server/build_mvt.py`, `build_roads.py`, `road_metrics.py`, тесты к ним, `test_surface_check.py` | отличаются | смысл правки ширины 24.11 переносится веткой `plan/108-width-priority` (Б.1) |
| `server/render_preview.py`, `server/audit_signal_positions.py`, `server/fixtures/median_sampling.json` | совпадают с `main` | ничего, уже в `main` |
| `docs/roads_*_2026-11-1x.md` (5 файлов) | совпадают с `main` | ничего |
| `docs/plan_road_geometry_2026-11-24.md` | нет в `main` | переносится веткой Б.1 |
| `docs/plan_map_drive_route_2026-11-29.md`, `plan_next_2026-11-29.md` | в `main` новее / переносится | копии в старой папке не нужны |
| `RadarMap/.../RoadPilot*.swift` (5 файлов), `RoadPilotFrameTests.swift`, 5301 ассет `RoadPilotAssets` | нет в `main` | «Пилот дорог» — экран сверки дорог со снимками. **Решение владельца:** нужен ли он в `main` |
| `EngineMapStyle.swift`, `EngineMapView.swift`, `EngineModernStyle.swift`, `MapScreen.swift`, `EngineMapStyleTests.swift` | отличаются | правки светофоров и ключ `-inspectRoad` в `main` уже есть (14.11); остальное — обвязка «Пилота» |
| `CLAUDE.md`, `Shared/Localizable.xcstrings` | отличаются | в `main` новее |
| `.claude/launch.json`, файл `41.3380,69.2700` | нет в `main` | случайные, удалить |

Предложение: после Б.1 — `git stash push -u -m "radarmap-old-folder-2026-11-29"` (ничего не теряется), затем папку переключить на `main` или пометить `README_OLD.md`.

## Б.4. Рабочие копии `~/Zafar/RadarMap-wt` — 117, занимают 14 ГБ

**Слиты в `main` — 108.** Предлагаю удалить списком (`git worktree remove`; ветки остаются, код в `main`).

**Не слиты — 9, не трогать без решения:**

| Дата | Ветка | Что |
|---|---|---|
| 29.11 | `plan/107-car-frames` | идёт сейчас (этап А) |
| 29.11 | `plan/108-width-priority` | идёт сейчас (Б.1) |
| 14.11 | `plan/98-publish-roads-files` | ручная публикация везёт `search_names.py` |
| 14.11 | `plan/94-report-ux` | вопрос «радар ещё стоит?» после вытеснения |
| 14.11 | `plan/93-tripod-icons` | тренога и передвижной радар — янтарный ромб |
| 06.11 | `plan/52-variant-progress`, `53-fines-law`, `54-weather-alerts` | три ветки начала ноября |
| 22.10 | `plan/27k-camera` | — |

## Б.5. Папки сборок

- `~/Zafar/RadarMap/build_*` — 11 папок, 4,9 ГБ (`build_sim` 1,2 ГБ, `build_test2` 702 МБ, `build_simrel`/`simrel2` по 621 МБ…).
- `~/Zafar/RadarMap-wt/main/build_main` — 985 МБ (из неё берётся MapLibre для проверки типов — **оставить**).

Пересобираются Xcode'ом; удаление освобождает ~4,9 ГБ.

## Б.6. Записи `git stash` — 50

Все 50 — `xcode-rewrite-not-for-commit-*` (9.11–14.11): Xcode переписывает каталоги строк при сборке, их откладывали, чтобы не попали в коммит. Своего кода в них нет. Предлагаю удалить все (`git stash clear`) — **необратимо**, только по «да».
