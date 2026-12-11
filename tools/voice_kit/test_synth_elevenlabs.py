"""Тесты чистой части synth_elevenlabs.py — без сети и без ключа."""

import struct
import unittest

import synth_elevenlabs as e


def row(text, position, example=""):
    return {"id": "x", "text": text, "position": position, "example": example}


class TextTests(unittest.TestCase):

    def test_final_gets_a_period_and_middle_reads_flat(self):
        self.assertEqual(e.model_text(row("oʻngga buriling", "конец"), False), ("final", "o'ngga buriling."))
        self.assertEqual(e.model_text(row("Koʻchma radar", "начало"), False), ("flat", "Ko'chma radar"))

    def test_carrier_only_on_request(self):
        method, text = e.model_text(row("Radar", "начало", "Radar, uch yuz metr"), True)
        self.assertEqual(method, "carrier")
        self.assertEqual(text, "Radar, uch yuz metr.")

    def test_estimate_counts_what_is_sent(self):
        rows = [row("Radar", "начало"), row("Rahmat!", "отдельно")]
        self.assertEqual(e.estimate(rows, False), len("Radar") + len("Rahmat!"))
        self.assertGreater(e.estimate(rows, True), e.estimate(rows, False))


class ApiTests(unittest.TestCase):

    def test_voice_is_matched_by_unique_prefix(self):
        voices = [{"name": "Laylo - Confident", "voice_id": "a"}, {"name": "Farruh - Confident", "voice_id": "b"}]
        self.assertEqual(e.match_voice(voices, "farruh"), ("b", "Farruh - Confident"))
        with self.assertRaises(SystemExit):
            e.match_voice(voices, "Dilzoda")
        with self.assertRaises(SystemExit):
            e.match_voice(voices + [{"name": "Laylo 2", "voice_id": "c"}], "Laylo")

    def test_body_has_no_key_and_carries_the_model(self):
        body = e.request_body("Radar.", "eleven_v3", 0.5, 0.75)
        self.assertEqual(body["model_id"], "eleven_v3")
        self.assertNotIn("xi-api-key", str(body))

    def test_pcm16_decodes_to_unit_floats(self):
        data = struct.pack("<3h", 0, 16384, -32768)
        samples = e.decode_pcm16(data)
        self.assertEqual(len(samples), 3)
        self.assertAlmostEqual(samples[1], 0.5, places=3)
        self.assertAlmostEqual(samples[2], -1.0, places=3)


if __name__ == "__main__":
    unittest.main()
