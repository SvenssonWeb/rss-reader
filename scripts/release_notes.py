"""Generate plain-text internal Play notes from the published commit to HEAD."""
import json
import os
import re
import subprocess
from urllib.request import Request, urlopen

# The last release before commit IDs were recorded in Play release names.
LEGACY = {20: "ddae16cf42ced1c958919d54d652a756f5c5dfa8"}

# Version 60 was published before the metadata-only history rewrite.
# Accept only its exact recorded Play marker, then validate normal ancestry.
REWRITTEN_BASELINES = {
    (60, "d08f2327df62e3b1"): "8f75d05091bb154780746942899f6f328ccbc03e",
}

# GitHub merged PR associations still use the original revisions. This is
# relevant only if generating notes from an older supported baseline (e.g. 20).
# Future commits are looked up directly, as before.
HISTORICAL_PR_REVISIONS = {
    "8f75d05091bb154780746942899f6f328ccbc03e": "d08f2327df62e3b1aa1fb107c6a8a8c38492808e",
    "5747e844d6f8db8bddfe099a14e87476444d95a6": "40eafe0426e84e0bf8cfed88e1f9267dfb64ba4a",
    "b7f7336e4b64f5d18eb608c30f4292d5726f7936": "7f7f0bf7afb3da877fb8c4a63a22007c5abcf6c1",
    "61901f7974c425e9b2a5fec12038dac2b274eec1": "4053b6da1183bd2dc6951cbea44bd4c6d076e1ec",
    "c9c2d5a7c91dcc1e5ff562a13474d87218db8d38": "69a00db70ab92a72ade8fe0a046c42f36f71e611",
    "8e89963339c3ff8c7d493d201716d157ef549a0f": "8c5ea6f8675b5a90805cf19ac184576e2060cb59",
    "ffeb52e7aff9e0edd8ad9c689db3d6f724626f63": "5725f02a2b41fc762c75aa34c5aa821ad8d1b097",
    "d80e38709488ff4833bf35731026d0b0e2435280": "d45174630010e7fd17a0f86908f1e62d15756a89",
    "c170a8ad7ae9cbcbdd1983e6f3222d91a67f59cd": "13d227db902f02675b48a05326961f05cf70583d",
    "a5887f94422b3564e4881bf9e9c1904b8629fdeb": "9f6a5d7857d4fb05ebc5b186dbcf8e2580ea0fbc",
    "4a2daf0aa8188dee5a5af6b65e0bd96457e7eb51": "b4d92204e037de8872bf5b54926625efde8ec924",
    "5c782edd084a00f14b18316ec65dcf2415c11304": "f5759df168cb90e5142c1a1c14711a40535cc9ea",
    "7b2d864e430d42adcc8695725bed720a091927e0": "aeae4abd91333a1d3766e0c97c27032a8e1d6459",
    "ee0a30a2861fa02cdfd9c580fb119e13510d7c00": "9614621e1368b7020de943e2abeeddb955a656e5",
    "7b6cdcd321f6d2b7dbd5ea3f8c5cb34b5f1b2f62": "7841e748b720c41a2a7ed886d9b2ae2e37ec7ea7",
    "434fd486d44c74304e66b3c04d4cacd64010f30e": "c349df3d9b4ed0c52ffff77ef66defba8ba0d4b9",
    "ad71ef24093783f1277eb434a17178522dab8106": "9bc05016ef56bc67b48583d722e34715be05d448",
    "3aca1ec65eae286e3540c7cdac4f3f0c92bf0e8f": "13b9d961dde5e9b60e2f4319cd80f2e95e2fe455",
    "0c33abf307747a8df62e736baf8baba87d468e21": "00a4db8608d1e9c53b54f3cd4dec86d2d9b6d92c",
    "17a1c76d31f323ca21ed2ea9d9dbfefbe551875e": "7ad3ecf94cc4eae96df06658e634bd384cb76023",
    "dec79cc883ace60579ff0e2639b732d7be57119f": "19aefa83fc520f846bd7b20bd7dcf67d3b03a1bd",
    "5959dc489628949588f07d3d655de72b10b4d851": "f3a5b972661cad5d485edeab8c18142c2913e41d",
}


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
    base = REWRITTEN_BASELINES.get((previous, match[1]), match[1]) if match else LEGACY.get(previous)
    if not base:
        raise ValueError("Unknown Play release. Record its verified commit in LEGACY first.")
    git("merge-base", "--is-ancestor", base, head)
    titles = {}
    for sha in git("rev-list", "--first-parent", f"{base}..{head}").splitlines():
        for pr in pulls(HISTORICAL_PR_REVISIONS.get(sha, sha)):
            if (pr.get("merged_at") and pr["base"]["ref"] == "main"
                    and pr["base"]["repo"]["id"] == 1503614797):
                titles[pr["number"]] = pr["title"]
    return name, format_notes(titles.items(), code)
