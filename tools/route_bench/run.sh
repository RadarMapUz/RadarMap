#!/bin/sh
# Повторяемый прогон эталона: ./run.sh <gpx> [папка_scratch]
# Ответы OSRM кэшируются в <scratch>/osrm_cache — повторный прогон сеть не трогает.
# Координаты остаются только в scratch; в репозиторий пишется фикстура шума (распределения).
set -eu
GPX="${1:?укажите экспорт поездок .gpx}"
SCRATCH="${2:-${TMPDIR:-/tmp}/route_bench}"
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
PBF="${OSM_PBF:-$HOME/RadarMapBuild/omt/uzbekistan.osm.pbf}"
mkdir -p "$SCRATCH"

cd "$HERE"
nice -n 15 python3 -m unittest -q test_route_bench
nice -n 15 python3 bench.py "$GPX" --scratch "$SCRATCH" >/dev/null

if [ -f "$PBF" ] && python3 -c 'import osmium' 2>/dev/null; then
  if [ ! -f "$SCRATCH/osm_index.json" ] || [ "$SCRATCH/nodes_needed.txt" -nt "$SCRATCH/osm_index.json" ]; then
    nice -n 15 python3 osm_index.py "$PBF" "$SCRATCH/nodes_needed.txt" "$SCRATCH/osm_index.json"
  fi
else
  echo "нет $PBF или pyosmium — классы по графовой скорости, без светофоров" >&2
fi

nice -n 15 python3 bench.py "$GPX" --scratch "$SCRATCH" \
  --fixture "$ROOT/RadarMapTests/Fixtures/gps_noise_owner.json" > "$SCRATCH/summary.out"
echo "агрегаты: $SCRATCH/summary.json"
echo "места расхождения (частное): $SCRATCH/divergences_private.json"
