#!/bin/zsh
# Счётчики Perf (os_signpost, подсистема uz.radarmap.ios, категория perf) за окно
# работающей DEBUG-сборки: сколько раз пересобрался каждый лист, модель карты,
# apply движка и поля MapFrameState. Одна команда на «до» и одна на «после».
#
#   zsh tools/perf_counts/count.sh <UDID> [секунд=40] [папка=/tmp]
#
# Приложение уже запущено на симуляторе <UDID> (своём, не booted) и едет по
# сценарию (docs/perf_audit_2026-10-26.md, «Сценарии»).
set -e
UDID=${1:?UDID симулятора}
SECS=${2:-40}
DIR=${3:-${TMPDIR:-/tmp}}
STAMP=$(date +%H%M%S)
TRACE="$DIR/perf_counts_$STAMP.trace"
xcrun xctrace record --template "Time Profiler" --instrument os_signpost \
  --device "$UDID" --attach RadarMap --time-limit "${SECS}s" --output "$TRACE" >/dev/null
xcrun xctrace export --input "$TRACE" \
  --xpath '/trace-toc/run[@number="1"]/data/table[@schema="os-signpost"]' > "$TRACE.xml"
python3 -I "${0:A:h}/count.py" "$TRACE.xml" "$SECS"
echo "трасса: $TRACE"
