"""Upload one signed RSS Reader bundle to Play internal testing."""
import json
import os
from pathlib import Path
import sys
import release_notes
from urllib.error import HTTPError
from urllib.request import Request, urlopen

HOST = "https://androidpublisher.googleapis.com"
EDITS = "/androidpublisher/v3/applications/se.kriko.rssreader/edits"
COMMIT_QUERY = "?changesInReviewBehavior=ERROR_IF_IN_REVIEW"


class ActiveReviewError(RuntimeError):
    """Play declined an edit to preserve a review already in progress."""


def active_review(error):
    if error.code != 400:
        return False
    try:
        payload = json.loads(error.read())
    except (ValueError, OSError):
        return False
    if not isinstance(payload, dict) or not isinstance(payload.get("error"), dict):
        return False
    details = payload["error"].get("details")
    return isinstance(details, list) and any(
        isinstance(detail, dict)
        and detail.get("@type") == "type.googleapis.com/google.rpc.ErrorInfo"
        and detail.get("reason") == "CHANGES_ALREADY_IN_REVIEW"
        for detail in details
    )


def request(method, path, body=None, media=False):
    data = body if media or body is None else json.dumps(body).encode()
    headers = {"Authorization": "Bearer " + os.environ["PLAY_TOKEN"],
               "Content-Type": "application/octet-stream" if media else "application/json"}
    req = Request(HOST + path, data=data, headers=headers, method=method)
    try:
        with urlopen(req, timeout=180) as response:
            return json.loads(response.read() or b"{}")
    except HTTPError as error:
        if method == "POST" and path.endswith(":commit" + COMMIT_QUERY) and active_review(error):
            raise ActiveReviewError(
                "Play upload blocked by an active review. Wait for it to finish, "
                "then run the internal deployment again."
            ) from None
        raise RuntimeError(f"Play {method} {path}: HTTP {error.code}. "
                           "Check app access, version and release status in Play Console.") from None


def publish(bundle, code):
    if not 2 <= code <= 2100000000:
        raise ValueError("Invalid version code")
    data = Path(bundle).read_bytes()
    edit = EDITS + "/" + request("POST", EDITS, {})["id"]
    try:
        track = request("GET", edit + "/tracks/internal")
        name, notes = release_notes.generate(track, code)
        result = request("POST", "/upload" + edit + "/bundles?uploadType=media", data, True)
        if int(result["versionCode"]) != code:
            raise ValueError("Uploaded version differs from build")
        release = {"status": "completed", "versionCodes": [str(code)], "name": name,
                   "releaseNotes": [{"language": "en-US", "text": notes}]}
        request("PUT", edit + "/tracks/internal", {"track": "internal", "releases": [release]})
        saved = request("GET", edit + "/tracks/internal")
        if not any(r.get("name") == name and str(code) in r.get("versionCodes", [])
                   and release["releaseNotes"][0] in r.get("releaseNotes", [])
                   for r in saved.get("releases", [])):
            raise RuntimeError("Play did not retain the expected release notes")
        request("POST", edit + ":commit" + COMMIT_QUERY)
    except Exception:
        try:
            request("DELETE", edit)
        except Exception:
            print("Check the edit status in Play Console before retrying.", file=sys.stderr)
        raise
    print(f"Committed internal version {code} with verified en-US notes ({len(notes)} characters)")


if __name__ == "__main__":
    try:
        publish(sys.argv[1], int(sys.argv[2]))
    except ActiveReviewError as error:
        raise SystemExit(str(error)) from None
