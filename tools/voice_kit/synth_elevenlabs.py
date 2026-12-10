#!/usr/bin/env python3
"""Озвучка сценария голосом ElevenLabs вместо диктора.

    export ELEVENLABS_API_KEY=…        # в своём терминале, в файлы не писать
    python3 -I synth_elevenlabs.py --voice "Laylo" --out wav_laylo/ --estimate
    python3 -I synth_elevenlabs.py --voice "Laylo" --out wav_laylo/ --core --model eleven_v4 --stability 0.7
    python3 -I synth_elevenlabs.py --voice "Laylo" --out wav_laylo/ --only kind.camera,dist.300
    python3 -I synth_elevenlabs.py --voice "Laylo" --out wav_laylo/ --budget 3000

Голос берётся из «My Voices» аккаунта по началу имени («Laylo», «Farruh»):
добавьте его туда из библиотеки. Узбекский знают только модели v3 и v4.

Кредиты списываются по символам текста, поэтому по умолчанию каждый отрывок
читается один раз и как есть: «конец»/«отдельно» — с точкой, начало и
середина — без точки (ровнее). `--carrier` читает начало/середину внутри
фразы-носителя (как synth_navoiy.py) и режет по паузе — интонация ровнее, но
символов больше на ~20 %. `--estimate` печатает, сколько символов уйдёт, и
ничего не отправляет; `--budget` останавливает прогон до превышения.

Выход — WAV по требованиям README (как у synth_navoiy.py) и synth_log.csv.
Готовые id.wav не перезаписываются: перезапуск продолжает с места, а
переозвучить отрывок — удалить его файл и запустить с `--only`.
"""

import argparse
import csv
import json
import os
import sys
import time
import urllib.error
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
if HERE not in sys.path:  # запуск с -I: каталога скрипта в sys.path нет
    sys.path.insert(0, HERE)

import kit_audio      # noqa: E402
import synth_navoiy   # noqa: E402
import validate       # noqa: E402

API = "https://api.elevenlabs.io/v1"
PCM_RATE = 24000
KEY_ENV = "ELEVENLABS_API_KEY"


# --- Текст и счёт символов ----------------------------------------------------

def model_text(row, use_carrier):
    """(способ, текст для модели)."""
    if synth_navoiy.is_non_final(row["position"]):
        if use_carrier:
            return "carrier", synth_navoiy.carrier(row["text"], row["example"])
        return "flat", synth_navoiy.standalone(row["text"], final=False)
    return "final", synth_navoiy.standalone(row["text"], final=True)


def estimate(rows, use_carrier):
    return sum(len(model_text(r, use_carrier)[1]) for r in rows)


# --- API ---------------------------------------------------------------------

def match_voice(voices, name):
    """voice_id по началу имени без учёта регистра; ровно одно совпадение."""
    wanted = name.strip().lower()
    found = [v for v in voices if v.get("name", "").lower().startswith(wanted)]
    if len(found) != 1:
        names = ", ".join(v.get("name", "") for v in found) or "нет"
        raise SystemExit("голос «%s»: совпадений %d (%s) — уточните имя или добавьте голос в My Voices"
                         % (name, len(found), names))
    return found[0]["voice_id"], found[0]["name"]


def request_body(text, model, stability, similarity):
    return {
        "text": text,
        "model_id": model,
        "voice_settings": {"stability": stability, "similarity_boost": similarity},
    }


def decode_pcm16(data):
    """Сырой PCM s16le моно → float [-1, 1]."""
    return kit_audio.decode_pcm(data, 2, 1)


def _call(method, path, key, body=None, query=""):
    url = API + path + (("?" + query) if query else "")
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("xi-api-key", key)
    if data is not None:
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=120) as resp:
            return resp.read()
    except urllib.error.HTTPError as error:
        detail = error.read().decode("utf-8", "replace")[:300]
        raise SystemExit("ElevenLabs %s %s: %d %s" % (method, path, error.code, detail))


def synth(key, voice_id, text, model, stability, similarity):
    raw = _call("POST", "/text-to-speech/%s" % voice_id, key,
                request_body(text, model, stability, similarity),
                "output_format=pcm_%d" % PCM_RATE)
    return synth_navoiy.resample_linear(decode_pcm16(raw), PCM_RATE, validate.RATE)


def render(key, voice_id, row, args):
    method, text = model_text(row, args.carrier)
    audio = synth(key, voice_id, text, args.model, args.stability, args.similarity)
    spent = len(text)
    if method == "carrier":
        cut = synth_navoiy.cut_point(audio, validate.RATE, synth_navoiy.syllables(row["text"]),
                                     synth_navoiy.syllables(text))
        if cut is None:
            # Пауза не нашлась — отдельно, без точки; это ещё символы отрывка.
            method, text = "flat", synth_navoiy.standalone(row["text"], final=False)
            audio = synth(key, voice_id, text, args.model, args.stability, args.similarity)
            spent += len(text)
        else:
            audio = audio[:int(cut * validate.RATE)]
    audio = kit_audio.trim(audio, validate.RATE, 0.015, validate.SILENCE_DB)
    seconds = len(audio) / float(validate.RATE)
    entry = {"id": row["id"], "method": method, "model_text": text, "chars": spent,
             "seconds": "%.3f" % seconds,
             "score": "%.3f" % synth_navoiy.take_score(audio, row["text"])}
    return audio, entry


def main(argv=None):
    parser = argparse.ArgumentParser(description="Озвучка сценария голосом ElevenLabs")
    parser.add_argument("--voice", required=True, help="начало имени голоса в My Voices")
    parser.add_argument("--out", required=True, help="папка WAV (id.wav)")
    parser.add_argument("--script", default=os.path.join(HERE, "script_uz.csv"))
    parser.add_argument("--model", default="eleven_v3", help="eleven_v3 или eleven_v4 — узбекский только у них")
    parser.add_argument("--stability", type=float, default=0.5, help="у v3 допустимы 0, 0.5, 1")
    parser.add_argument("--similarity", type=float, default=0.75)
    parser.add_argument("--only", default="", help="через запятую: только эти id")
    parser.add_argument("--core", action="store_true", help="только ядро (core_uz.txt)")
    parser.add_argument("--core-list", default=os.path.join(HERE, "core_uz.txt"))
    parser.add_argument("--carrier", action="store_true", help="начало/середину читать внутри фразы (+~20 %% символов)")
    parser.add_argument("--budget", type=int, default=0, help="не тратить больше стольких символов")
    parser.add_argument("--estimate", action="store_true", help="только посчитать символы")
    args = parser.parse_args(argv)

    rows = validate.read_script(args.script)
    if args.only:
        wanted = set(args.only.split(","))
        rows = [r for r in rows if r["id"] in wanted]
    if args.core:
        core = validate.read_core(args.core_list)
        rows = [r for r in rows if r["id"] in core]
    os.makedirs(args.out, exist_ok=True)
    todo = [r for r in rows if not os.path.exists(os.path.join(args.out, r["id"] + ".wav"))]
    need = estimate(todo, args.carrier)
    print("отрывков: %d, уже готово: %d, символов к отправке: ~%d" % (len(rows), len(rows) - len(todo), need))
    if args.estimate or not todo:
        return 0
    if args.budget and need > args.budget:
        print("больше бюджета %d — прогон остановится на нём" % args.budget)

    key = os.environ.get(KEY_ENV, "").strip()
    if not key:
        raise SystemExit("нет %s в окружении: export %s=… в своём терминале" % (KEY_ENV, KEY_ENV))
    voices = json.loads(_call("GET", "/voices", key).decode("utf-8")).get("voices", [])
    voice_id, voice_name = match_voice(voices, args.voice)
    print("голос: %s, модель: %s" % (voice_name, args.model), flush=True)

    log_path = os.path.join(args.out, "synth_log.csv")
    fields = ["id", "method", "model_text", "chars", "seconds", "score"]
    entries = []
    if os.path.exists(log_path):
        with open(log_path, encoding="utf-8") as f:
            entries = list(csv.DictReader(f))
    spent = 0
    for index, row in enumerate(todo, 1):
        cost = len(model_text(row, args.carrier)[1])
        if args.budget and spent + cost > args.budget:
            print("бюджет %d символов исчерпан, осталось отрывков: %d" % (args.budget, len(todo) - index + 1))
            break
        t0 = time.time()
        audio, entry = render(key, voice_id, row, args)
        kit_audio.write_wav(os.path.join(args.out, row["id"] + ".wav"),
                            synth_navoiy.to_studio_spec(audio, validate.RATE), validate.RATE)
        spent += entry["chars"]
        entries = [e for e in entries if e["id"] != row["id"]] + [entry]
        with open(log_path, "w", encoding="utf-8", newline="") as f:
            writer = csv.DictWriter(f, fieldnames=fields)
            writer.writeheader()
            writer.writerows(entries)
        print("[%d/%d] %-24s %-7s %5s с  символов %d (всего %d)  %.1f с"
              % (index, len(todo), row["id"], entry["method"], entry["seconds"], entry["chars"], spent,
                 time.time() - t0), flush=True)
    print("потрачено символов: %d → %s; дальше: python3 validate.py %s" % (spent, args.out, args.out))
    return 0


if __name__ == "__main__":
    sys.exit(main())
