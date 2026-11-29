# Эталоны кадров экрана машины

Кадры последнего выпуска: с ними `tools/car_frames/shoot.py --reference` строит лист
«было / стало» (`tools/map_matrix/compare.py`). Папка на выпуск — `docs/car_frames/<версия>/`
(`2.2.61`, …), внутри `frames/<поверхность>_<WxH>/<тема>_<сцена>.png`. Пока пусто: первый
эталон появится после первого прогона на собранном выпуске.

Кадры уменьшены вдвое и сведены к 256 цветам (`REFERENCE_SCALE`, `REFERENCE_COLORS` в
`shoot.py`) — выпуск не больше 15 МБ. Сравнение идёт с такой же уменьшенной копией нового
прогона (`<out>/small`), поэтому пиксели сравнимы.

## Порядок

1. Собрать DEBUG выпуска в Xcode (`mcp__xcode__BuildProject`); `xcodebuild` не нужен.
2. Снять и проверить — свой симулятор по UDID, не `booted`:

   ```bash
   python3 tools/car_frames/shoot.py --udid <UDID> --app <…>/Debug-iphonesimulator/RadarMap.app \
     --reference docs/car_frames/<прошлая версия>
   ```

   Код выхода — код `check.py`: не 0 — выпуск не идёт.
3. `sheet.png` и `compare.png` из папки итога — владельцу.
4. Выпуск ушёл — записать эталон и закоммитить его отдельным коммитом:

   ```bash
   python3 tools/car_frames/shoot.py --udid <UDID> --app <…>/RadarMap.app \
     --export-reference docs/car_frames/<версия>
   du -sh docs/car_frames/<версия>   # не больше 15 МБ
   ```

5. Лист сравнивает только с прошлым выпуском: эталоны старше двух выпусков можно
   убрать — после «да» владельца.
