"""Sign a release bundle with a single-password PKCS12 upload key."""
import base64
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile


def sign(source, target):
    encoded = os.environ.pop("UPLOAD_STORE")
    if not encoded or not os.environ.get("UPLOAD_PASSWORD"):
        raise SystemExit("Configure both play-internal signing secrets.")
    with tempfile.TemporaryDirectory() as folder:
        store = Path(folder) / "upload.p12"
        store.write_bytes(base64.b64decode(encoded, validate=True))
        subprocess.run(["jarsigner", "-keystore", str(store), "-storetype", "PKCS12",
                        "-storepass:env", "UPLOAD_PASSWORD", "-signedjar", target,
                        source, os.getenv("UPLOAD_ALIAS", "upload")], check=True)
    os.environ.pop("UPLOAD_PASSWORD")
    with zipfile.ZipFile(target) as bundle:
        if not any(n.startswith("META-INF/") and n.endswith((".RSA", ".EC", ".DSA"))
                   for n in bundle.namelist()):
            raise SystemExit("Missing bundle signature")
    subprocess.run(["jarsigner", "-verify", target], check=True)


if __name__ == "__main__":
    sign(*sys.argv[1:])
