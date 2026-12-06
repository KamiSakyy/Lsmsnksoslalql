"""Minimal AES-256-CBC + SHA-256 helpers used by the HTML Vault packer.

Pure Python on purpose: the packer must run on any CI runner without extra
packages.  Tables are *derived* at import time (no hand typed constants), so a
typo cannot silently weaken the cipher.  The result is verified against OpenSSL
in tools/selftest.py.
"""

import hashlib
import struct

# ---------------------------------------------------------------- GF(2^8) ----


def _xtime(a: int) -> int:
    a <<= 1
    if a & 0x100:
        a ^= 0x11B
    return a & 0xFF


def _gmul(a: int, b: int) -> int:
    r = 0
    while b:
        if b & 1:
            r ^= a
        a = _xtime(a)
        b >>= 1
    return r & 0xFF


def _ginv(a: int) -> int:
    if a == 0:
        return 0
    # a^254 is the multiplicative inverse in GF(2^8)
    r = 1
    p = a
    e = 254
    while e:
        if e & 1:
            r = _gmul(r, p)
        p = _gmul(p, p)
        e >>= 1
    return r


def _rotl8(a: int, n: int) -> int:
    return ((a << n) | (a >> (8 - n))) & 0xFF


def _build_sbox():
    sbox = []
    for i in range(256):
        inv = _ginv(i)
        s = inv ^ _rotl8(inv, 1) ^ _rotl8(inv, 2) ^ _rotl8(inv, 3) ^ _rotl8(inv, 4) ^ 0x63
        sbox.append(s & 0xFF)
    inv_sbox = [0] * 256
    for i, v in enumerate(sbox):
        inv_sbox[v] = i
    return sbox, inv_sbox


SBOX, INV_SBOX = _build_sbox()

# ------------------------------------------------------------ AES-256 core ----

NB = 4
NK = 8          # AES-256
NR = 14         # rounds


def _rcon(i: int) -> int:
    r = 1
    for _ in range(i - 1):
        r = _xtime(r)
    return r


def expand_key(key: bytes):
    """Return the round key schedule as a flat list of 4*(NR+1) bytes-columns."""
    assert len(key) == 32
    w = list(key)  # 4 bytes per word, 60 words total
    for i in range(NK, NB * (NR + 1)):
        t = w[(i - 1) * 4:(i - 1) * 4 + 4]
        if i % NK == 0:
            t = t[1:] + t[:1]                                   # RotWord
            t = [SBOX[b] for b in t]                            # SubWord
            t[0] ^= _rcon(i // NK)
        elif i % NK == 4:
            t = [SBOX[b] for b in t]
        prev = w[(i - NK) * 4:(i - NK) * 4 + 4]
        w.extend(p ^ q for p, q in zip(prev, t))
    return w


def _add_round_key(state, w, rnd):
    for c in range(4):
        for r in range(4):
            state[r + 4 * c] ^= w[(rnd * 4 + c) * 4 + r]


def _inv_shift_rows(state):
    out = [0] * 16
    for r in range(4):
        for c in range(4):
            out[r + 4 * c] = state[r + 4 * ((c - r) % 4)]
    return out


def _inv_sub_bytes(state):
    return [INV_SBOX[b] for b in state]


def _inv_mix_columns(state):
    out = [0] * 16
    for c in range(4):
        a = state[4 * c:4 * c + 4]
        out[4 * c + 0] = _gmul(a[0], 14) ^ _gmul(a[1], 11) ^ _gmul(a[2], 13) ^ _gmul(a[3], 9)
        out[4 * c + 1] = _gmul(a[0], 9) ^ _gmul(a[1], 14) ^ _gmul(a[2], 11) ^ _gmul(a[3], 13)
        out[4 * c + 2] = _gmul(a[0], 13) ^ _gmul(a[1], 9) ^ _gmul(a[2], 14) ^ _gmul(a[3], 11)
        out[4 * c + 3] = _gmul(a[0], 11) ^ _gmul(a[1], 13) ^ _gmul(a[2], 9) ^ _gmul(a[3], 14)
    return out


def decrypt_block(block: bytes, w) -> bytes:
    state = list(block)
    _add_round_key(state, w, NR)
    for rnd in range(NR - 1, 0, -1):
        state = _inv_shift_rows(state)
        state = _inv_sub_bytes(state)
        _add_round_key(state, w, rnd)
        state = _inv_mix_columns(state)
    state = _inv_shift_rows(state)
    state = _inv_sub_bytes(state)
    _add_round_key(state, w, 0)
    return bytes(state)


# --------------------------------------------------------------- helpers ----


def encrypt_block(block: bytes, w) -> bytes:
    """Forward cipher - only needed by the selftest to cross check OpenSSL."""
    def shift_rows(s):
        out = [0] * 16
        for r in range(4):
            for c in range(4):
                out[r + 4 * c] = s[r + 4 * ((c + r) % 4)]
        return out

    def mix_columns(s):
        out = [0] * 16
        for c in range(4):
            a = s[4 * c:4 * c + 4]
            out[4 * c + 0] = _xtime(a[0]) ^ (_xtime(a[1]) ^ a[1]) ^ a[2] ^ a[3]
            out[4 * c + 1] = a[0] ^ _xtime(a[1]) ^ (_xtime(a[2]) ^ a[2]) ^ a[3]
            out[4 * c + 2] = a[0] ^ a[1] ^ _xtime(a[2]) ^ (_xtime(a[3]) ^ a[3])
            out[4 * c + 3] = (_xtime(a[0]) ^ a[0]) ^ a[1] ^ a[2] ^ _xtime(a[3])
        return out

    state = list(block)
    _add_round_key(state, w, 0)
    for rnd in range(1, NR):
        state = [SBOX[b] for b in state]
        state = shift_rows(state)
        state = mix_columns(state)
        _add_round_key(state, w, rnd)
    state = [SBOX[b] for b in state]
    state = shift_rows(state)
    _add_round_key(state, w, NR)
    return bytes(state)


def pkcs7_pad(data: bytes, block: int = 16) -> bytes:
    n = block - (len(data) % block)
    return data + bytes([n]) * n


def pkcs7_unpad(data: bytes) -> bytes:
    if not data:
        raise ValueError("empty plaintext")
    n = data[-1]
    if n < 1 or n > 16 or data[-n:] != bytes([n]) * n:
        raise ValueError("bad padding")
    return data[:-n]


def aes256_cbc_encrypt(plain: bytes, key: bytes, iv: bytes) -> bytes:
    w = expand_key(key)
    out = bytearray()
    prev = iv
    padded = pkcs7_pad(plain)
    for i in range(0, len(padded), 16):
        block = bytes(a ^ b for a, b in zip(padded[i:i + 16], prev))
        prev = encrypt_block(block, w)
        out += prev
    return bytes(out)


def aes256_cbc_decrypt(cipher: bytes, key: bytes, iv: bytes) -> bytes:
    w = expand_key(key)
    out = bytearray()
    prev = iv
    for i in range(0, len(cipher), 16):
        block = cipher[i:i + 16]
        dec = decrypt_block(block, w)
        out += bytes(a ^ b for a, b in zip(dec, prev))
        prev = block
    return pkcs7_unpad(bytes(out))


def sha256(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


# ------------------------------------------------------------ blob format ----

BLOB_MAGIC = b"VLT1"
BLOB_VERSION = 1
FLAG_ZIP = 0x01
HEADER_SIZE = 72


def build_blob(plain: bytes, key: bytes, iv: bytes, share_count: int, flags: int = FLAG_ZIP) -> bytes:
    """Header (72 bytes) + AES-256-CBC ciphertext."""
    cipher = aes256_cbc_encrypt(plain, key, iv)
    head = bytearray()
    head += BLOB_MAGIC
    head += struct.pack("<BBHI", BLOB_VERSION, flags, share_count, len(plain))
    head += struct.pack("<I", len(cipher))
    head += iv
    head += sha256(plain)
    head += b"\x00" * 8
    assert len(head) == HEADER_SIZE, len(head)
    return bytes(head) + cipher
