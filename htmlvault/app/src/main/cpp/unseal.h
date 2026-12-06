#ifndef VAULT_UNSEAL_H
#define VAULT_UNSEAL_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Blob layout (little endian), header is 72 bytes:
 *   0  "VLT1"          magic
 *   4  u8  version
 *   5  u8  flags       bit0 = payload is a ZIP archive
 *   6  u16 share_count number of vault_s### native libraries holding key parts
 *   8  u32 plain_len
 *   12 u32 cipher_len
 *   16 16  AES-256-CBC IV
 *   32 32  SHA-256 of the plaintext
 *   64 8   reserved
 *   72 ..  ciphertext
 *
 * The AES-256 key is never stored: it is the XOR of share_count random shares,
 * one per native library, each share itself masked inside its own .so, plus a
 * pepper compiled into libvaultcore.so.
 *
 * Returns 0 on success. *out is malloc()ed, the caller must free() it. */
int vault_unseal(const uint8_t* blob, size_t blob_len, uint8_t** out, size_t* out_len,
                 int* out_flags);

/* Human readable reason of the last failure (static buffer, never NULL). */
const char* vault_last_error(void);

/* Diagnostics: how many of the first `count` share libraries can be opened. */
int vault_probe_shares(int count);

#ifdef __cplusplus
}
#endif

#endif /* VAULT_UNSEAL_H */
