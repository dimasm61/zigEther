#!/usr/bin/env python3
"""Generate QR codes + release-notes block for the latest zigEther release.

Queries the GitHub API for the most recent non-draft release (the releases are
prereleases, so /releases/latest returns 404), locates the *-modern.apk and
*-legacy.apk assets, writes one QR PNG per asset into build/qr/ and prints the
ready-to-paste "Download QR codes" markdown block (also saved to
build/qr/release-qr-block.md).

Usage:
    python3 scripts/make_release_qr.py                 # generate QRs + block
    python3 scripts/make_release_qr.py --upload        # + upload QRs as release assets
    python3 scripts/make_release_qr.py --patch-body    # + insert block into the release body
    python3 scripts/make_release_qr.py --upload --patch-body --repo OWNER/NAME

Repeat on every release: just run with the same flags after the release is
published; the script always targets the most recent non-draft release.

Requires: python3 with the `qrcode` package (Pillow backend):
    pip install qrcode

GitHub API/auth: set GH_TOKEN (or GITHUB_TOKEN / GITHUB_ZIGETHER_TOKEN);
unauthenticated requests are rate-limited and --upload/--patch-body require it.
"""

import argparse
import json
import os
import urllib.error
import urllib.request


def gh_request(method: str, url: str, token: str | None = None, data: bytes | None = None,
               content_type: str | None = None) -> tuple[int, bytes]:
    """One GitHub API request; returns (status, body).
    content_type sets the Content-Type header (e.g. application/octet-stream for asset uploads);
    Accept is always application/vnd.github+json — uploads.github.com rejects octet-stream Accept."""
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Accept", "application/vnd.github+json")
    if content_type:
        req.add_header("Content-Type", content_type)
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status, resp.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def gh_get_json(url: str, token: str | None) -> dict:
    status, body = gh_request("GET", url, token)
    if status != 200:
        raise SystemExit(f"error: GET {url} -> HTTP {status}: {body[:300].decode('utf-8', 'replace')}")
    return json.loads(body.decode("utf-8"))


def get_token(require: bool) -> str | None:
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN") \
        or os.environ.get("GITHUB_ZIGETHER_TOKEN")
    if require and not token:
        raise SystemExit("error: --upload/--patch-body need a token: set GH_TOKEN")
    return token


def latest_release(repo: str, token: str | None) -> dict:
    """Most recent non-draft release (works for prereleases too)."""
    for rel in gh_get_json(f"https://api.github.com/repos/{repo}/releases?per_page=10", token):
        if not rel.get("draft"):
            return rel
    raise SystemExit(f"error: no published release found in {repo}")


def pick_assets(rel: dict) -> dict:
    """Map flavor -> (asset name, download url) for the two APK flavors."""
    found = {}
    for asset in rel.get("assets", []):
        name = asset["name"]
        if name.endswith("-modern.apk"):
            found["modern"] = (name, asset["browser_download_url"])
        elif name.endswith("-legacy.apk"):
            found["legacy"] = (name, asset["browser_download_url"])
    missing = {"modern", "legacy"} - set(found)
    if missing:
        raise SystemExit(f"error: release {rel['tag_name']} has no {', '.join(sorted(missing))} asset")
    return found


def sha256_of_sums(rel: dict) -> dict:
    """Download the SHA256SUMS asset, return {filename: sha256}."""
    asset = next((a for a in rel.get("assets", []) if a["name"] == "SHA256SUMS"), None)
    if not asset:
        raise SystemExit(f"error: release {rel['tag_name']} has no SHA256SUMS asset")
    with urllib.request.urlopen(urllib.request.Request(asset["browser_download_url"]), timeout=60) as resp:
        sums = resp.read().decode("utf-8")
    return {name: digest for digest, name in (line.split(None, 1) for line in sums.splitlines() if line.strip())}


def write_qr(payload: str, path: str, box_size: int = 6) -> None:
    import qrcode  # deferred: only needed when actually generating

    qr = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, box_size=box_size, border=4)
    qr.add_data(payload)
    qr.make(fit=True)
    qr.make_image(fill_color="black", back_color="white").save(path)


def build_block(rel: dict, assets: dict, sums: dict) -> str:
    """Ready-to-paste '## Download QR codes' markdown section."""
    flavors = {
        "modern": ("Modern — Android 5.0+", assets["modern"][0]),
        "legacy": ("Legacy — Android 4.2–4.4", assets["legacy"][0]),
    }
    head = " | ".join(label for label, _ in flavors.values())
    qr_urls = {fl: apk_url[:-4] + "-qr.png" for fl, (_, apk_url) in assets.items()}
    row_qr = " | ".join(f"![QR code: {fl} APK]({qr_urls[fl]})" for fl in flavors)
    row_sum = " | ".join(f"`{sums[apk]}`<br>`sha256sum {apk}`" for _, apk in flavors.values())
    return (f"\n## Download QR codes\n\n"
            f"Scan to download the APK from release {rel['tag_name']}.\n\n"
            f"| {head} |\n"
            f"|---|---|\n"
            f"| {row_qr} |\n"
            f"| {row_sum} |\n\n"
            f"(macOS: `shasum -a 256 <file>`. Full list: `SHA256SUMS` asset above.)\n")


def replace_block(body: str, block: str) -> str:
    """Insert the block at the end, replacing an existing '## Download QR codes' section."""
    marker = "## Download QR codes"
    if marker in body:
        body = body[:body.index(marker)].rstrip("\n")
    return body + block


def upload_assets(repo: str, rel: dict, uploads: list[tuple[str, str]], token: str) -> None:
    """Upload [(local_path, asset_name)]; replaces existing assets with the same name."""
    base = f"https://api.github.com/repos/{repo}"
    assets = gh_get_json(f"{base}/releases/{rel['id']}/assets?per_page=100", token)
    names = {name for _, name in uploads}
    for asset in assets:
        if asset["name"] in names:
            status, _ = gh_request("DELETE", f"{base}/releases/assets/{asset['id']}", token)
            if status != 204:
                raise SystemExit(f"error: cannot delete old asset {asset['name']} (HTTP {status})")
            print(f"  deleted old asset {asset['name']}")
    for path, name in uploads:
        with open(path, "rb") as fh:
            data = fh.read()
        status, body = gh_request(
            "POST", f"https://uploads.github.com/repos/{repo}/releases/{rel['id']}/assets?name={name}",
            token, data, content_type="application/octet-stream")
        if status != 201:
            raise SystemExit(f"error: upload {name} -> HTTP {status}: {body[:300].decode('utf-8', 'replace')}")
        print(f"  uploaded {name}")


def patch_body(repo: str, rel: dict, block: str, token: str) -> None:
    payload = json.dumps({"body": replace_block(rel["body"], block)}).encode("utf-8")
    status, body = gh_request("PATCH", f"https://api.github.com/repos/{repo}/releases/{rel['id']}", token, payload)
    if status != 200:
        raise SystemExit(f"error: PATCH release body -> HTTP {status}: {body[:300].decode('utf-8', 'replace')}")
    print("  release body updated")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--repo", default="dimasm61/zigEther", help="owner/repo (default: %(default)s)")
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "build", "qr"),
                    help="output dir (default: build/qr)")
    ap.add_argument("--scale", type=int, default=6, help="QR box size in pixels (default: %(default)s)")
    ap.add_argument("--upload", action="store_true", help="upload the QR PNGs as release assets")
    ap.add_argument("--patch-body", action="store_true", help="insert the block into the release body")
    args = ap.parse_args()

    try:
        import qrcode  # noqa: F401
    except ImportError:
        raise SystemExit("error: the 'qrcode' package is required: pip install qrcode")

    token = get_token(require=args.upload or args.patch_body)
    rel = latest_release(args.repo, token)
    assets = pick_assets(rel)
    sums = sha256_of_sums(rel)
    os.makedirs(args.out, exist_ok=True)

    block = build_block(rel, assets, sums)
    uploads = []
    print(f"release: {rel['tag_name']} ({rel['html_url']})")
    for flavor in ("modern", "legacy"):
        name, url = assets[flavor]
        path = os.path.normpath(os.path.join(args.out, f"{name[:-4]}-qr.png"))
        write_qr(url, path, box_size=args.scale)
        uploads.append((path, f"{name[:-4]}-qr.png"))
        print(f"  {flavor}: {url}")
        print(f"       -> {path}")
    block_path = os.path.normpath(os.path.join(args.out, "release-qr-block.md"))
    with open(block_path, "w", encoding="utf-8") as fh:
        fh.write(block.lstrip("\n"))
    print(f"markdown block -> {block_path}\n")
    print(block.strip())

    if args.upload:
        print("upload:")
        upload_assets(args.repo, rel, uploads, token)
    if args.patch_body:
        print("patch body:")
        patch_body(args.repo, rel, block, token)


if __name__ == "__main__":
    main()
