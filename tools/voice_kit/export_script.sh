#!/bin/sh
# Экспорт сценария диктора из кода приложения: script_uz.csv и core_uz.txt
# (ядро для наборов ElevenLabs), script_ru.csv по запросу. Запускать после
# любой правки VoiceEvent/VoiceComposer/VoiceScript — тесты
# VoiceComposerTests.testScriptCSVMatchesCode и testCoreListMatchesCode
# сверяют файлы с кодом.
#
#   tools/voice_kit/export_script.sh        # script_uz.csv + core_uz.txt
#   tools/voice_kit/export_script.sh ru     # script_ru.csv
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
lang="${1:-uz}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
swiftc -O -parse-as-library -o "$work/export" \
    "$root/RadarMap/Models/VoiceEvent.swift" \
    "$root/RadarMap/Models/VoiceComposer.swift" \
    "$root/RadarMap/Models/VoiceScript.swift" \
    "$here/ExportScript.swift"
"$work/export" "$lang" > "$here/script_$lang.csv"
echo "готово: $here/script_$lang.csv ($(($(wc -l < "$here/script_$lang.csv") - 1)) отрывков)"
if [ "$lang" = uz ]; then
    "$work/export" core > "$here/core_uz.txt"
    echo "готово: $here/core_uz.txt ($(wc -l < "$here/core_uz.txt" | tr -d ' ') отрывков ядра)"
fi
