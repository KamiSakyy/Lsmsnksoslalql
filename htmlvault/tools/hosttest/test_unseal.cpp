/* Host side harness: exercises exactly the code path the phone runs
 * (share libraries -> XOR -> pepper -> AES-256-CBC -> SHA-256 check) but on a
 * normal Linux process, so the crypto can be verified before any CI run.
 *
 * usage: test_unseal <blob.bin> [out.bin]
 */

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "unseal.h"

static int read_file(const char* path, unsigned char** out, size_t* out_len) {
    FILE* fh = fopen(path, "rb");
    if (fh == NULL) {
        fprintf(stderr, "cannot open %s\n", path);
        return -1;
    }
    fseek(fh, 0, SEEK_END);
    long size = ftell(fh);
    fseek(fh, 0, SEEK_SET);
    if (size < 0) {
        fclose(fh);
        return -1;
    }
    unsigned char* buf = (unsigned char*)malloc((size_t)size + 1u);
    if (buf == NULL) {
        fclose(fh);
        return -1;
    }
    size_t got = fread(buf, 1, (size_t)size, fh);
    fclose(fh);
    buf[got] = 0;
    *out = buf;
    *out_len = got;
    return 0;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s <blob.bin> [out.bin]\n", argv[0]);
        return 2;
    }
    unsigned char* blob = NULL;
    size_t blob_len = 0;
    if (read_file(argv[1], &blob, &blob_len) != 0) return 2;

    fprintf(stderr, "blob %zu bytes, probe found %d share libs\n", blob_len,
            vault_probe_shares(atoi(getenv("VAULT_SHARES") != NULL ? getenv("VAULT_SHARES") : "32")));

    unsigned char* plain = NULL;
    size_t plain_len = 0;
    int flags = 0;
    int rc = vault_unseal(blob, blob_len, &plain, &plain_len, &flags);
    free(blob);
    if (rc != 0) {
        fprintf(stderr, "FAIL rc=%d err=%s\n", rc, vault_last_error());
        return 1;
    }
    fprintf(stderr, "OK %zu plaintext bytes, flags=%d\n", plain_len, flags);

    FILE* out_fh = stdout;
    if (argc > 2) {
        out_fh = fopen(argv[2], "wb");
        if (out_fh == NULL) {
            fprintf(stderr, "cannot write %s\n", argv[2]);
            free(plain);
            return 3;
        }
    }
    fwrite(plain, 1, plain_len, out_fh);
    if (out_fh != stdout) fclose(out_fh);
    free(plain);
    return 0;
}
