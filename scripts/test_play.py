import unittest
from unittest.mock import patch

import play


class PublishTest(unittest.TestCase):
    def test_registered_package(self):
        self.assertEqual(play.EDITS, "/androidpublisher/v3/applications/se.kriko.rssreader/edits")
        gradle = play.Path(__file__).resolve().parents[1] / "app/build.gradle.kts"
        self.assertIn('applicationId = "se.kriko.rssreader"', gradle.read_text(encoding="utf-8"))

    @patch("play.Path.read_bytes", return_value=b"bundle")
    @patch("play.request")
    def test_internal_only(self, send, read):
        send.side_effect = [{"id": "42"}, {"versionCode": 123}, {}, {}]
        with patch("builtins.print"):
            play.publish("test.aab", 123)
        self.assertEqual([c[0][0] for c in send.call_args_list], ["POST", "POST", "PUT", "POST"])
        self.assertEqual(send.call_args_list[2][0][1:], (
            play.EDITS + "/42/tracks/internal",
            {"track": "internal", "releases": [{"status": "completed", "versionCodes": ["123"]}]}))
        self.assertEqual(send.call_args_list[-1][0][1], play.EDITS + "/42:commit")

    @patch("play.Path.read_bytes", return_value=b"bundle")
    @patch("play.request")
    def test_wrong_version_discards_edit(self, send, read):
        send.side_effect = [{"id": "42"}, {"versionCode": 124}, {}]
        with self.assertRaises(ValueError):
            play.publish("test.aab", 123)
        send.assert_called_with("DELETE", play.EDITS + "/42")

    def test_invalid_code_stops_before_upload(self):
        with self.assertRaises(ValueError):
            play.publish("test.aab", 2100000001)


if __name__ == "__main__":
    unittest.main()
