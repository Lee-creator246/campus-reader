"""Package the software landing page and its existing Android download."""
import argparse
import hashlib
import html
import json
from pathlib import Path
import re
import shutil
from zipfile import ZipFile, ZIP_DEFLATED

WEBSITE = Path(__file__).resolve().parent
REPO = WEBSITE.parent
WORKSPACE = REPO.parent
LIMIT = 25 * 1024 * 1024


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--apk", type=Path,
        default=WORKSPACE / "hosting/byr-info/dist/downloads/beiyouren.apk",
    )
    parser.add_argument(
        "--release", type=Path,
        default=WORKSPACE / "hosting/byr-info/dist/release.json",
    )
    args = parser.parse_args()
    apk = args.apk.resolve(strict=True)
    release = json.loads(args.release.read_text(encoding="utf-8"))
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    if apk.stat().st_size > LIMIT:
        parser.error("APK exceeds the Pages 25 MiB file limit")
    if release["sha256"] != digest or release["sizeBytes"] != apk.stat().st_size:
        parser.error("Release metadata does not match the APK")
    if release["assetUrl"] != "/downloads/beiyouren.apk" or release["downloadUrl"] != "/download":
        parser.error("Release metadata must use the configured download routes")
    with ZipFile(apk) as archive:
        if "AndroidManifest.xml" not in archive.namelist() or archive.testzip():
            parser.error("Invalid APK archive")

    output = REPO / "dist/website"
    downloads = output / "downloads"
    downloads.mkdir(parents=True, exist_ok=True)
    page = (WEBSITE / "index.html").read_text(encoding="utf-8")
    values = {
        "ANDROID_VERSION_SHORT": release["versionName"].removesuffix("-campus"),
        "ANDROID_RELEASE": release["versionName"],
        "ANDROID_SIZE": f"{release['sizeBytes'] / 1024 / 1024:.2f}",
    }
    for key, value in values.items():
        page = page.replace("{{" + key + "}}", html.escape(value))
    if re.search(r"\{\{ANDROID_", page):
        parser.error("Unresolved Android release placeholders")
    (output / "index.html").write_text(page, encoding="utf-8")
    for name in ("_headers", "_redirects", "404.html"):
        shutil.copyfile(WEBSITE / name, output / name)
    shutil.copyfile(apk, downloads / "beiyouren.apk")
    (downloads / "beiyouren.apk.sha256").write_text(
        f"{digest}  beiyouren.apk\n", encoding="utf-8"
    )
    (output / "release.json").write_text(
        json.dumps(release, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )

    # Select only the page and the public download assets for this deployment.
    names = [
        "index.html", "404.html", "_headers", "_redirects", "release.json",
        "downloads/beiyouren.apk", "downloads/beiyouren.apk.sha256",
    ]
    artifact = WORKSPACE / "artifacts/byr-info-cloudflare.zip"
    artifact.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(artifact, "w", ZIP_DEFLATED) as archive:
        for name in names:
            if (output / name).stat().st_size > LIMIT:
                parser.error(f"Asset exceeds 25 MiB: {name}")
            archive.write(output / name, name)
    with ZipFile(artifact) as archive:
        if archive.testzip() or hashlib.sha256(archive.read("downloads/beiyouren.apk")).hexdigest() != digest:
            raise RuntimeError("Packaged APK verification failed")
    print(json.dumps({"output": str(output), "archive": str(artifact),
                      "version": release["versionName"], "sha256": digest}, indent=2))


if __name__ == "__main__":
    main()
