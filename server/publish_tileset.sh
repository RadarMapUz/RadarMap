#!/bin/bash
# Выпуск тайлов по версии: /radarmap/v/<N>/{mvt,omt,idx} + подписанный корень.
#
#   bash server/publish_tileset.sh            # выпустить из опубликованного
#   bash server/publish_tileset.sh --dry-run  # собрать и подписать, не выкладывая
#
# Запускает ВЛАДЕЛЕЦ с мака, ПОСЛЕ publish_roads.sh и publish_omt.sh (и
# publish_dem.sh, если на сервере есть рельеф — тогда в выпуск входит и он): выпуск
# ничего не собирает, он замораживает то, что уже опубликовано и подписано.
# Источник правды — подписанные mvt_index.json и omt_index.json с сервера,
# проверенные здесь открытым ключом: корзины не могут разойтись с тайлами.
#
# Зачем (docs/plan_map_offline.md §2.2):
#  - адрес тайла с версией не меняет содержимого никогда, и nginx отдаёт его с
#    кэшем на год (`immutable`) — телефон перестаёт перекачивать тайлы каждые
#    5 минут, а новая публикация не делает дыр: у неё другие адреса;
#  - индекс корзинами по клетке z10 (16–55 КБ своего района) вместо 50 МБ
#    на страну.
#
# Тайлы выпуска — жёсткие ссылки на опубликованные (cp -al): ноль лишнего
# места. Это безопасно, потому что публикации НЕ переписывают файлы на месте —
# они собирают новый каталог и переименовывают его поверх (mvt.new → mvt), и
# старые inode остаются за выпуском нетронутыми.
#
# Старые адреса (/radarmap/mvt/, /radarmap/omt/) не трогаются: приложения,
# которые уже у людей, продолжают работать как работали.
set -euo pipefail

KEY="${RADARMAP_OTA_KEY:-$HOME/.radarmap/ota_signing.pem}"
HOST="${RADARMAP_HOST:-radarmap-vps}"
WEBROOT="${RADARMAP_WEBROOT:-/opt/radarmap/www}"
KEEP="${RADARMAP_TILESET_KEEP:-2}"
HERE="$(cd "$(dirname "$0")" && pwd)"
DRY_RUN=0
[ "${1:-}" = "--dry-run" ] && DRY_RUN=1

[ -f "$KEY" ] || { echo "нет ключа подписи: $KEY"; exit 1; }
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
openssl pkey -in "$KEY" -pubout -out "$WORK/pub.pem" 2>/dev/null

# Номер выпуска — время до минуты: растёт сам, и по нему видно, когда выпущено.
VERSION="$(date -u +%y%m%d%H%M)"
echo "=== выпуск v$VERSION ==="

# --- 1. Подписанные индексы с сервера, проверка открытым ключом ---
open_signed() {   # $1 — имя на сервере, $2 — куда положить полезную нагрузку
    scp -q -o BatchMode=yes "$HOST:$WEBROOT/$1" "$WORK/$1"
    python3 - "$WORK/$1" "$2" "$WORK/$1.sig" <<'EOF'
import base64, json, sys
envelope = json.load(open(sys.argv[1]))
open(sys.argv[2], "wb").write(base64.b64decode(envelope["payload"]))
open(sys.argv[3], "wb").write(base64.b64decode(envelope["sig"]))
EOF
    openssl pkeyutl -verify -pubin -inkey "$WORK/pub.pem" -rawin \
        -in "$2" -sigfile "$WORK/$1.sig" >/dev/null \
        || { echo "подпись $1 не сошлась — выпуск остановлен"; exit 1; }
    echo "    $1: подпись верна"
}
open_signed mvt_index.json "$WORK/mvt_payload.json"
open_signed omt_index.json "$WORK/omt_payload.json"
# Рельеф (build_dem.py, publish_dem.sh) — по желанию: нет индекса — выпуск без
# набора «dem», и приложение рисует карту без рельефа, как раньше.
DEM=0
DEM_SET=()
# Ответ сервера — ровно yes/no: сбой ssh (код 255) не должен читаться как
# «рельефа нет» и молча выкидывать набор из выпуска.
HAS_DEM=$(ssh -o BatchMode=yes "$HOST" "if [ -f '$WEBROOT/dem_index.json' ]; then echo yes; else echo no; fi") || HAS_DEM=""
case "$HAS_DEM" in
    yes|no) ;;
    *) echo "не удалось узнать, есть ли рельеф на сервере («$HAS_DEM») — выпуск остановлен"; exit 1 ;;
esac
if [ "$HAS_DEM" = yes ]; then
    open_signed dem_index.json "$WORK/dem_payload.json"
    DEM_SPEC=$(python3 -c "import json,sys;p=json.load(open(sys.argv[1]));print(f\"{p['ext']}:{p['bucketZoom']}\")" "$WORK/dem_payload.json")
    DEM_SET=("dem=$WORK/dem_payload.json:dem:$DEM_SPEC")
    DEM=1
fi

# --- 2. Корзины и корень ---
python3 "$HERE/tile_buckets.py" "$VERSION" "$WORK/out" \
    "mvt=$WORK/mvt_payload.json:mvt:mvt" "omt=$WORK/omt_payload.json:omt:pbf" ${DEM_SET[@]+"${DEM_SET[@]}"}

sig=$(openssl pkeyutl -sign -inkey "$KEY" -rawin -in "$WORK/out/tiles_root_payload.json" | base64 | tr -d '\n')
payload=$(base64 < "$WORK/out/tiles_root_payload.json" | tr -d '\n')
printf '{"payload": "%s", "sig": "%s"}\n' "$payload" "$sig" > "$WORK/tiles_root.json"
echo "    корень подписан: $(wc -c < "$WORK/tiles_root.json" | tr -d ' ') байт"

if [ "$DRY_RUN" = "1" ]; then
    echo "--dry-run: на сервер ничего не выкладывалось"
    exit 0
fi

# --- 3. Тайлы выпуска: жёсткие ссылки на опубликованное ---
# Самопроверка выборкой: тайл на диске обязан совпасть с подписанным sha.
# Расхождение значит, что между скачиванием индекса и снимком прошла другая
# публикация, — тогда выпуск не выкладывается вовсе.
SAMPLE_ARGS=("$WORK/mvt_payload.json" "$WORK/omt_payload.json")
[ "$DEM" = 1 ] && SAMPLE_ARGS+=("$WORK/dem_payload.json")
python3 - "${SAMPLE_ARGS[@]}" > "$WORK/sample.txt" <<'EOF'
import json, random, sys
rng = random.Random(0)
sets = [(sys.argv[1], "mvt", "mvt"), (sys.argv[2], "omt", "pbf")]
if len(sys.argv) > 3:
    sets.append((sys.argv[3], "dem", json.load(open(sys.argv[3]))["ext"]))
for path, folder, ext in sets:
    tiles = json.load(open(path))["tiles"]
    for key in rng.sample(sorted(tiles), min(40, len(tiles))):
        meta = tiles[key]
        print(f"{meta['sha256'] if isinstance(meta, dict) else meta}  {folder}/{key}.{ext}")
EOF
scp -q -o BatchMode=yes "$WORK/sample.txt" "$HOST:/tmp/radarmap_tileset_sample.txt"
ssh -o BatchMode=yes "$HOST" "set -e; D='$WEBROOT/v/$VERSION'; \
    if [ -e \"\$D\" ]; then echo 'выпуск $VERSION уже существует — подождите минуту'; exit 1; fi; \
    rm -rf \"\$D.new\"; mkdir -p \"\$D.new\"; \
    cp -al '$WEBROOT/mvt' \"\$D.new/mvt\"; cp -al '$WEBROOT/omt' \"\$D.new/omt\"; \
    if [ '$DEM' = 1 ]; then cp -al '$WEBROOT/dem' \"\$D.new/dem\"; fi; \
    cd \"\$D.new\" && sha256sum --quiet -c /tmp/radarmap_tileset_sample.txt \
      || { echo 'выборка тайлов не сошлась с подписанным индексом — выпуск остановлен'; rm -rf \"\$D.new\"; exit 1; }; \
    echo \"    тайлы выпуска на месте, выборка \$(wc -l < /tmp/radarmap_tileset_sample.txt) сошлась\""

# --- 4. Корзины ---
COPYFILE_DISABLE=1 tar --no-xattrs -C "$WORK/out" -czf - idx | \
    ssh -o BatchMode=yes "$HOST" "set -e; D='$WEBROOT/v/$VERSION'; tar -xzf - -C \"\$D.new\"; \
        find \"\$D.new/idx\" -name '*.bin' | wc -l | xargs echo '    корзин:'; \
        mv -T \"\$D.new\" \"\$D\""

# --- 5. Корень — ПОСЛЕДНИМ: телефон не увидит выпуска, пока не легло всё ---
scp -q -o BatchMode=yes "$WORK/tiles_root.json" "$HOST:$WEBROOT/tiles_root.json.new"
ssh -o BatchMode=yes "$HOST" "mv '$WEBROOT/tiles_root.json.new' '$WEBROOT/tiles_root.json'"
echo "    tiles_root.json выложен"

# --- 6. Старые выпуски: держим $KEEP последних ---
# Телефон, взявший прошлый корень минуту назад, ещё качает по его адресам.
ssh -o BatchMode=yes "$HOST" "cd '$WEBROOT/v' && ls -1 | grep -E '^[0-9]+\$' | sort -n | head -n -$KEEP | xargs -r rm -rf; \
    echo \"    выпуски на сервере: \$(ls -1 | grep -E '^[0-9]+\$' | tr '\n' ' ')\""
echo "готово: v$VERSION"
