#ifndef VAULT_SHA256_H
#define VAULT_SHA256_H

#include <stddef.h>
#include <stdint.h>

/* Compact SHA-256, used to verify the decrypted site blob before it is handed
 * to the WebView. No STL, no allocations. */

typedef struct {
    uint32_t h[8];
    uint64_t len;
    uint8_t buf[64];
    size_t buf_len;
} vault_sha256_ctx;

void vault_sha256_init(vault_sha256_ctx* c);
void vault_sha256_update(vault_sha256_ctx* c, const uint8_t* data, size_t len);
void vault_sha256_final(vault_sha256_ctx* c, uint8_t out[32]);
void vault_sha256(const uint8_t* data, size_t len, uint8_t out[32]);

#endif /* VAULT_SHA256_H */
