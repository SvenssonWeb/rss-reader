import io
import json
import unittest
from urllib.error import HTTPError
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
        self.assertEqual(send.call_args_list[-1][0][1], play.EDITS + "/42:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW")

    @patch("play.Path.read_bytes", return_value=b"bundle")
    @patch("play.request")
    def test_active_review_discards_edit_without_retrying(self, send, read):
        track = {"track": "internal", "releases": [
            {"status": "completed", "versionCodes": ["123"], "name": "build",
             "releaseNotes": [{"language": "en-US", "text": "Changes"}]}]}
        send.side_effect = [{"id": "42"}, {}, {"versionCode": 123}, {}, track,
                            play.ActiveReviewError("Active review"), {}]
        with patch("release_notes.generate", return_value=("build", "Changes")):
            with self.assertRaises(play.ActiveReviewError):
                play.publish("test.aab", 123)
        self.assertEqual([c[0][0] for c in send.call_args_list],
                         ["POST", "GET", "POST", "PUT", "GET", "POST", "DELETE"])
        self.assertEqual(send.call_args_list[-2][0][1],
                         play.EDITS + "/42:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW")
        send.assert_called_with("DELETE", play.EDITS + "/42")

    @patch.dict("play.os.environ", {"PLAY_TOKEN": "test-token"})
    @patch("play.urlopen")
    def test_commit_conflict_returns_specific_error(self, urlopen):
        path = play.EDITS + "/42:commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW"
        body = {"error": {"code": 400, "status": "FAILED_PRECONDITION", "details": [
            {"@type": "type.googleapis.com/google.rpc.ErrorInfo",
             "reason": "CHANGES_ALREADY_IN_REVIEW", "domain": "googleapis.com"}]}}
        urlopen.side_effect = HTTPError(play.HOST + path, 400, "Bad Request", {},
                                         io.BytesIO(json.dumps(body).encode()))
        with self.assertRaisesRegex(play.ActiveReviewError, "Play upload blocked by an active review"):
            play.request("POST", path)
        self.assertEqual(urlopen.call_args.args[0].full_url, play.HOST + path)

    @patch.dict("play.os.environ", {"PLAY_TOKEN": "test-token"})
    @patch("play.urlopen")
    def test_other_commit_errors_are_not_review_conflicts(self, urlopen):
        path = play.EDITS + "/42:commit" + play.COMMIT_QUERY
        for status, body in [(400, b"not json"), (400, b'{"error":{"details":[]}}'), (403, b"{}")]:
            with self.subTest(status=status, body=body):
                urlopen.side_effect = HTTPError(play.HOST + path, status, "Error", {}, io.BytesIO(body))
                with self.assertRaises(RuntimeError) as caught:
                    play.request("POST", path)
                self.assertNotIsInstance(caught.exception, play.ActiveReviewError)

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

    @patch("release_notes.pulls")
    @patch("release_notes.git")
    def test_history_rewrite_published_baseline(self, git, pulls):
        head = "b" * 40
        git.side_effect = [head, "", ""]
        release = {"status": "completed", "name": "Internal 60 @ d08f2327df62e3b1", "versionCodes": ["60"]}
        name, notes = release_notes.generate({"releases": [release]}, 61)
        baseline = "8f75d05091bb154780746942899f6f328ccbc03e"
        self.assertEqual(name, "Internal 61 @ " + head[:16])
        self.assertIn("No new merged", notes)
        git.assert_any_call("merge-base", "--is-ancestor", baseline, head)
        git.assert_called_with("rev-list", "--first-parent", baseline + ".." + head)
        pulls.assert_not_called()

    @patch("release_notes.pulls")
    @patch("release_notes.git")
    def test_history_rewrite_legacy_pr_associations(self, git, pulls):
        new = "8f75d05091bb154780746942899f6f328ccbc03e"
        git.side_effect = ["b" * 40, "", new]
        pulls.return_value = [{"number": 51, "title": "Starred and Saved",
                              "merged_at": "today",
                              "base": {"ref": "main", "repo": {"id": 1503614797}}}]
        _, notes = release_notes.generate(
            {"releases": [{"status": "completed", "versionCodes": ["20"]}]}, 61)
        self.assertEqual(notes, "• Starred and Saved (#51)")
        pulls.assert_called_once_with("d08f2327df62e3b1aa1fb107c6a8a8c38492808e")

    @patch("release_notes.git")
    def test_history_rewrite_alias_requires_matching_version(self, git):
        git.side_effect = ["b" * 40, "", ""]
        release = {"status": "completed", "name": "Internal 59 @ d08f2327df62e3b1", "versionCodes": ["59"]}
        release_notes.generate({"releases": [release]}, 61)
        git.assert_any_call("merge-base", "--is-ancestor", "d08f2327df62e3b1", "b" * 40)

    def test_play_limit(self):
        notes = release_notes.format_notes([(1, "😀"*300), (2, "more")], 26)
        self.assertLessEqual(len(notes.encode("utf-16-le")), 1000)
        self.assertTrue(notes.endswith("GitHub."))

    def test_invalid_code_stops_before_upload(self):
        with self.assertRaises(ValueError):
            play.publish("test.aab", 2100000001)


if __name__ == "__main__":
    unittest.main()
