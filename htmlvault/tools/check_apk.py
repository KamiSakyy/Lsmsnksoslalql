#!/usr/bin/env python3
"""Post-build audit of the vault APK, run in CI before the artifact is published.

  python3 tools/check_apk.py <app.apk> <max_bytes>

Checks that
  * the APK is small enough,
  * assets/site.c is there and decodes to a VLT1 blob,
  * every key share library is packaged (and there are no leftovers),
  * the site itself is nowhere in the clear inside the APK.
"""

import base64
import re
import struct
import sys
import zipfile

CLEAR_TEXT_MARKERS = [b"<html", b"<title", b"firebase", b"crypto-js", b"<!doctype"]


def parse_site_c(text: bytes) -> bytes:
    out = []
    for chunk in re.findall(rb'"([^"\r\n]*)"', text):
        if len(chunk) >= 32 and re.fullmatch(rb"[A-Za-z0-9+/=]+", chunk):
            out.append(chunk)
    if not out:
        raise SystemExit("site.c carries no base64 payload")
    return base64.b64decode(b"".join(out))


def main() -> int:
    if len(sys.argv) < 3:
        print(f"usage: {sys.argv[0]} <apk> <max_bytes>", file=sys.stderr)
        return 2
    apk_path, max_bytes = sys.argv[1], int(sys.argv[2])

    import os
    size = os.path.getsize(apk_path)
    print(f"APK size: {size} bytes (limit {max_bytes})")
    if size > max_bytes:
        print(f"FAIL: APK is {size - max_bytes} bytes over the limit")
        return 1

    with zipfile.ZipFile(apk_path) as zf:
        names = zf.namelist()
        print(f"{len(names)} entries")

        site_c = next((n for n in names if n == "assets/site.c"), None)
        if site_c is None:
            print("FAIL: assets/site.c is missing - pack.py did not run")
            return 1
        blob = parse_site_c(zf.read(site_c))
        if blob[:4] != b"VLT1":
            print("FAIL: assets/site.c does not decode to a VLT1 blob")
            return 1
        share_count = struct.unpack_from("<H", blob, 6)[0]
        print(f"site.c: {len(blob)} bytes of blob, {share_count} key shares")

        abis = sorted({n.split("/")[1] for n in names if n.startswith("lib/")})
        print("ABIs:", ", ".join(abis) or "(none)")
        if not abis:
            print("FAIL: the APK has no native libraries at all")
            return 1
        for abi in abis:
            libs = sorted(n for n in names if n.startswith(f"lib/{abi}/"))
            shares = [n for n in libs if re.fullmatch(r"lib/[^/]+/libvault_s\d+\.so", n)]
            if len(shares) != share_count:
                print(f"FAIL: {abi} has {len(shares)} share libs, blob wants {share_count}")
                return 1
            if f"lib/{abi}/libvaultcore.so" not in libs:
                print(f"FAIL: {abi} has no libvaultcore.so")
                return 1
            print(f"  {abi}: {len(libs)} libs ({sum(1 for _ in libs)} files)")

        # the site must not leak into the APK in the clear
        leaked = []
        for name in names:
            if not (name.endswith(".dex") or name.endswith(".so") or name.endswith(".arsc")
                    or name.endswith(".xml") or name.endswith(".png")):
                continue
            data = zf.read(name)
            for marker in CLEAR_TEXT_MARKERS:
                if marker in data:
                    leaked.append(f"{name} contains {marker!r}")
        for name in names:
            if name.startswith("assets/") and name != "assets/site.c":
                leaked.append(f"unexpected plaintext asset {name}")
        if leaked:
            print("FAIL: the site is visible inside the APK:")
            for item in leaked[:20]:
                print("  " + item)
            return 1

        uncompressed = [i.filename for i in zf.infolist()
                        if i.compress_type == zipfile.ZIP_STORED and i.file_size > 0]
        print("stored (uncompressed) entries:", ", ".join(uncompressed[:8]) or "(none)")

    print("APK audit passed")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
