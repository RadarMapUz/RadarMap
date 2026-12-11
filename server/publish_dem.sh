#!/bin/bash
# Публикация рельефа: подпись индекса ключом владельца и выкладка тайлов высот.
#
#   bash server/publish_dem.sh [~/RadarMapBuild/dem/publish]
#
# Запускает ВЛАДЕЛЕЦ с мака — ключ живёт там (~/.radarmap/ota_signing.pem).
# Сборка — server/build_dem.py build (docs/plan_relief_2026-12-11.md). Порядок
# как у основы карты (publish_omt.sh): тайлы, ПОСЛЕДНИМ — подписанный индекс.
# Телефон рельефа ещё не видит: он берёт тайлы только по адресам выпуска,
# поэтому следом — bash server/publish_tileset.sh, который вносит набор «dem»
# в подписанный корень.
set -euo pipefail
OUT="${1:-$HOME/RadarMapBuild/dem/publish}"
HOST="${RADARMAP_HOST:-radarmap-vps}"
WEBROOT="${RADARMAP_WEBROOT:-/opt/radarmap/www}"
KEY="${RADARMAP_OTA_KEY:-$HOME/.radarmap/ota_signing.pem}"
# Тайлов ~2,5 тыс. плюс каталоги; запас — как перед дорогами (radarmap-vps-inodes).
MIN_FREE_INODES="${RADARMAP_MIN_FREE_INODES:-350000}"
[ -f "$OUT/dem_index_payload.json" ] || { echo "нет сборки: python3 server/build_dem.py build …"; exit 1; }
[ -d "$OUT/dem" ] || { echo "нет каталога тайлов $OUT/dem"; exit 1; }
[ -f "$KEY" ] || { echo "нет ключа подписи: $KEY"; exit 1; }

# Каталог обязан совпасть с индексом: тайл без строки или строка без тайла —
# значит сборку трогали руками после build_dem.py.
python3 - "$OUT" <<'EOF'
import hashlib, json, os, sys
out = sys.argv[1]
payload = json.load(open(os.path.join(out, "dem_index_payload.json")))
ext = payload["ext"]
listed = set(payload["tiles"])
found = set()
for root, _, files in os.walk(os.path.join(out, "dem")):
    for name in files:
        rel = os.path.relpath(os.path.join(root, name), os.path.join(out, "dem"))
        if not rel.endswith("." + ext):
            sys.exit(f"лишний файл в сборке: {rel}")
        found.add(rel[:-len(ext) - 1])
if found != listed:
    sys.exit(f"каталог и индекс разошлись: лишних {len(found - listed)}, нет {len(listed - found)}")
for key, meta in payload["tiles"].items():
    with open(os.path.join(out, "dem", f"{key}.{ext}"), "rb") as handle:
        if hashlib.sha256(handle.read()).hexdigest() != meta["sha256"]:
            sys.exit(f"sha тайла {key} не сошёлся с индексом")
print(f"    сборка цела: {len(listed)} тайлов {ext}")
EOF

# Зумы, рамку и кодировку приложение берёт из вшитого стиля, а не из индекса.
python3 - "$OUT" "$(cd "$(dirname "$0")" && pwd)" <<'EOF'
import json, os, sys
here = sys.argv[2]
sys.path[:0] = [here, os.path.join(here, "omt")]
import build_dem, make_style
payload = json.load(open(os.path.join(sys.argv[1], "dem_index_payload.json")))
diff = build_dem.style_mismatch(payload, make_style.relief_source(""))
if diff:
    sys.exit("сборка не совпадает со стилем приложения (make_style.RELIEF_*): " + "; ".join(diff))
print("    зумы, рамка и кодировка совпадают со стилем")
EOF

free=$(ssh -o BatchMode=yes "$HOST" "df -i --output=iavail '$WEBROOT' | tail -1" | tr -d ' ')
[ "$free" -ge "$MIN_FREE_INODES" ] || { echo "на сервере свободно $free inode (< $MIN_FREE_INODES) — публикация остановлена"; exit 1; }

echo "→ подпись индекса"
sig=$(openssl pkeyutl -sign -inkey "$KEY" -rawin -in "$OUT/dem_index_payload.json" | base64 | tr -d '\n')
payload=$(base64 < "$OUT/dem_index_payload.json" | tr -d '\n')
printf '{"payload": "%s", "sig": "%s"}\n' "$payload" "$sig" > "$OUT/dem_index.json"

echo "→ выкладка тайлов"
ssh -o BatchMode=yes "$HOST" "rm -rf '$WEBROOT/dem.new' && mkdir -p '$WEBROOT/dem.new'"
COPYFILE_DISABLE=1 tar --no-xattrs -C "$OUT" -cf - dem | \
    ssh -o BatchMode=yes "$HOST" "tar -xf - -C '$WEBROOT/dem.new'"
# Поверх — переименованием, а не перезаписью: выпуски держат прежние тайлы
# жёсткими ссылками (publish_tileset.sh), их inode остаются нетронутыми.
ssh -o BatchMode=yes "$HOST" "
  set -e
  cd '$WEBROOT'
  rm -rf dem.prev
  if [ -d dem ]; then mv dem dem.prev; fi
  mv -T dem.new/dem dem
  rm -rf dem.new dem.prev"
echo "→ индекс последним"
scp -q -o BatchMode=yes "$OUT/dem_index.json" "$HOST:$WEBROOT/dem_index.json.new"
ssh -o BatchMode=yes "$HOST" "mv '$WEBROOT/dem_index.json.new' '$WEBROOT/dem_index.json'"
echo "опубликовано; дальше: bash server/publish_tileset.sh"
