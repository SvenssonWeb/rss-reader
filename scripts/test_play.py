import unittest
from unittest.mock import patch

import play
import release_notes


class PublishTest(unittest.TestCase):
    def test_registered_package(self):
        self.assertEqual(play.EDITS, "/androidpublisher/v3/applications/se.kriko.rssreader/edits")
        gradle = play.Path(__file__).resolve().parents[1] / "app/build.gradle.kts"
        self.assertIn('applicationId = "se.kriko.rssreader"', gradle.read_text(encoding="utf-8"))

    @patch("play.Path.read_bytes", return_value=b"bundle")
    @patch("play.request")
    def test_internal_only(self, send, read):
        track = {"track": "internal", "releases": [
            {"status": "completed", "versionCodes": ["123"], "name": "build",
             "releaseNotes": [{"language": "en-US", "text": "Changes"}]}]}
        send.side_effect = [{"id": "42"}, {}, {"versionCode": 123}, {}, track, {}]
        with patch("builtins.print"), patch("release_notes.generate", return_value=("build", "Changes")):
            play.publish("test.aab", 123)
        self.assertEqual([c[0][0] for c in send.call_args_list], ["POST", "GET", "POST", "PUT", "GET", "POST"])
        self.assertEqual(send.call_args_list[3][0][1:], (play.EDITS + "/42/tracks/internal", track))
        self.assertEqual(send.call_args_list[-1][0][1], play.EDITS + "/42:commit")

    @patch("play.Path.read_bytes", return_value=b"bundle")
    @patch("play.request")
    def test_wrong_version_discards_edit(self, send, read):
        send.side_effect = [{"id": "42"}, {}, {"versionCode": 124}, {}]
        with self.assertRaises(ValueError):
            play.publish("test.aab", 123)
        send.assert_called_with("DELETE", play.EDITS + "/42")

    @patch("play.Path.read_bytes", return_value=b"bundle")
    @patch("play.request")
    def test_missing_notes_discards_edit(self, send, read):
        send.side_effect = [{"id": "42"}, {}, {"versionCode": 123}, {}, {}, {}]
        with self.assertRaises(RuntimeError):
            play.publish("test.aab", 123)
        send.assert_called_with("DELETE", play.EDITS + "/42")

    @patch("release_notes.pulls")
    @patch("release_notes.git")
    def test_since_published_build(self, git, pulls):
        git.side_effect = ["a"*40, "", "abc\ndef\nghi"]
        pr = {"number": 24, "title": "reader: change\nfonts", "merged_at": "today",
              "base": {"ref": "main", "repo": {"id": 1503614797}}}
        pulls.side_effect = [[pr, dict(pr, number=25, merged_at=None)], [pr], []]
        name, notes = release_notes.generate(
            {"releases": [{"status": "completed", "versionCodes": ["20"]}]}, 24)
        self.assertEqual(notes, "• Change fonts (#24)")
        self.assertEqual(name, "Internal 24 @ " + "a"*16)
        git.assert_called_with("rev-list", "--first-parent", release_notes.LEGACY[20] + ".." + "a"*40)

    @patch("release_notes.git")
    def test_followup_without_pr(self, git):
        git.side_effect = ["b"*40, "", ""]
        release = {"status": "completed", "name": "Internal 24 @ " + "a"*16, "versionCodes": ["24"]}
        _, notes = release_notes.generate({"releases": [release]}, 26)
        self.assertIn("No new merged", notes)
        git.assert_called_with("rev-list", "--first-parent", "a"*16 + ".." + "b"*40)

    def test_play_limit(self):
        notes = release_notes.format_notes([(1, "😀"*300), (2, "more")], 26)
        self.assertLessEqual(len(notes.encode("utf-16-le")), 1000)
        self.assertTrue(notes.endswith("GitHub."))

    def test_invalid_code_stops_before_upload(self):
        with self.assertRaises(ValueError):
            play.publish("test.aab", 2100000001)


if __name__ == "__main__":
    unittest.main()
