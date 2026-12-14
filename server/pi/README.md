# Тяжёлые сборки на офисном Pi

Дороги с тайлами (раз в неделю) и граф OSRM (раз в месяц) собирает Raspberry Pi 5
`malinka` в офисе. VPS их собрать не может: стране нужно до 14 ГБ памяти, графу —
3 ГБ, а у VPS 1,9 ГБ.

## Как это работает

1. Pi сам ходит на VPS через туннель `wgrl`, ключом `/root/.ssh/vps_gate`.
   На VPS этот ключ попадает только в шлюз `/usr/local/bin/radarmap-pi-gate`
   (`restrict,from="10.20.0.2",command=…`). VPS сам на Pi не ходит.
2. Через шлюз Pi забирает свежий код сборок (`get-code`), выгрузку OSM, которую
   VPS скачал сам (`get-roads-pbf`), и правки панели, открытые только на чтение
   (`get-edits`, `get-route-patches`). Всё это только чтение.
3. Pi собирает тем же кодом, что лежит на VPS. Дороги — через `update_roads.sh`
   с проверкой детерминизма и метриками, граф — через `graph_refresh.py build`
   и `audit` против боевого.
4. Готовый результат одним архивом едет в ящик `/opt/radarmap/pi/inbox`
   (`put-candidate`: sha256 и размер сверяются, в ящике по одному архиву каждого
   вида). Архивы прошлых сборок хранятся на Pi (последние 4), на VPS их нет.
5. VPS по крону (`pi_vps.py accept`) проверяет архив и ставит его туда, откуда
   работает прежняя логика:
   - дороги кладутся в `work/roads_tiles_candidate`. VPS сверяет sha всех файлов,
     заранее прогоняет ворота `roads_gate.py` (только для отчёта) и
     `admin.py --sweep`. Публикует, как и раньше, мак владельца командой
     `publish_roads.sh --auto`, потому что ключ подписи есть только там;
   - граф кладётся в `osrm-mld/candidate-Д` и `ch-candidate-Д`. Это делается
     ночью при тех же условиях, что у `graph_refresh.py upload`. VPS сверяет
     sha, проверяет, что образ совпадает с боевым, и поднимает кандидата на
     `127.0.0.1:8095` боевым amd64-образом: так видно, что файлы, собранные на
     ARM, открываются, а 20 пар отвечают как CH на 8092. Подмену делает
     сам VPS (`RADARMAP_PI_AUTOSWITCH=1` в строке крона, см. ниже) или
     владелец (`graph_refresh.py switch … --i-am-owner`).

## Что работает само

После разовой выкладки людям делать нечего, кроме слова «катим» на установку
частей VPS:

- таймеры с `Persistent=true`: пропущенный из-за выключения запуск
  догоняется при загрузке;
- временные сбои (туннель, VPS занят, выгрузка сменилась, обрыв заливки)
  дают код 75, и systemd повторяет запуск каждые 30 мин
  (`Restart=on-failure`, `RestartPreventExitStatus=1`). Повтор не собирает
  заново то, что уже собрано: архив просто досылается. Код 1 (сборка или аудит
  не прошли, VPS отверг) ждёт следующего срока;
- самоочистка. Pi не копит: после сдачи удаляются выгрузка, экстракты,
  распакованный кандидат и копии выгрузки в сборках графа. Остаются 2 последних
  архива каждого вида, 2 сборки графа (сданная и прежняя: эталон для аудита после
  подмены) и 30 журналов. Если места меньше 20 ГБ или inode меньше 1 млн, Pi
  сначала чистит. На VPS в ящике лежит один архив вида, кандидат графа один
  (прежние и недолитые удаляются, `.failed` — через 14 дней), кандидат дорог
  один. Место и inode проверяются до приёма;
- перегрев не валит сборку, а ставит её на паузу (см. ниже);
- Uptime Kuma получает «up» или «down» о каждом исходе: успех, повтор, сбой,
  отказ VPS. Адреса — `/etc/malinka/kuma-push-roads` и `kuma-push-osrm`, без
  файла пуш пропускается;
- граф подменяется сам: в строке крона `accept osrm` стоит
  `RADARMAP_PI_AUTOSWITCH=1`. Подмена делается логикой `graph_refresh.switch_script`
  с пробой и откатом, сначала MLD, потом CH той же даты.

## Запасной путь

Если в офисе нет света или интернета, кандидат не приходит. Пользователи этого
не видят: телефоны работают на опубликованных тайлах и на боевом графе.
Pi догоняет сам, когда включается.

- VPS продолжает делать то, что делал раньше: по воскресеньям в 04:17
  запускает `update_roads.sh` (свежая выгрузка и экстракты), 2-го числа
  считает лимиты. Страну и граф VPS собрать не может физически: им нужно 14 и
  3 ГБ памяти при его 1,9 ГБ. Поэтому автоматический запасной путь для них —
  работа на прежних данных, которые остаются целы, а не сборка на VPS.
- В понедельник в 09:00 `pi_vps.py check` пишет в Telegram, если кандидат дорог
  со свежей выгрузки не пришёл или кандидата графа нет больше 40 дней.
- Одно звено остаётся вне Pi по замыслу: подписывает и публикует дороги мак
  (`publish_roads.sh --auto` в launchd), потому что ключ подписи нельзя держать
  ни на VPS, ни на Pi.

Если VPS отверг сданный архив (видно в `status.json`), Pi не шлёт его снова,
а помечает отказ в журнале и Kuma; пересобрать — `radarmap-pi-build roads --force`.
Архив графа назван датой (`osrm-mld-Д.tgz` → `candidate-Д`): вторая сборка в тот
же день на VPS считается лишней, для неё — `--date` другого дня.

Лимиты скорости остаются на VPS: это 21 с и 567 МБ, переносить там нечего.

## Нагрузка и температура

Pi стоит в закрытом месте и греется, поэтому сборка идёт не на полную мощность.
Температура важнее скорости:

- юниты: `CPUQuota=400%` (все 4 ядра), `Nice=19`, `IOSchedulingClass=idle`,
  `MemoryMax=6500M` (VPN и Kuma не вытесняются, остальное уходит в подкачку на NVMe);
- OSRM работает в 4 потока (`RADARMAP_PI_THREADS`), контейнеры запускаются с
  `docker --cpus=4` (`RADARMAP_PI_DOCKER_ARGS`): Docker не входит в cgroup юнита.
  Если в корпусе жарко, задайте в юните `Environment=RADARMAP_PI_THREADS=2` и
  `RADARMAP_PI_DOCKER_ARGS=--cpus=2`. Сборка дорог (`build_roads.py`) пока идёт
  в один процесс;
- термопредохранитель в `pi_build.py`. Перед каждым тяжёлым шагом при
  температуре выше 75 °C он ждёт, пока Pi остынет до 65 °C. Если перегрев
  случился во время шага, он посылает `SIGSTOP` группе процессов шага и
  `docker pause` контейнерам OSRM, а при 65 °C возобновляет работу. Сборка при
  этом не падает. Пороги задаются через `RADARMAP_PI_TEMP_HOT` и
  `RADARMAP_PI_TEMP_COOL`;
- частота CPU ограничена на самом Pi (`arm_freq=1800` в `/boot/firmware/config.txt`).

## Расписание (Ташкент)

| Где | Когда | Что |
|---|---|---|
| VPS | вс 04:17 | `update_roads.sh`: свежая выгрузка и экстракты (как было) |
| Pi | каждые 10 мин | `radarmap-pi-poll.timer`: «Выпустить сейчас» из панели → запуск сборки дорог |
| Pi | вс 05:15 | `radarmap-pi-roads.timer`: сборка дорог и архив в ящик |
| Pi | каждую ночь 01:40 | `radarmap-pi-nightly.timer`: `pi_build.py nightly` — собирает дороги, только если с прошлой сборки появились принятые правки панели (хэш правок изменился), иначе выходит без работы; утром остаётся нажать «Выкатить» |
| VPS | каждый час в :40 | `pi_vps.py accept roads` (если ящик пуст — ничего не делает) |
| Pi | первый пн месяца, 01:30 | `radarmap-pi-osrm.timer`: граф, аудит, архивы |
| VPS | 02:00–05:59, каждые 20 мин | `pi_vps.py accept osrm` (те же ворота ночи и нагрузки) |
| VPS | пн 09:00 | `pi_vps.py check`: пришло ли |

Мак публикует дороги по воскресеньям в 10:00. Если кандидат с Pi опоздает,
публикация выйдет в следующий запуск. Приём дорог (каждый час в :40) и
публикация с мака общего замка не имеют: если они совпадут, публикация
сорвётся (подпись мусор не пропустит) и её надо повторить. Поэтому публикацию
лучше передвинуть на понедельник.

## Отчёт по правкам

Сборка дорог пишет `edits_report.json` рядом с тайлами: по строке на каждую
правку снимка — `[{id, version, applied, reason}]`, причина по-русски («дальше
25 м от дороги», «контур мал», …). Файл едет внутри кандидата (он в
SHA256SUMS), а в `build.json` лежат `edits_count` и `edits_lost`. После приёма
кандидата `pi_vps.py accept roads` вызывает на VPS
`python3 /opt/radarmap/api/admin.py --ingest-build-report <кандидат>/edits_report.json`
— панель ставит правкам `built_at` и `build_reason`. Упавший вызов приём не
ломает: в `/var/log/radarmap-pi.log` пишется строка, в `status.json` —
`ingest: "не удалась"`.

## Выкладка

Сначала VPS, потом Pi: без нового шлюза Pi получает `denied`. VPS выкладывается
**только по слову владельца «катим»**. Перед выкладкой проверить `df -i /`.

### VPS

```bash
cd server
F="pi/pi_vps.py pi/pi_build.py build_osrm_mld.sh roads_gate.py osrm/graph_refresh.py osrm/car_radarmap.lua osrm/route_patches.py osrm/turn_audit.py osrm/route_audit.py osrm/audit_pairs.json osrm/patches/route_patches.json"
bash drift.sh --gate $F pi/radarmap-pi-gate update_roads.sh search_names.py search_streets.py
ssh radarmap-vps 'mkdir -p /opt/radarmap/pi/code/server /opt/radarmap/pi/inbox && chmod 700 /opt/radarmap/pi/inbox && cp /usr/local/bin/radarmap-pi-gate /usr/local/bin/radarmap-pi-gate.prev'
COPYFILE_DISABLE=1 tar --no-xattrs -cf - $F | ssh radarmap-vps 'tar -xf - -C /opt/radarmap/pi/code/server --no-same-owner'
scp pi/radarmap-pi-gate radarmap-vps:/usr/local/bin/radarmap-pi-gate
scp update_roads.sh radarmap-vps:/opt/radarmap/update_roads.sh
scp search_names.py search_streets.py radarmap-vps:/opt/radarmap/work/
```

`update_roads.sh` на самом VPS работает как раньше: новые переменные
`RADARMAP_EDITS` и `RADARMAP_LOCK` задаёт только Pi. `search_streets.py` нужен
в любом случае: `build_roads.py` импортирует его при старте, а на VPS этого
файла нет (в 09.12 его не везёт `install_roads_pipeline.sh`). Без него сборка
падает и на VPS, и на Pi.

Крон: добавить три строки из `crontab.txt` (блок «Сборки на Pi»), раскомментировав их.

Проверка шлюза — так, как его вызывает Pi:

```bash
ssh radarmap-vps 'g() { SSH_ORIGINAL_COMMAND="$*" /usr/local/bin/radarmap-pi-gate; }; g info | head -c 400; echo; g get-code | tar -tzf - | wc -l; g get-edits | head -c 200; echo; g bogus; echo "код $?"'
```

### Pi

```bash
scp server/pi/radarmap-pi-build server/pi/systemd/* server/pi/bot-actions/*.json server/pi/advice/50-radarmap-advice malinka-vpn:/tmp/
ssh malinka-vpn 'sudo apt-get install -y osmium-tool python3-pyosmium pigz &&
  sudo install -m 755 /tmp/radarmap-pi-build /usr/local/sbin/ &&
  sudo install -m 644 /tmp/radarmap-pi-*.service /tmp/radarmap-pi-*.timer /etc/systemd/system/ &&
  sudo install -m 644 /tmp/5?-radarmap-*.json /etc/malinka/bot-actions.d/ &&
  sudo install -m 755 /tmp/50-radarmap-advice /etc/malinka/advice.d/ &&
  sudo systemctl daemon-reload && sudo systemctl enable --now radarmap-pi-roads.timer radarmap-pi-osrm.timer radarmap-pi-nightly.timer'
```

Подкачка 16 ГБ на NVMe (`/swapfile-radarmap`, prio 10, после zram) уже
заведена 09.12 при пробном прогоне. На новой машине:

```bash
sudo fallocate -l 16G /swapfile-radarmap && sudo chmod 600 /swapfile-radarmap && sudo mkswap /swapfile-radarmap && sudo swapon -p 10 /swapfile-radarmap && echo '/swapfile-radarmap none swap sw,pri=10 0 0' | sudo tee -a /etc/fstab
```

Пульт по желанию: адрес push-монитора Uptime Kuma в
`/etc/malinka/kuma-push-roads` и `/etc/malinka/kuma-push-osrm`.

Первый прогон вручную, без ожидания воскресенья:

```bash
ssh malinka-vpn 'sudo systemctl start radarmap-pi-roads.service; journalctl -fu radarmap-pi-roads'
```

## Кнопки в Telegram-боте Pi

`bot-actions/*.json` — действия для меню «⚙️ Действия» бота `malinka-bot`
(формат описан в `/etc/malinka/bot-actions.d/README.txt`):

| Кнопка | Что делает |
|---|---|
| 📡 Радары: свежий реестр | VPS качает реестр МВД (`update_cameras.py`, как недельный крон) и пишет только кандидата `www/cameras_candidate.json`; в ответе — боевая база против кандидата и что осталось на маке: `append_registry.py` → проверка → `deploy_db.sh <версия>`. Подпись базы только на маке, поэтому на Pi только подготовка |
| ▶️ Собрать дороги сейчас | запускает `radarmap-pi-roads.service` с его ограничениями; ответ — итог и хвост журнала. Если выгрузка уже собрана и сдана — «уже сдано» |
| ▶️ Собрать граф OSRM сейчас | так же, `radarmap-pi-osrm.service` |
| 📊 RadarMap: статус | до 8 строк: что собрано и сдано, принял ли VPS, отказы, свежесть выгрузки, температура Pi |

Установка на Pi: `sudo install -m 644 server/pi/bot-actions/*.json /etc/malinka/bot-actions.d/`.

Советы (`advice/50-radarmap-advice` → `/etc/malinka/advice.d/`, исполняемый):
бот сам предлагает действие с кнопкой. Совет строится по состоянию Pi и одному
запросу `info` к шлюзу, без egov и сборок, и укладывается в секунды. Что он
замечает: сборка упала → кнопка повторить; дороги из свежей выгрузки не собраны
больше суток или граф старше 35 дней → кнопка собрать; VPS отверг кандидата или
подмена графа откатилась; сервер давно не качал OSM; дороги собраны, но не
опубликованы с мака больше 2 дней; в реестре МВД есть радары, которых нет
в приложении (через неделю совет становится срочным) → «Обновить радары» и шаги
на маке; реестр резко уменьшился → ничего не трогать, это сбой источника.

## Выпуск по запросу

Модератор нажимает «Выпустить сейчас» в панели, и дороги собираются не в воскресенье, а сразу.
VPS на Pi по-прежнему не ходит: запрос лежит файлом, Pi сам его опрашивает через шлюз.

1. Панель зовёт `request_roads(by)`: пишет `/opt/radarmap/pi/want-roads.json`
   (`{"at": ISO8601 с зоной, "by": логин}`, атомарно). Пока прежний запрос не выполнен,
   повторный возвращает его же; запрос, который отверг приёмщик, заменяется новым.
2. Pi раз в 10 мин (`radarmap-pi-poll.timer`, `Persistent=false`) зовёт `want-roads`
   (команда шлюза без аргументов → `{"want": true, "at": …}`). Если запрос есть, а
   `radarmap-pi-roads.service` не active/activating, запускает его `systemctl start --no-block`.
   Перегрев и занятость решает сама сборка (замок, термопредохранитель). Если прежняя сборка
   старше запроса, она пересобирается, даже когда выгрузка и правки те же.
3. Забор правок (`get-edits`) при висящем запросе фиксирует `picked_at` в `status.json`.
4. Когда `accept roads` принял кандидата, собранного после запроса **и** из правок, взятых после
   него, `want-roads.json` удаляется, в Telegram уходит «Карта собрана с правками панели (N правок)
   и ждёт подписи: bash server/publish_roads.sh --auto». Сборка, начатая до запроса, запрос не снимает:
   будет ещё одна. Отвергнутый кандидат оставляет запрос и ставит этап `rejected` с причиной.

Панель импортирует функции напрямую (код на VPS лежит в `/opt/radarmap/pi/code/server/pi`):

```python
sys.path.insert(0, "/opt/radarmap/pi/code/server/pi")
import pi_vps
pi_vps.request_roads(by, now=None, path=None)   # -> {"at", "by"}
pi_vps.roads_progress(now=None)                 # -> dict этапа
```

`roads_progress()` отдаёт `{"stage": idle|requested|building|received|accepted|rejected,
"requested_at", "by", "started_at", "received_at", "accepted_at", "error", "eta_minutes"}`;
оценка по длительности прошлой сборки (`status.json` → `roads.minutes`), без истории 240.
Этап `accepted` показывается 3 суток. Процесс панели должен иметь право писать в `/opt/radarmap/pi`
и читать `status.json`; пути берутся из `RADARMAP_BASE`.

Код на VPS обновляется выкладкой из раздела «VPS» (tar в `pi/code/server`): `pi_vps.py`,
`pi_build.py` и шлюз `radarmap-pi-gate` уже входят в список. Pi код берёт сам при каждой сборке
(`get-code`), а `radarmap-pi-build poll` использует уже скачанный.

На Pi (после выкладки VPS, иначе шлюз ответит `denied`):

```bash
scp server/pi/radarmap-pi-build server/pi/systemd/radarmap-pi-poll.* malinka-vpn:/tmp/
ssh malinka-vpn 'sudo install -m 755 /tmp/radarmap-pi-build /usr/local/sbin/ &&
  sudo install -m 644 /tmp/radarmap-pi-poll.service /tmp/radarmap-pi-poll.timer /etc/systemd/system/ &&
  sudo systemctl daemon-reload && sudo systemctl enable --now radarmap-pi-poll.timer'
```

Отключить: `sudo systemctl disable --now radarmap-pi-poll.timer`.

## Где смотреть

- Pi: `journalctl -u radarmap-pi-roads -u radarmap-pi-osrm`,
  `sudo /usr/local/sbin/radarmap-pi-build status` (состояние Pi и VPS),
  журналы сборок — `/srv/radarmap/{roads,osrm}/logs/`,
  отчёт аудита графа — `/srv/radarmap/osrm/refresh/<дата>/audit.md`.
- VPS: `/var/log/radarmap-pi.log`, `/opt/radarmap/pi/status.json`.

## Откат

- Pi: `sudo systemctl disable --now radarmap-pi-roads.timer radarmap-pi-osrm.timer radarmap-pi-nightly.timer`.
- VPS: убрать три строки крона и вернуть шлюз:
  `cp /usr/local/bin/radarmap-pi-gate.prev /usr/local/bin/radarmap-pi-gate`.
  Ночной бэкап баз на Pi (`db-snapshot`) от этого не зависит.
- Кандидат, принятый с Pi, ничего не публикует сам: дороги публикует мак,
  граф подменяет владелец.

## Тесты

`python3 server/pi/test_pi.py` проверяет без сети и Docker: белый список шлюза,
ящик, приём и отказ дорог и графа, срок, сквозной прогон «Pi собрал → VPS
принял» на временных корнях.
