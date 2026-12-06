#!/usr/bin/env python3
"""Local end-to-end verification of the vault, without an Android SDK.

1. pure python AES-256-CBC is cross checked against the OpenSSL binary
2. tools/pack.py packs a test site
3. assets/site.c is parsed exactly like VaultBlob.java parses it
4. the real C++ code (share libraries + libvaultcore logic) is compiled for the
   host and must reproduce the site zip byte for byte
5. a tampered blob and a missing share library must both be rejected

Run:  python3 tools/selftest.py
"""

import base64
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)

import pack  # noqa: E402
import vaultcrypto as vc  # noqa: E402

CXX = os.environ.get("CXX", "g++")
FAILED = []


def check(name, ok, extra=""):
    print(f"{'PASS' if ok else 'FAIL'}  {name}{(' - ' + extra) if extra else ''}")
    if not ok:
        FAILED.append(name)


def openssl_available():
    try:
        subprocess.run(["openssl", "version"], check=True, capture_output=True)
        return True
    except Exception:
        return False


def test_python_aes_vs_openssl():
    if not openssl_available():
        check("python AES vs openssl", False, "openssl binary not found")
        return
    for size in (1, 15, 16, 17, 1024, 4096):
        key = os.urandom(32)
        iv = os.urandom(16)
        plain = os.urandom(size)
        cipher = vc.aes256_cbc_encrypt(plain, key, iv)
        dec = subprocess.run(
            ["openssl", "enc", "-d", "-aes-256-cbc", "-nosalt", "-K", key.hex(), "-iv", iv.hex()],
            input=cipher, capture_output=True)
        check(f"python encrypt -> openssl decrypt ({size} B)", dec.returncode == 0 and dec.stdout == plain,
              dec.stderr.decode(errors="replace").strip()[:120])

        # and the other direction
        enc = subprocess.run(
            ["openssl", "enc", "-e", "-aes-256-cbc", "-nosalt", "-K", key.hex(), "-iv", iv.hex()],
            input=plain, capture_output=True)
        check(f"openssl encrypt -> python decrypt ({size} B)",
              vc.aes256_cbc_decrypt(enc.stdout, key, iv) == plain)


def parse_site_c(text):
    """Same algorithm as VaultBlob.java: every quoted run that looks like base64."""
    out = []
    for chunk in re.findall(r'"([^"\n]*)"', text):
        if len(chunk) >= 32 and re.fullmatch(r"[A-Za-z0-9+/=]+", chunk):
            out.append(chunk)
    return base64.b64decode("".join(out))


def main():
    test_python_aes_vs_openssl()

    work = tempfile.mkdtemp(prefix="vault-selftest-")
    try:
        site = os.path.join(work, "site")
        os.makedirs(site)
        html = ("<html><head><title>Vault</title><link rel=stylesheet href=style.css>"
                "</head><body><h1>Привет из ассетов</h1><img src=dot.png>"
                + ("x" * 3000) + "</body></html>")
        with open(os.path.join(site, "index.html"), "w", encoding="utf-8") as fh:
            fh.write(html)
        with open(os.path.join(site, "style.css"), "w", encoding="utf-8") as fh:
            fh.write("body{background:#101014;color:#fff}")
        with open(os.path.join(site, "dot.png"), "wb") as fh:
            fh.write(bytes(range(256)) * 4)

        gen = os.path.join(work, "gen")
        shares = 5  # small and fast for the host test
        rc = subprocess.run([sys.executable, os.path.join(HERE, "pack.py"),
                             "--site", site, "--out", gen, "--shares", str(shares)],
                            capture_output=True, text=True)
        print(rc.stdout.strip())
        check("pack.py runs", rc.returncode == 0, rc.stderr.strip()[:400])
        if rc.returncode != 0:
            return finish()

        site_c = os.path.join(gen, "assets", "site.c")
        blob = parse_site_c(open(site_c, "r", encoding="utf-8").read())
        check("site.c parses back to a VLT1 blob", blob[:4] == b"VLT1", f"{len(blob)} bytes")
        share_count = struct.unpack_from("<H", blob, 6)[0]
        plain_len = struct.unpack_from("<I", blob, 8)[0]
        cipher_len = struct.unpack_from("<I", blob, 12)[0]
        check("header is self consistent",
              share_count == shares and len(blob) == 72 + cipher_len and plain_len <= cipher_len,
              f"shares={share_count} plain={plain_len} cipher={cipher_len}")

        expected_zip = pack.make_zip(pack.collect_site(site))
        check("python knows the expected zip", len(expected_zip) == plain_len)

        # ---- compile the real C++ for the host --------------------------
        build = os.path.join(work, "host")
        os.makedirs(build)
        cpp_dir = os.path.join(ROOT, "app", "src", "main", "cpp")
        for i in range(shares):
            src = os.path.join(gen, "cpp", "shares", f"vault_s{i:03d}.cpp")
            so = os.path.join(build, f"libvault_s{i:03d}.so")
            r = subprocess.run([CXX, "-shared", "-fPIC", "-Os", "-fvisibility=hidden",
                                "-fno-exceptions", "-fno-rtti", "-o", so, src],
                               capture_output=True, text=True)
            if r.returncode != 0:
                check(f"compile share {i}", False, r.stderr[:300])
                return finish()
        check("share libraries compile", True)

        exe = os.path.join(build, "test_unseal")
        r = subprocess.run([CXX, "-O2", "-o", exe,
                            os.path.join(HERE, "hosttest", "test_unseal.cpp"),
                            os.path.join(cpp_dir, "unseal.cpp"),
                            os.path.join(cpp_dir, "aes.cpp"),
                            os.path.join(cpp_dir, "sha256.cpp"),
                            "-I", cpp_dir, "-I", os.path.join(gen, "cpp"), "-ldl"],
                           capture_output=True, text=True)
        check("libvaultcore sources compile", r.returncode == 0, r.stderr[:600])
        if r.returncode != 0:
            return finish()

        blob_path = os.path.join(build, "blob.bin")
        with open(blob_path, "wb") as fh:
            fh.write(blob)
        out_path = os.path.join(build, "out.zip")
        env = dict(os.environ, LD_LIBRARY_PATH=build, VAULT_SHARES=str(shares))
        r = subprocess.run([exe, blob_path, out_path], capture_output=True, text=True, env=env)
        got = open(out_path, "rb").read() if os.path.exists(out_path) else b""
        check("native unseal returns the site", r.returncode == 0 and got == expected_zip,
              r.stderr.strip()[:300])

        # ---- negative cases --------------------------------------------
        env_missing = dict(os.environ, LD_LIBRARY_PATH=work, VAULT_SHARES=str(shares))
        r = subprocess.run([exe, blob_path, os.path.join(build, "nope.zip")],
                           capture_output=True, text=True, env=env_missing)
        check("missing share libraries are rejected", r.returncode != 0, r.stderr.strip()[:160])

        bad = bytearray(blob)
        bad[-1] ^= 0xFF
        bad_path = os.path.join(build, "bad.bin")
        with open(bad_path, "wb") as fh:
            fh.write(bytes(bad))
        r = subprocess.run([exe, bad_path, os.path.join(build, "bad.zip")],
                           capture_output=True, text=True, env=env)
        check("tampered ciphertext is rejected", r.returncode != 0, r.stderr.strip()[:160])

        # ---- the .so files must not contain the shares ------------------
        key = None
        with open(os.path.join(gen, "report.json"), "r", encoding="utf-8") as fh:
            import json
            key = json.load(fh)["keyFingerprint"]
        check("report has a key fingerprint", bool(key), key)
        leaked = 0
        for i in range(shares):
            data = open(os.path.join(build, f"libvault_s{i:03d}.so"), "rb").read()
            if blob[16:32] in data:
                leaked += 1
        check("no IV/share bytes leak verbatim into the .so files", leaked == 0)
    finally:
        shutil.rmtree(work, ignore_errors=True)

    return finish()


def finish():
    print()
    if FAILED:
        print(f"{len(FAILED)} check(s) FAILED: {', '.join(FAILED)}")
        return 1
    print("all checks passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
