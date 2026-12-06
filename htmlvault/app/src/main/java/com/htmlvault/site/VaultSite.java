package com.htmlvault.site;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The decrypted site, served to the WebView straight from memory.
 *
 * <p>Nothing is ever written to disk: the ZIP produced by {@code tools/pack.py}
 * is unpacked in RAM and every request the WebView makes for
 * {@code https://appassets.androidplatform.net/...} is answered from that map.
 */
public final class VaultSite {

    /** Reserved host used by WebViewAssetLoader - never resolves on the network. */
    public static final String HOST = "appassets.androidplatform.net";
    public static final String BASE_URL = "https://" + HOST + "/";

    /** Refuse to hold more than this much decompressed site in RAM. */
    private static final long MAX_TOTAL_BYTES = 96L * 1024L * 1024L;
    private static final long MAX_ENTRY_BYTES = 32L * 1024L * 1024L;

    private static final Map<String, String> MIME = new HashMap<String, String>();

    static {
        MIME.put("html", "text/html");
        MIME.put("htm", "text/html");
        MIME.put("xhtml", "application/xhtml+xml");
        MIME.put("css", "text/css");
        MIME.put("js", "text/javascript");
        MIME.put("mjs", "text/javascript");
        MIME.put("json", "application/json");
        MIME.put("map", "application/json");
        MIME.put("xml", "application/xml");
        MIME.put("txt", "text/plain");
        MIME.put("md", "text/markdown");
        MIME.put("png", "image/png");
        MIME.put("jpg", "image/jpeg");
        MIME.put("jpeg", "image/jpeg");
        MIME.put("gif", "image/gif");
        MIME.put("webp", "image/webp");
        MIME.put("svg", "image/svg+xml");
        MIME.put("ico", "image/x-icon");
        MIME.put("bmp", "image/bmp");
        MIME.put("avif", "image/avif");
        MIME.put("woff", "font/woff");
        MIME.put("woff2", "font/woff2");
        MIME.put("ttf", "font/ttf");
        MIME.put("otf", "font/otf");
        MIME.put("eot", "application/vnd.ms-fontobject");
        MIME.put("mp3", "audio/mpeg");
        MIME.put("wav", "audio/wav");
        MIME.put("ogg", "audio/ogg");
        MIME.put("m4a", "audio/mp4");
        MIME.put("flac", "audio/flac");
        MIME.put("mp4", "video/mp4");
        MIME.put("webm", "video/webm");
        MIME.put("wasm", "application/wasm");
        MIME.put("pdf", "application/pdf");
        MIME.put("zip", "application/zip");
    }

    private final Map<String, byte[]> files = new HashMap<String, byte[]>();
    private String entryPath = "index.html";
    private long totalBytes;

    private VaultSite() {
    }

    /** Reads assets/site.c, asks the native code for the site and unpacks it. */
    public static VaultSite open(Context context) throws IOException {
        VaultBlob blob = VaultBlob.load(context);
        VaultNative.loadShares(blob.shareCount);
        if (!VaultNative.isCoreLoaded()) {
            throw new IOException(VaultNative.loadError() != null
                    ? VaultNative.loadError() : "libvaultcore.so is missing");
        }
        byte[] plain = VaultNative.nativeUnseal(blob.data);
        if (plain == null) {
            String why = VaultNative.nativeLastError();
            int found = -1;
            try {
                found = VaultNative.nativeProbeShares(blob.shareCount);
            } catch (Throwable ignored) {
                // diagnostics only
            }
            throw new IOException("cannot unseal the site: " + why
                    + " [share libs loaded=" + VaultNative.loadedShareCount()
                    + "/" + blob.shareCount + ", visible to native=" + found + "]");
        }

        VaultSite site = new VaultSite();
        if ((blob.flags & VaultBlob.FLAG_ZIP) != 0) {
            site.unzip(plain);
        } else {
            site.put("index.html", plain);
        }
        site.pickEntry();
        return site;
    }

    private void unzip(byte[] archive) throws IOException {
        ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive));
        try {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = normalize(entry.getName());
                if (name.isEmpty()) {
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream(
                        entry.getSize() > 0 ? (int) Math.min(entry.getSize(), 1 << 20) : 8192);
                byte[] buf = new byte[16384];
                int n;
                while ((n = zip.read(buf)) > 0) {
                    if (out.size() + n > MAX_ENTRY_BYTES) {
                        throw new IOException("entry " + name + " is too large");
                    }
                    out.write(buf, 0, n);
                }
                put(name, out.toByteArray());
            }
        } finally {
            try {
                zip.close();
            } catch (IOException ignored) {
                // nothing useful to do here
            }
        }
        if (files.isEmpty()) {
            throw new IOException("the decrypted archive is empty");
        }
    }

    private void put(String name, byte[] data) throws IOException {
        totalBytes += data.length;
        if (totalBytes > MAX_TOTAL_BYTES) {
            throw new IOException("the site is too large to keep in memory");
        }
        files.put(name, data);
    }

    private void pickEntry() {
        if (files.containsKey("index.html")) {
            entryPath = "index.html";
            return;
        }
        List<String> names = new ArrayList<String>(files.keySet());
        Collections.sort(names);
        for (String name : names) {
            if (name.endsWith(".html") || name.endsWith(".htm")) {
                entryPath = name;
                return;
            }
        }
        entryPath = names.get(0);
    }

    /** Page the WebView should load first, relative to {@link #BASE_URL}. */
    public String entryPath() {
        return entryPath;
    }

    public int fileCount() {
        return files.size();
    }

    public long totalBytes() {
        return totalBytes;
    }

    /** Answers a WebView request, or {@code null} when it is not our host. */
    public WebResourceResponse respond(Uri uri) {
        if (uri == null) {
            return null;
        }
        String path = normalize(uri.getPath() == null ? "" : uri.getPath());
        if (path.isEmpty() || path.endsWith("/")) {
            path = path + "index.html";
        }
        byte[] data = lookup(path);
        if (data == null) {
            return notFound(path);
        }
        String mime = mimeOf(path);
        String encoding = mime.startsWith("text/") || mime.equals("application/json")
                || mime.equals("application/xml") || mime.equals("image/svg+xml")
                || mime.equals("application/javascript") || mime.equals("text/javascript")
                ? "utf-8" : null;
        WebResourceResponse response = new WebResourceResponse(mime, encoding,
                new ByteArrayInputStream(data));
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Cache-Control", "no-cache");
        response.setResponseHeaders(headers);
        return response;
    }

    private byte[] lookup(String path) {
        byte[] data = files.get(path);
        if (data != null) {
            return data;
        }
        String lower = path.toLowerCase(Locale.US);
        data = files.get(lower);
        if (data != null) {
            return data;
        }
        data = files.get(lower + ".html");
        if (data != null) {
            return data;
        }
        data = files.get(lower + "/index.html");
        if (data != null) {
            return data;
        }
        // Single page apps use extension-less deep links - those get the entry
        // page. Requests for a real file that is not in the vault must 404.
        if (path.indexOf('.') < 0) {
            return files.get(entryPath);
        }
        return null;
    }

    private WebResourceResponse notFound(String path) {
        // NOTE: this page text must never contain an opening document, head or
        // title tag - tools/check_apk.py scans the DEX for exactly those markers
        // to prove the packed site itself is nowhere in the clear.
        byte[] body = ("<meta charset=utf-8>"
                + "<body style='background:#101014;color:#eee;font:16px/1.5 sans-serif;"
                + "padding:24px'><h2>404</h2><p>Not inside the vault: " + escape(path)
                + "</p></body>").getBytes();
        WebResourceResponse response = new WebResourceResponse("text/html", "utf-8",
                new ByteArrayInputStream(body));
        response.setStatusCodeAndReasonPhrase(404, "Not Found");
        return response;
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '<' || c == '>' || c == '&' || c == '"') {
                sb.append(c == '<' ? "&lt;" : c == '>' ? "&gt;" : c == '&' ? "&amp;" : "&quot;");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String mimeOf(String path) {
        int dot = path.lastIndexOf('.');
        if (dot >= 0 && dot < path.length() - 1) {
            String ext = path.substring(dot + 1).toLowerCase(Locale.US);
            String mime = MIME.get(ext);
            if (mime != null) {
                return mime;
            }
        }
        return "application/octet-stream";
    }

    private static String normalize(String path) {
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        // collapse ./ and reject anything that tries to climb out
        StringBuilder sb = new StringBuilder(p.length());
        for (String part : p.split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                return "";
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(part);
        }
        if (p.endsWith("/")) {
            sb.append('/');
        }
        return sb.toString();
    }
}
