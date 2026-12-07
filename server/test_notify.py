import unittest
from unittest import mock

import notify


class SendNowTest(unittest.TestCase):
    def test_waits_for_delivery_instead_of_a_daemon_thread(self):
        with mock.patch.object(notify, "_config", return_value={"tg_token": "t", "tg_chat": "1"}), \
                mock.patch.object(notify, "_allowed", return_value=True), \
                mock.patch.object(notify, "_post", return_value=True) as post, \
                mock.patch("threading.Thread") as thread:
            self.assertEqual(notify.send_now("тревога"), (True, None))
        post.assert_called_once_with("t", "1", "тревога")
        thread.assert_not_called()

    def test_missing_chat_is_reported_not_silent(self):
        with mock.patch.object(notify, "_config", return_value={"tg_token": "t"}):
            delivered, why = notify.send_now("тревога")
        self.assertFalse(delivered)
        self.assertIn("tg_chat", why)

    def test_telegram_refusal_names_the_reason(self):
        error = notify.urllib.error.HTTPError("u", 400, "Bad Request", {}, None)
        error.read = lambda: b'{"description":"Bad Request: chat not found"}'
        with mock.patch.object(notify, "_config", return_value={"tg_token": "t", "tg_chat": "1"}), \
                mock.patch.object(notify, "_allowed", return_value=True), \
                mock.patch.object(notify, "_post", side_effect=error):
            delivered, why = notify.send_now("тревога")
        self.assertFalse(delivered)
        self.assertIn("chat not found", why)


if __name__ == "__main__":
    unittest.main()
