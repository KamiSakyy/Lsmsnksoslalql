#ifndef VAULT_AES_H
#define VAULT_AES_H

#include <stddef.h>
#include <stdint.h>

/* AES-256 block cipher, decryption direction only (the device never encrypts).
 * S-boxes are derived at run time from GF(2^8) arithmetic - no hand typed
 * tables that could contain a typo. No STL, no exceptions, no allocations. */

typedef struct {
    uint8_t w[240]; /* 15 round keys x 16 bytes */
} vault_aes_ctx;

void vault_aes256_init(const uint8_t key[32], vault_aes_ctx* ctx);
void vault_aes256_decrypt_block(const vault_aes_ctx* ctx, const uint8_t in[16], uint8_t out[16]);

/* CBC over the whole buffer, PKCS#7 padding stripped by the caller.
 * out may alias in. Returns the number of bytes written. */
size_t vault_aes256_cbc_decrypt(const vault_aes_ctx* ctx, const uint8_t iv[16],
                                const uint8_t* in, size_t in_len, uint8_t* out);

#endif /* VAULT_AES_H */
