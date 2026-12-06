package com.htmlvault.site;

import java.util.Locale;

/**
 * JNI bridge to {@code libvaultcore.so}.
 *
 * <p>The AES-256 key is never materialised in Java: {@code libvaultcore.so}
 * dlopens every {@code libvault_s###.so}, reads one 32 byte XOR share from each
 * of them, mixes in its own compiled-in pepper, decrypts the site and wipes the
 * key. What crosses this bridge is only the finished plaintext.
 *
 * <p>The share libraries still have to be loaded from Java first: with
 * {@code extractNativeLibs} they live in the app lib dir, and loading them
 * through the classloader is what makes them visible to {@code dlopen} inside
 * the app linker namespace.
 */
public final class VaultNative {

    private static final String CORE_LIB = "vaultcore";

    private static volatile boolean coreLoaded;
    private static volatile String loadError;
    private static int loadedShares = -1;

    private VaultNative() {
    }

    /** Name of share library {@code index}, e.g. {@code vault_s007}. */
    public static String shareLibName(int index) {
        return String.format(Locale.US, "vault_s%03d", index);
    }

    /** Loads libvaultcore.so and all key share libraries. Never throws. */
    public static synchronized void loadShares(int shareCount) {
        if (!coreLoaded) {
            try {
                System.loadLibrary(CORE_LIB);
                coreLoaded = true;
            } catch (Throwable t) {
                loadError = "cannot load lib" + CORE_LIB + ".so: " + t;
            }
        }
        int ok = 0;
        for (int i = 0; i < shareCount; i++) {
            String name = shareLibName(i);
            try {
                System.loadLibrary(name);
                ok++;
            } catch (Throwable t) {
                if (loadError == null) {
                    loadError = "cannot load lib" + name + ".so: " + t;
                }
            }
        }
        loadedShares = ok;
    }

    public static boolean isCoreLoaded() {
        return coreLoaded;
    }

    public static int loadedShareCount() {
        return loadedShares;
    }

    /** First loading problem, or {@code null} when every library is present. */
    public static String loadError() {
        return loadError;
    }

    /**
     * Reassembles the key inside native code and returns the decrypted site, or
     * {@code null} on any failure (see {@link #nativeLastError()}).
     */
    public static native byte[] nativeUnseal(byte[] blob);

    /** Reason of the last native failure. */
    public static native String nativeLastError();

    /** How many of the first {@code count} share libraries are reachable. */
    public static native int nativeProbeShares(int count);

    /** 1 when the APK was built without running tools/pack.py. */
    public static native int nativePlaceholderPepper();
}
