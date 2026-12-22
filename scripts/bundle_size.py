"""Report compressed AAB entries and verify the release mapping when supplied."""
import argparse
from collections import Counter
from hashlib import file_digest
from pathlib import Path
from zipfile import ZipFile

MAPPING = "BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map"


def category(name):
    if name == MAPPING:
        return "R8 mapping"
    if name.startswith("BUNDLE-METADATA/"):
        return "Other build metadata"
    if name.startswith("base/dex/"):
        return "DEX code"
    if name.startswith("base/lib/"):
        return "Native libraries"
    if name.startswith("base/res/") and Path(name).name.startswith("ic_launcher"):
        return "Launcher icons"
    if name.startswith("base/res/") or name == "base/resources.pb":
        return "Other Android resources"
    return "Manifest and other files"


def report(bundle, mapping=None):
    total = bundle.stat().st_size
    sizes = Counter()
    with ZipFile(bundle) as archive:
        if mapping is not None:
            if not mapping.stat().st_size or MAPPING not in archive.namelist():
                raise SystemExit("Missing or empty R8 mapping")
            with archive.open(MAPPING) as embedded, mapping.open("rb") as generated:
                if file_digest(embedded, "sha256").digest() != file_digest(generated, "sha256").digest():
                    raise SystemExit("Embedded R8 mapping differs from mapping.txt")
        for entry in archive.infolist():
            sizes[category(entry.filename)] += entry.compress_size
    sizes["ZIP overhead"] = total - sum(sizes.values())

    print("## Unsigned release bundle\n")
    print("| Component | Compressed bytes | Share |")
    print("| --- | ---: | ---: |")
    for label, size in sizes.most_common():
        print(f"| {label} | {size:,} | {size / total:.2%} |")
    print(f"| **Total** | **{total:,}** | **100%** |\n")
    print("Bundle size includes build metadata. Google Play downloads vary by device.")
    if mapping is not None:
        print("Verified the embedded R8 mapping against mapping.txt.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("--mapping", type=Path)
    args = parser.parse_args()
    report(args.bundle, args.mapping)
