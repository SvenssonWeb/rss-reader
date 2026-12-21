"""Generate plain-text internal Play notes from the published commit to HEAD."""
import json
import os
import re
import subprocess
from urllib.request import Request, urlopen

# The last release before commit IDs were recorded in Play release names.
LEGACY = {20: "13f8d832b836e9f899e1cdc3471d14277ce2385a"}


def git(*args):
    return subprocess.check_output(["git", *args], encoding="utf-8").strip()


def pulls(sha):
    # Only request public PR metadata. Never send the Play token to GitHub.
    req = Request(f"https://api.github.com/repos/SvenssonWeb/rss-reader/commits/{sha}/pulls?per_page=100",
                  headers={"Authorization": "Bearer " + os.environ["GH_TOKEN"]})
    with urlopen(req, timeout=20) as response:
        return json.load(response)


def format_notes(titles, code):
    if not titles:
        return f"Internal build {code}. No new merged pull requests."
    lines = []
    for number, title in titles:
        title = " ".join(title.split())
        title = re.sub(r"^[A-Za-z0-9_-]+(?:\([^)]*\))?!?:\s+", "", title)
        title = title[:1].upper() + title[1:]
        lines.append(f"• {title} (#{number})")
    text = "\n".join(lines)
    # Stay within 500 even for characters represented by UTF-16 surrogate pairs.
    if len(text.encode("utf-16-le")) <= 1000:
        return text
    suffix = "…\nMore changes on GitHub."
    prefix = text.encode("utf-16-le")[:1000 - len(suffix.encode("utf-16-le"))]
    return prefix.decode("utf-16-le", errors="ignore").rstrip() + suffix


def generate(track, code):
    head = git("rev-parse", "HEAD")
    name = f"Internal {code} @ {head[:16]}"
    releases = track.get("releases", [])
    if not releases:
        return name, f"First internal build {code}."
    if len(releases) != 1 or releases[0].get("status") != "completed":
        raise ValueError("Check the existing internal draft or rollout before publishing")
    release = releases[0]
    previous = max(map(int, release["versionCodes"]))
    if code <= previous:
        raise ValueError("New version must exceed the published version")
    match = re.fullmatch(rf"Internal {previous} @ ([a-f0-9]{{16}})", release.get("name", ""))
    base = match[1] if match else LEGACY.get(previous)
    if not base:
        raise ValueError("Unknown Play release. Record its verified commit in LEGACY first.")
    git("merge-base", "--is-ancestor", base, head)
    titles = {}
    for sha in git("rev-list", "--first-parent", f"{base}..{head}").splitlines():
        for pr in pulls(sha):
            if (pr.get("merged_at") and pr["base"]["ref"] == "main"
                    and pr["base"]["repo"]["id"] == 1503614797):
                titles[pr["number"]] = pr["title"]
    return name, format_notes(titles.items(), code)
