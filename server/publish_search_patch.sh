#!/bin/bash
# Публикация заплатки поиска: search_patch.json — подписанный снимок принятых
# правок адресов, мест и названий улиц, которые ещё не вошли в карту.
#
#   bash server/publish_search_patch.sh <версия>
#   bash server/publish_search_patch.sh <версия> --dry-run
#   bash server/publish_search_patch.sh <версия> --yes     # без вопроса «да» (явно)
#
# Запускает ВЛАДЕЛЕЦ с локальной машины — или служба выпуска на ней же (канал
# «Адреса и места» в «Выкатке»). Ключ подписи живёт только здесь
# (~/.radarmap/ota_signing.pem): взломанный сервер не может ни подсунуть
# телефонам свой адрес, ни стереть чужой. Панель копит правки, подписывает
# человек, телефон проверяет подпись до применения (fail closed) и берёт файл
# раз в сутки; полная сборка карты потом вбирает те же правки, и заплатка
# сжимается следующей публикацией.
#
# Файл собирает панель на VPS, поэтому до подписи — проверка формата, пределов
# и утечек (map_edits.py --check-search-patch) и разница с прошлой публикацией.
set -euo pipefail

VERSION="${1:?номер версии заплатки (предыдущая +1)}"
# Только цифры: строка уходит внутрь ssh-команды, то есть в шелл на VPS от root.
[[ "$VERSION" =~ ^[0-9]+$ ]] || { echo "версия заплатки — только цифры: $VERSION"; exit 1; }
DRY_RUN=0
ASSUME_YES=0
for arg in "${@:2}"; do
    case "$arg" in
        --dry-run) DRY_RUN=1 ;;
        --yes) ASSUME_YES=1 ;;
        *) echo "неизвестный ключ: $arg"; exit 1 ;;
    esac
done

KEY="${RADARMAP_OTA_KEY:-$HOME/.radarmap/ota_signing.pem}"
HOST="${RADARMAP_HOST:-root@45.130.148.94}"
WEBROOT="${RADARMAP_WEBROOT:-/opt/radarmap/www}"
ADMIN="${RADARMAP_ADMIN:-/opt/radarmap/api/admin.py}"
HERE="$(cd "$(dirname "$0")" && pwd)"
# Последний подписанный и выложенный конверт — точка отсчёта для разницы.
LAST="${RADARMAP_SEARCH_PATCH_LAST:-$HOME/.radarmap/search_patch_published.json}"

[ -f "$KEY" ] || { echo "нет ключа подписи: $KEY"; exit 1; }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "→ Забираю заплатку с сервера…"
ssh "$HOST" "python3 $ADMIN --export-search-patch $VERSION" > "$WORK/patch.raw"

PREV_ARGS=()
[ -f "$LAST" ] && PREV_ARGS+=(--prev "$LAST")
if scp -q "$HOST:$WEBROOT/search_patch.json" "$WORK/published.json" 2>/dev/null; then
    PREV_ARGS+=(--prev "$WORK/published.json")
fi
# Подписываются не байты с сервера, а пересборка того, что показано выше
# (--canonical): повтор ключа в JSON Python и телефон читают по-разному.
python3 "$HERE/map_edits.py" --check-search-patch "$WORK/patch.raw" --expect-version "$VERSION" \
    --canonical "$WORK/patch.payload" "${PREV_ARGS[@]+"${PREV_ARGS[@]}"}" \
    || { echo "не подписываю: исправьте правки в панели"; exit 1; }

if [ "$DRY_RUN" = "0" ] && [ "$ASSUME_YES" = "0" ]; then
    # Только с живого терминала: из пайпа или cron «да» не придёт.
    [ -t 0 ] || { echo "нет терминала для подтверждения — запустите вручную или с --yes"; exit 1; }
    read -r -p "Подписать и опубликовать заплатку v$VERSION? Введите «да»: " ANSWER
    [ "$ANSWER" = "да" ] || { echo "не подтверждено — ничего не подписано"; exit 1; }
fi

SIG=$(openssl pkeyutl -sign -inkey "$KEY" -rawin -in "$WORK/patch.payload" | base64 | tr -d '\n')
PAYLOAD=$(base64 < "$WORK/patch.payload" | tr -d '\n')
printf '{"payload": "%s", "sig": "%s"}\n' "$PAYLOAD" "$SIG" > "$WORK/search_patch.json"

openssl pkeyutl -verify -pubin \
    -inkey <(openssl pkey -in "$KEY" -pubout) \
    -rawin -in "$WORK/patch.payload" \
    -sigfile <(printf '%s' "$SIG" | base64 -d) >/dev/null \
    || { echo "подпись не сошлась локально — не публикую"; exit 1; }

if [ "$DRY_RUN" = "1" ]; then
    echo "--dry-run: собрано и проверено, не заливаю"
    cat "$WORK/patch.payload"; echo
    exit 0
fi

# Атомарно: телефон не должен увидеть половину файла.
scp -q "$WORK/search_patch.json" "$HOST:$WEBROOT/search_patch.json.tmp"
ssh "$HOST" "mv $WEBROOT/search_patch.json.tmp $WEBROOT/search_patch.json"
mkdir -p "$(dirname "$LAST")"
cp "$WORK/search_patch.json" "$LAST"
ssh "$HOST" "python3 $ADMIN --mark-search-patch $VERSION" >/dev/null
echo "опубликовано: заплатка v$VERSION ($(wc -c < "$WORK/search_patch.json") байт)"
echo "приложения подхватят в течение суток, на холодном старте — сразу"
