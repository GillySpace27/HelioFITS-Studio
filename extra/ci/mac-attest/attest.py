#!/usr/bin/env python3
"""Signed macOS checks: run on Gilly's Mac, verified on GitHub.

The hosted macos-latest runner is scarce, so the macOS arm64 checks run on Gilly's Mac instead.
A plain commit status would prove nothing: every cloud Claude session acts on GitHub as Gilly,
so any of them could post one. Instead the Mac signs "repo|sha|state|summary" with an Ed25519
key that never leaves it, puts the signature in the status description, and the mac-attest
workflow checks it against the public key in this folder before posting the status that branch
rules require.

    attest.py keygen   on the Mac, once: writes the private key and prints the public one
    attest.py poll     on the Mac, from launchd: test every dev/master/PR head lacking a status
    attest.py verify   on GitHub, from .github/workflows/mac-attest.yml

Only the private key is secret. The GitHub token (fine-grained, this repository only, Commit
statuses: write) sits in a mode-600 file of the CI user and is never printed. See README.md here.
"""

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import urllib.request
from pathlib import Path

REPO = "GillySpace27/HelioFITS-Studio"
SIGNED_CONTEXT = "macos-arm64/local-signed"  # posted by the Mac
VERIFIED_CONTEXT = "macos-arm64/local"  # posted by the mac-attest workflow; the one to require
HERE = Path(__file__).resolve().parent
PUBLIC_KEY = HERE / "mac-ci.pub"  # base64 of the raw 32-byte Ed25519 public key
CI_HOME = Path(os.environ.get("MAC_CI_ROOT", Path.home() / "hfstudio-mac-ci"))
PRIVATE_KEY = CI_HOME / "ed25519.pem"
TOKEN_FILE = CI_HOME / "github-token"
SIG_RE = re.compile(r"^(?P<summary>.*) sig=(?P<sig>[A-Za-z0-9+/=]{86,88})$")


def message(sha, state, summary):
    return f"{REPO}|{sha}|{state}|{summary}".encode()


def description(summary, sig):
    # GitHub cuts a description at 140 characters; the signature takes 88 of them.
    return f"{summary[:45]} sig={base64.b64encode(sig).decode()}"


def sign(private_key, sha, state, summary):
    summary = summary[:45]
    return description(summary, private_key.sign(message(sha, state, summary)))


def verify(public_raw, sha, state, desc):
    """True only when desc carries a valid signature over exactly this sha and state."""
    from cryptography.exceptions import InvalidSignature
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PublicKey

    m = SIG_RE.match(desc or "")
    if not m:
        return False
    try:
        Ed25519PublicKey.from_public_bytes(public_raw).verify(
            base64.b64decode(m["sig"]), message(sha, state, m["summary"]))
        return True
    except (InvalidSignature, ValueError):
        return False


def api(method, path, token, body=None):
    req = urllib.request.Request(
        f"https://api.github.com/repos/{REPO}/{path}", method=method,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json",
                 "User-Agent": "hfstudio-mac-ci"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def read_token():
    # A file, not the keychain: a LaunchDaemon runs while hfsci is logged out, when that user's
    # login keychain is locked. Same protection as the private key beside it (mode 600, own user).
    if TOKEN_FILE.stat().st_mode & 0o077:
        sys.exit(f"{TOKEN_FILE} is readable by others; chmod 600 it")
    return TOKEN_FILE.read_text().strip()


def cmd_keygen(_):
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

    if PRIVATE_KEY.exists():
        sys.exit(f"{PRIVATE_KEY} exists; refusing to replace it")
    CI_HOME.mkdir(parents=True, exist_ok=True)
    key = Ed25519PrivateKey.generate()
    pem = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                            serialization.NoEncryption())
    fd = os.open(PRIVATE_KEY, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(pem)
    raw = key.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)
    print(base64.b64encode(raw).decode())  # commit this line as extra/ci/mac-attest/mac-ci.pub


def heads(token):
    """dev, master and same-repository pull request heads. Fork PRs never run here."""
    shas = {api("GET", f"branches/{b}", token)["commit"]["sha"] for b in ("dev", "master")}
    for pr in api("GET", "pulls?state=open&per_page=100", token):
        if (pr["head"].get("repo") or {}).get("full_name") == REPO:
            shas.add(pr["head"]["sha"])
    return sorted(shas)


def cmd_poll(_):
    from cryptography.hazmat.primitives import serialization

    key = serialization.load_pem_private_key(PRIVATE_KEY.read_bytes(), password=None)
    token = read_token()
    for sha in heads(token):
        statuses = api("GET", f"commits/{sha}/statuses?per_page=100", token)
        if any(s["context"] == SIGNED_CONTEXT for s in statuses):
            continue
        post = lambda state, summary: api("POST", f"statuses/{sha}", token, {  # noqa: E731
            "state": state, "context": SIGNED_CONTEXT,
            "description": sign(key, sha, state, summary)})
        post("pending", "running on Gilly's Mac")
        run = subprocess.run([str(HERE / "run.sh"), sha], capture_output=True, text=True)
        (CI_HOME / "logs").mkdir(exist_ok=True)
        (CI_HOME / "logs" / f"{sha}.log").write_text(run.stdout + run.stderr)
        found = re.findall(r"^checks: (\d+) passed, (\d+) failed, (\d+) skipped", run.stdout, re.M)
        summary = "%s passed, %s failed, %s skipped" % found[-1] if found else "no checks line"
        post("success" if run.returncode == 0 and found else "failure", summary)
        print(f"{sha[:10]} {summary} (exit {run.returncode})")


def cmd_verify(_):
    sha, state, desc = os.environ["SHA"], os.environ["STATE"], os.environ.get("DESC", "")
    raw = base64.b64decode(PUBLIC_KEY.read_text().strip()) if PUBLIC_KEY.exists() else b""
    ok = len(raw) == 32 and verify(raw, sha, state, desc)
    out = {"state": state if ok else "failure", "context": VERIFIED_CONTEXT,
           "description": (SIG_RE.match(desc)["summary"] if ok
                           else "signature from Gilly's Mac did not verify")[:140]}
    if os.environ.get("RUN_URL"):
        out["target_url"] = os.environ["RUN_URL"]
    api("POST", f"statuses/{sha}", os.environ["GITHUB_TOKEN"], out)
    print(f"{sha[:10]} {'verified' if ok else 'REJECTED'}: {out['state']}")
    return 0 if ok else 1


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("command", choices=["keygen", "poll", "verify"])
    a = p.parse_args()
    sys.exit({"keygen": cmd_keygen, "poll": cmd_poll, "verify": cmd_verify}[a.command](a))
