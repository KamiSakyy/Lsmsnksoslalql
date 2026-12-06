package com.htmlvault.site;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads {@code assets/site.c} and turns the C string-literal table back into the
 * binary VLT1 blob.
 *
 * <p>The asset is a real-looking C source file: a {@code static const char
 * kVaultBlob[]} built from base64 string literals. Nothing in the APK says
 * "web page" - the site only appears after the native code reassembles the key.
 *
 * <p>Blob header (little endian, 72 bytes):
 * <pre>
 *   0  "VLT1"
 *   4  u8  version
 *   5  u8  flags      bit0 = payload is a ZIP archive
 *   6  u16 shareCount
 *   8  u32 plainLen
 *   12 u32 cipherLen
 *   16 16  AES-256-CBC IV
 *   32 32  SHA-256 of the plaintext
 *   64 8   reserved
 *   72 ..  ciphertext
 * </pre>
 */
public final class VaultBlob {

    public static final String ASSET_NAME = "site.c";
    public static final int HEADER_SIZE = 72;
    public static final int FLAG_ZIP = 1;

    public final byte[] data;
    public final int version;
    public final int flags;
    public final int shareCount;
    public final int plainLen;
    public final int cipherLen;

    private VaultBlob(byte[] data) throws IOException {
        this.data = data;
        if (data.length < HEADER_SIZE) {
            throw new IOException("blob is too short: " + data.length + " bytes");
        }
        if (data[0] != 'V' || data[1] != 'L' || data[2] != 'T' || data[3] != '1') {
            throw new IOException("blob magic is not VLT1 - site.c was damaged");
        }
        this.version = data[4] & 0xFF;
        this.flags = data[5] & 0xFF;
        this.shareCount = (data[6] & 0xFF) | ((data[7] & 0xFF) << 8);
        this.plainLen = readLe32(data, 8);
        this.cipherLen = readLe32(data, 12);
        if (version != 1) {
            throw new IOException("unsupported blob version " + version);
        }
        if (shareCount < 1 || shareCount > 999) {
            throw new IOException("bad share count " + shareCount);
        }
        if (data.length != HEADER_SIZE + cipherLen) {
            throw new IOException("blob truncated: header says " + cipherLen
                    + " cipher bytes, file has " + (data.length - HEADER_SIZE));
        }
    }

    private static int readLe32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    public static VaultBlob load(Context context) throws IOException {
        byte[] source = readAsset(context, ASSET_NAME);
        return new VaultBlob(extractBlob(source));
    }

    private static byte[] readAsset(Context context, String name) throws IOException {
        InputStream in = null;
        try {
            in = context.getAssets().open(name);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(in.available(), 8192));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // nothing useful to do here
                }
            }
        }
    }

    /**
     * Pulls every quoted base64 run out of the C source and concatenates it.
     * Comments, {@code #define}s and the {@code sizeof} line contain no quotes,
     * so a plain scan is enough - and it survives any reformatting of the file.
     */
    static byte[] extractBlob(byte[] source) throws IOException {
        StringBuilder b64 = new StringBuilder(source.length);
        int i = 0;
        while (i < source.length) {
            if (source[i] != '"') {
                i++;
                continue;
            }
            int j = i + 1;
            StringBuilder candidate = new StringBuilder();
            boolean clean = true;
            while (j < source.length && source[j] != '"' && source[j] != '\n' && source[j] != '\r') {
                char c = (char) (source[j] & 0xFF);
                if (isBase64Char(c)) {
                    candidate.append(c);
                } else {
                    clean = false;
                    break;
                }
                j++;
            }
            if (clean && j < source.length && source[j] == '"' && candidate.length() >= 32) {
                b64.append(candidate);
            }
            i = j + 1;
        }
        if (b64.length() == 0) {
            throw new IOException("no base64 payload found inside " + ASSET_NAME);
        }
        try {
            return Base64.decode(b64.toString(), Base64.DEFAULT);
        } catch (IllegalArgumentException e) {
            throw new IOException("cannot decode the base64 payload of " + ASSET_NAME, e);
        }
    }

    private static boolean isBase64Char(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '+' || c == '/' || c == '=';
    }
}
