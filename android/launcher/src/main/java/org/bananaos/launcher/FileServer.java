package org.bananaos.launcher;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Settings > Network > File sharing on Android: the card as web pages over Wi-Fi (http://<ip>:8080/), in place of
 * the Linux image's SMB share (ksmbd) and SSH. The core's "share" tool (up | down | restart) runs it through
 * Platform.call, and it starts again by itself with the app when settings.conf has share = on.
 *
 * Serves the folder that holds the card's roms/ and banana/ (/storage/emulated/0, or a card's /storage/<uuid>): a
 * folder listing, downloads (Range supported), uploads (PUT, and the form on each listing). Its login is the File
 * sharing page's own: share_login = guest asks nothing, otherwise accounts.conf's smb_user / smb_password (banana /
 * linux at first), HTTP Basic. The files the Linux share hides stay hidden here: accounts.conf, wifi.conf, nas.conf,
 * nas.key, ra.token, the SSH host key.
 */
final class FileServer {
    private static final String TAG = "banana";
    private static final int PORT = 8080;
    private static final int MAX_HEADER = 16384;
    private static final String[] SECRETS = { "accounts.conf", "wifi.conf", "nas.conf", "nas.key", "ra.token" };

    private static final AtomicBoolean running = new AtomicBoolean();	// (the accept loop is up)
    private static final AtomicBoolean enabled = new AtomicBoolean();	// (serving: share = on)
    private static ServerSocket server;
    private static ExecutorService pool;

    private FileServer() { }

    // ---- start / stop (the core's share tool, and the app's start) ----------------------------------------------

    /** Platform.call("fileserver", verb): runs what the core's share tool asked for, "<status>\n<output>" back */
    static synchronized String control(String verb) {
        try {
            switch (verb == null ? "" : verb) {
                case "up":
                    return start() ? "0\n" : "1\n" + lastError + "\n";
                case "down":
                    stop();
                    return "0\n";
                case "restart":
                    stop();
                    return start() ? "0\n" : "1\n" + lastError + "\n";
                case "status":
                    return "0\n" + (enabled.get() ? "on" : "off") + "\n";
                default:
                    return "2\n";
            }
        } catch (Exception e) {
            Log.w(TAG, "fileserver " + verb, e);
            return "1\n" + e + "\n";
        }
    }

    /** settings.conf's share = on (and its plugin on in System > Plugins, plugin.fileserver): the server was left
     * on when the app last ran */
    static void resume() {
        try {
            if (Core.data == null) return;
            File f = new File(Core.data, "settings.conf");
            String v = conf(f, "share", "off");
            if ("on".equals(v) && !"off".equals(conf(f, "plugin.fileserver", "on"))) start();
        } catch (Exception e) { Log.w(TAG, "fileserver resume", e); }
    }

    private static String lastError = "";

    private static synchronized boolean start() {
        if (Core.data != null && "off".equals(conf(new File(Core.data, "settings.conf"), "plugin.fileserver", "on"))) {
            lastError = "File sharing is off in Settings > System > Plugins.";
            return false;
        }
        enabled.set(true);
        if (running.get()) return true;
        try {
            ServerSocket ss = bind();
            // (accept wakes every quarter second: a stopped server answers nothing, and closing a socket another
            //  thread is blocked on doesn't free the port on Linux until that accept() has returned)
            ss.setSoTimeout(250);
            server = ss;
            pool = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "fileserver"); t.setDaemon(true); return t; });
            running.set(true);
            Thread loop = new Thread(() -> {
                while (running.get()) {
                    try {
                        Socket s = ss.accept();
                        if (!enabled.get()) { try { s.close(); } catch (IOException ignored) { } continue; }
                        ExecutorService p = pool;
                        if (p != null) p.execute(() -> handle(s)); else s.close();
                    } catch (java.net.SocketTimeoutException e) {
                        // (nothing came in this quarter second)
                    } catch (Exception e) {
                        if (running.get()) log("accept: " + e);
                    }
                }
            }, "fileserver-accept");
            loop.setDaemon(true);
            loop.start();
            log("started on port " + PORT + " (" + base().getPath() + ")");
            Log.i(TAG, "fileserver: listening on " + PORT + ", root " + base());
            return true;
        } catch (IOException e) {
            enabled.set(false);
            lastError = e.toString();
            log("start failed: " + e);
            Log.w(TAG, "fileserver: " + e);
            return false;
        }
    }

    /** the port (a few short tries in case something let go of it a moment ago) */
    private static ServerSocket bind() throws IOException {
        IOException last = null;
        for (int i = 0; i < 5; i++) {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            try {
                ss.bind(new InetSocketAddress((InetAddress) null, PORT), 64);
                return ss;
            } catch (IOException e) {
                last = e;
                try { ss.close(); } catch (IOException ignored) { }
                try { Thread.sleep(50); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            }
        }
        throw last != null ? last : new IOException("cannot bind " + PORT);
    }

    /**
     * Stops serving without closing the listening socket: on Android closing it while the loop's accept() is
     * inside (or right after) left the port bound for some twenty seconds, so a restart right away failed with
     * EADDRINUSE. The loop stays up for the process's lifetime (and answers nothing while stopped); the port is
     * only bound from the first "up" on.
     */
    private static synchronized void stop() {
        if (enabled.getAndSet(false)) log("stopped");
    }

    private static File base() {
        File b = Core.roms != null ? Core.roms.getParentFile() : null;
        return b != null ? b : new File("/storage/emulated/0");
    }

    // ---- a connection: one request, one answer, closed -------------------------------------------------------------

    private static void handle(Socket s) {
        String who = "";
        try (Socket sock = s) {
            sock.setSoTimeout(30000);
            who = String.valueOf(sock.getRemoteSocketAddress());
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
            BufferedOutputStream out = new BufferedOutputStream(sock.getOutputStream());
            String line = readLine(in);
            if (line == null) return;
            String[] p = line.split(" ");
            if (p.length < 2) { send(out, 400, "text/plain", "Bad request".getBytes(StandardCharsets.UTF_8), "close"); return; }
            String method = p[0].toUpperCase(Locale.ROOT), target = p[1];
            Map<String, String> h = new LinkedHashMap<>();
            for (int i = 0; i < 100; i++) {
                String ln = readLine(in);
                if (ln == null || ln.isEmpty()) break;
                int c = ln.indexOf(':');
                if (c > 0) h.put(ln.substring(0, c).trim().toLowerCase(Locale.ROOT), ln.substring(c + 1).trim());
            }
            log(who + " " + method + " " + target);

            if (!authorized(h)) {
                send(out, 401, "text/plain; charset=utf-8", "Login required".getBytes(StandardCharsets.UTF_8), "Basic realm=\"Banana\", charset=\"UTF-8\"");
                return;
            }
            int q = target.indexOf('?');
            String rawPath = q >= 0 ? target.substring(0, q) : target;
            List<String> segs = segments(rawPath);
            if (segs == null) { send(out, 400, "text/plain; charset=utf-8", "Bad path".getBytes(StandardCharsets.UTF_8), null); return; }
            File base = base();
            File target0 = new File(base, join(segs));
            if (!inside(base, target0) || blocked(segs)) { send(out, 403, "text/plain; charset=utf-8", "Not shared".getBytes(StandardCharsets.UTF_8), null); return; }

            switch (method) {
                case "GET": case "HEAD": {
                    boolean head = method.equals("HEAD");
                    if (target0.isDirectory()) {
                        if (!rawPath.endsWith("/") && segs.size() > 0) {
                            send(out, 301, "text/plain; charset=utf-8", new byte[0], null, "Location: " + encodePath("/" + join(segs) + "/") + "\r\n");
                            return;
                        }
                        byte[] page = listing(target0, segs).getBytes(StandardCharsets.UTF_8);
                        send(out, 200, "text/html; charset=utf-8", page, null, "", head);
                    } else if (target0.isFile()) {
                        download(in, out, target0, h, head);
                    } else {
                        send(out, 404, "text/html; charset=utf-8", page("Not found", "<p>Not found: " + esc("/" + join(segs)) + "</p>").getBytes(StandardCharsets.UTF_8), null);
                    }
                    return;
                }
                case "PUT": {
                    if (segs.isEmpty() || target0.isDirectory()) { send(out, 400, "text/plain; charset=utf-8", "A file name is needed".getBytes(StandardCharsets.UTF_8), null); return; }
                    String cl = h.get("content-length");
                    if (cl == null) { send(out, 411, "text/plain; charset=utf-8", "Content-Length needed".getBytes(StandardCharsets.UTF_8), null); return; }
                    long len;
                    try { len = Long.parseLong(cl); } catch (NumberFormatException e) { len = -1; }
                    if (len < 0 || !target0.getParentFile().mkdirs() && !target0.getParentFile().isDirectory()) {
                        send(out, 500, "text/plain; charset=utf-8", "Cannot write there".getBytes(StandardCharsets.UTF_8), null);
                        return;
                    }
                    // (whole before it takes the name: a cut upload leaves the old file, or none)
                    File part = new File(target0.getParentFile(), "." + target0.getName() + ".part");
                    try (OutputStream f = new BufferedOutputStream(new FileOutputStream(part))) {
                        copyN(in, f, len);
                    }
                    if (!part.renameTo(target0)) { part.delete(); send(out, 500, "text/plain; charset=utf-8", "Cannot save".getBytes(StandardCharsets.UTF_8), null); return; }
                    log("put " + join(segs) + " (" + len + " bytes)");
                    send(out, 201, "text/plain; charset=utf-8", "Saved".getBytes(StandardCharsets.UTF_8), null);
                    return;
                }
                case "POST": {
                    if (!target0.isDirectory()) { send(out, 404, "text/plain; charset=utf-8", "Folder not found".getBytes(StandardCharsets.UTF_8), null); return; }
                    String ct = h.getOrDefault("content-type", "");
                    String cl = h.get("content-length");
                    if (!ct.toLowerCase(Locale.ROOT).startsWith("multipart/form-data") || cl == null) {
                        send(out, 400, "text/plain; charset=utf-8", "Use the upload form".getBytes(StandardCharsets.UTF_8), null);
                        return;
                    }
                    long len;
                    try { len = Long.parseLong(cl); } catch (NumberFormatException e) { len = -1; }
                    if (len < 0) { send(out, 400, "text/plain; charset=utf-8", "Bad size".getBytes(StandardCharsets.UTF_8), null); return; }
                    String boundary = boundaryOf(ct);
                    if (boundary == null) { send(out, 400, "text/plain; charset=utf-8", "Bad form".getBytes(StandardCharsets.UTF_8), null); return; }
                    File tmp = File.createTempFile("upload", ".tmp", Core.app.getCacheDir());
                    try {
                        try (OutputStream f = new BufferedOutputStream(new FileOutputStream(tmp))) { copyN(in, f, len); }
                        List<String> saved = receive(tmp, boundary, target0);
                        log("upload " + join(segs) + ": " + saved);
                        String loc = encodePath("/" + join(segs) + "/");
                        send(out, 303, "text/plain; charset=utf-8", new byte[0], null, "Location: " + loc + "\r\n");
                    } finally {
                        if (!tmp.delete()) tmp.deleteOnExit();
                    }
                    return;
                }
                default:
                    send(out, 405, "text/plain; charset=utf-8", "Method not allowed".getBytes(StandardCharsets.UTF_8), null, "Allow: GET, HEAD, PUT, POST\r\n");
            }
        } catch (Exception e) {
            Log.w(TAG, "fileserver: " + who, e);
            log("error " + who + ": " + e);
        }
    }

    // ---- login: the File sharing page's own ------------------------------------------------------------------------

    private static boolean authorized(Map<String, String> h) {
        String login = conf(new File(Core.data, "settings.conf"), "share_login", "password");
        if ("guest".equals(login)) return true;
        String user = conf(new File(Core.data, "accounts.conf"), "smb_user", "");
        String pass = conf(new File(Core.data, "accounts.conf"), "smb_password", "");
        if (user.isEmpty()) user = "banana";
        if (pass.isEmpty()) pass = "linux";
        String want = "Basic " + Base64.getEncoder().encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
        String got = h.get("authorization");
        if (got == null || !got.regionMatches(true, 0, "Basic ", 0, 6)) return false;
        // (a client that sent no charset: compare the decoded name and password)
        String got2 = got.substring(6).trim();
        byte[] gotBytes, wantBytes = Base64.getDecoder().decode(want.substring(6));
        try { gotBytes = Base64.getDecoder().decode(got2); } catch (IllegalArgumentException e) { return false; }
        return MessageDigest.isEqual(gotBytes, wantBytes);
    }

    // ---- paths -------------------------------------------------------------------------------------------------------

    /** the target's segments, percent-decoded (null: a bad escape, or something that can't be a name) */
    private static List<String> segments(String raw) {
        List<String> r = new ArrayList<>();
        for (String part : raw.split("/")) {
            if (part.isEmpty()) continue;
            String d = pctDecode(part);
            if (d == null || d.indexOf('/') >= 0 || d.indexOf('\\') >= 0 || d.indexOf('\0') >= 0 || d.equals(".") || d.equals("..")) return null;
            r.add(d);
        }
        return r;
    }

    private static String join(List<String> segs) {
        StringBuilder b = new StringBuilder();
        for (String s : segs) { if (b.length() > 0) b.append('/'); b.append(s); }
        return b.toString();
    }

    private static boolean inside(File base, File f) {
        try {
            String b = base.getCanonicalPath(), p = f.getCanonicalPath();
            return p.equals(b) || p.startsWith(b + File.separator);
        } catch (IOException e) { return false; }
    }

    private static boolean blocked(List<String> segs) {
        for (String s : segs) {
            if (s.toLowerCase(Locale.ROOT).startsWith("host_key")) return true;
            for (String x : SECRETS) if (s.equals(x)) return true;
        }
        return false;
    }

    private static String pctDecode(String s) {
        if (s.indexOf('%') < 0) return s;
        byte[] out = new byte[s.length()];
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                if (i + 2 >= s.length()) return null;
                int hi = Character.digit(s.charAt(i + 1), 16), lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) return null;
                out[n++] = (byte) ((hi << 4) | lo);
                i += 2;
            } else if (c < 0x80) {
                out[n++] = (byte) c;
            } else {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                if (n + b.length > out.length) out = Arrays.copyOf(out, out.length + b.length + 16);
                System.arraycopy(b, 0, out, n, b.length);
                n += b.length;
            }
        }
        return new String(out, 0, n, StandardCharsets.UTF_8);
    }

    private static String encodePath(String p) {
        StringBuilder b = new StringBuilder();
        for (byte x : p.getBytes(StandardCharsets.UTF_8)) {
            int c = x & 0xff;
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~' || c == '/')
                b.append((char) c);
            else
                b.append('%').append(String.format("%02X", c));
        }
        return b.toString();
    }

    // ---- the folder listing and the files --------------------------------------------------------------------------

    private static String listing(File dir, List<String> segs) {
        File[] all = dir.listFiles();
        List<File> files = all == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(all));
        files.sort(Comparator.<File>comparingInt(f -> f.isDirectory() ? 0 : 1).thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        String here = "/" + join(segs) + (segs.isEmpty() ? "" : "/");
        StringBuilder rows = new StringBuilder();
        if (!segs.isEmpty()) {
            String up = encodePath("/" + join(segs.subList(0, segs.size() - 1)) + "/");
            rows.append("<tr><td><a href=\"").append(up).append("\">..</a></td><td></td><td></td></tr>\n");
        }
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        for (File f : files) {
            String name = f.getName();
            // (hidden, and what the show hides)
            if (name.startsWith(".") || name.startsWith("host_key") || Arrays.asList(SECRETS).contains(name)) continue;
            String href = encodePath("/" + join(segs) + (segs.isEmpty() ? "" : "/") + name + (f.isDirectory() ? "/" : ""));
            rows.append("<tr><td>").append(f.isDirectory() ? "<b>" : "").append("<a href=\"").append(href).append("\">").append(esc(name + (f.isDirectory() ? "/" : ""))).append("</a>").append(f.isDirectory() ? "</b>" : "")
                .append("</td><td class=\"n\">").append(f.isDirectory() ? "" : size(f.length())).append("</td><td class=\"n\">").append(df.format(new Date(f.lastModified()))).append("</td></tr>\n");
        }
        return page("Banana · " + (segs.isEmpty() ? "/" : here),
            "<p class=\"path\">" + esc(here) + "</p>\n" +
            "<form method=\"post\" enctype=\"multipart/form-data\"><label>Upload to this folder: <input type=\"file\" name=\"file\" multiple></label> <button type=\"submit\">Upload</button></form>\n" +
            "<table>\n<tr><th>Name</th><th>Size</th><th>Changed</th></tr>\n" + rows + "</table>\n" +
            "<p class=\"hint\">Banana file sharing: http://&lt;address&gt;:" + PORT + "/ · the card's roms, saves, states and banana folder. Files over Wi-Fi; turn it off in Settings > Network > File sharing.</p>");
    }

    private static String page(String title, String body) {
        return "<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n" +
            "<title>" + esc(title) + "</title><style>" +
            "body{font:15px system-ui,sans-serif;margin:18px auto;max-width:900px;padding:0 14px;color:#1c1c1e;background:#fff}" +
            "h1{font-size:19px;margin:0 0 10px}.path{font-family:ui-monospace,monospace;color:#555;margin:0 0 12px}" +
            "table{border-collapse:collapse;width:100%}td,th{padding:6px 8px;border-bottom:1px solid #e5e5ea;text-align:left}" +
            "td.n{text-align:right;white-space:nowrap;font-variant-numeric:tabular-nums;color:#666;font-size:13px}" +
            "a{color:#0a58ca;text-decoration:none}a:hover{text-decoration:underline}" +
            "form{margin:0 0 14px;padding:10px;background:#f5f5f7;border-radius:8px}.hint{color:#888;font-size:12px;margin-top:18px}" +
            "@media(prefers-color-scheme:dark){body{background:#111;color:#e8e8ed}.path,td.n,.hint{color:#98989f}td,th{border-color:#2c2c2e}form{background:#1c1c1e}a{color:#6ea8fe}}" +
            "</style></head><body>\n<h1>" + esc(title) + "</h1>\n" + body + "\n</body></html>\n";
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String size(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.US, "%.1f KB", n / 1024.0);
        if (n < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", n / 1048576.0);
        return String.format(Locale.US, "%.2f GB", n / 1073741824.0);
    }

    private static String mime(String name) {
        int d = name.lastIndexOf('.');
        String e = d < 0 ? "" : name.substring(d + 1).toLowerCase(Locale.ROOT);
        switch (e) {
            case "jpg": case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "bmp": return "image/bmp";
            case "svg": return "image/svg+xml";
            case "mp4": case "m4v": return "video/mp4";
            case "webm": return "video/webm";
            case "mkv": return "video/x-matroska";
            case "mp3": return "audio/mpeg";
            case "ogg": case "oga": return "audio/ogg";
            case "wav": return "audio/wav";
            case "flac": return "audio/flac";
            case "txt": case "md": case "log": case "ini": case "cfg": case "conf": case "toml": case "tsv": case "csv": return "text/plain; charset=utf-8";
            case "xml": return "application/xml; charset=utf-8";
            case "json": return "application/json; charset=utf-8";
            case "html": case "htm": return "text/html; charset=utf-8";
            case "css": return "text/css; charset=utf-8";
            case "js": return "text/javascript; charset=utf-8";
            case "zip": return "application/zip";
            case "7z": return "application/x-7z-compressed";
            case "rar": return "application/vnd.rar";
            case "gz": return "application/gzip";
            case "pdf": return "application/pdf";
            default: return "application/octet-stream";
        }
    }

    private static void download(InputStream in, OutputStream out, File f, Map<String, String> h, boolean head) throws IOException {
        long len = f.length(), start = 0, end = len - 1;
        boolean partial = false;
        String range = h.get("range");
        if (range != null && range.startsWith("bytes=") && len > 0) {
            String r = range.substring(6).trim();
            int comma = r.indexOf(',');
            if (comma >= 0) r = r.substring(0, comma);
            int dash = r.indexOf('-');
            if (dash < 0) { send(out, 416, "text/plain", new byte[0], null, "Content-Range: bytes */" + len + "\r\n"); return; }
            try {
                String a = r.substring(0, dash).trim(), b = r.substring(dash + 1).trim();
                if (a.isEmpty()) {
                    long n = Long.parseLong(b);
                    start = Math.max(0, len - n);
                    end = len - 1;
                } else {
                    start = Long.parseLong(a);
                    end = b.isEmpty() ? len - 1 : Math.min(len - 1, Long.parseLong(b));
                }
            } catch (NumberFormatException e) { start = 0; end = -1; }
            if (start < 0 || start >= len || end < start) { send(out, 416, "text/plain", new byte[0], null, "Content-Range: bytes */" + len + "\r\n"); return; }
            partial = true;
        }
        StringBuilder hd = new StringBuilder();
        hd.append("Accept-Ranges: bytes\r\n");
        if (partial) hd.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
        long count = len == 0 ? 0 : end - start + 1;
        if (len == 0) { start = 0; count = 0; }
        String head0 = "HTTP/1.1 " + (partial ? "206 Partial Content" : "200 OK") + "\r\nContent-Type: " + mime(f.getName()) +
            "\r\nContent-Length: " + count + "\r\n" + hd + "Connection: close\r\nX-Content-Type-Options: nosniff\r\n\r\n";
        out.write(head0.getBytes(StandardCharsets.ISO_8859_1));
        if (!head && count > 0) {
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                raf.seek(start);
                byte[] buf = new byte[65536];
                long left = count;
                while (left > 0) {
                    int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n <= 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
            }
        }
        out.flush();
    }

    // ---- uploads ----------------------------------------------------------------------------------------------------

    /** the boundary of a multipart/form-data content type (null when there is none) */
    private static String boundaryOf(String ct) {
        for (String part : ct.split(";")) {
            String t = part.trim();
            if (t.toLowerCase(Locale.ROOT).startsWith("boundary=")) {
                String b = t.substring(9).trim();
                if (b.length() >= 2 && b.startsWith("\"") && b.endsWith("\"")) b = b.substring(1, b.length() - 1);
                return b.isEmpty() ? null : b;
            }
        }
        return null;
    }

    /** the files of a multipart form saved in tmp, written into dir; the names saved */
    private static List<String> receive(File tmp, String boundary, File dir) throws IOException {
        List<String> saved = new ArrayList<>();
        byte[] dash = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        byte[] crlf2 = { '\r', '\n', '\r', '\n' };
        byte[] sep = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        try (RandomAccessFile raf = new RandomAccessFile(tmp, "r")) {
            long len = raf.length();
            long at = indexOf(raf, dash, 0, len);
            while (at >= 0) {
                long after = at + dash.length;
                if (after + 2 <= len) {
                    raf.seek(after);
                    int a = raf.read(), b = raf.read();
                    if (a == '-' && b == '-') break;	// (the closing boundary)
                }
                after += 2;	// (CRLF after the boundary)
                long hdrEnd = indexOf(raf, crlf2, after, len);
                if (hdrEnd < 0) break;
                byte[] hdrBytes = new byte[(int) Math.min(MAX_HEADER, hdrEnd - after)];
                raf.seek(after);
                raf.readFully(hdrBytes);
                String hdr = new String(hdrBytes, StandardCharsets.UTF_8);
                long contentStart = hdrEnd + 4;
                long next = indexOf(raf, sep, contentStart, len);
                long contentEnd = next < 0 ? len : next;
                String filename = null;
                for (String ln : hdr.split("\r\n")) {
                    String low = ln.toLowerCase(Locale.ROOT);
                    if (low.startsWith("content-disposition:")) {
                        int fi = low.indexOf("filename=");
                        if (fi >= 0) {
                            String v = ln.substring(fi + 9).trim();
                            int semi = v.indexOf(';');
                            if (semi >= 0) v = v.substring(0, semi).trim();
                            if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) v = v.substring(1, v.length() - 1).replace("\\\"", "\"");
                            filename = v;
                        }
                    }
                }
                if (filename != null && !filename.isEmpty()) {
                    // (a browser may send a path: keep the name only; no hidden or secret names, no escapes)
                    int sl = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
                    if (sl >= 0) filename = filename.substring(sl + 1);
                    filename = filename.trim();
                    if (!filename.isEmpty() && !filename.equals(".") && !filename.equals("..") && !filename.startsWith(".") && !filename.startsWith("host_key")
                        && !Arrays.asList(SECRETS).contains(filename) && inside(base(), new File(dir, filename))) {
                        File dest = new File(dir, filename);
                        copyRange(raf, contentStart, contentEnd, dest);
                        saved.add(filename);
                    }
                }
                if (next < 0) break;
                at = next + 2;
            }
        }
        return saved;
    }

    /** the first offset of needle in [from, len) (the file read in chunks of 256 KB, overlaps kept) */
    private static long indexOf(RandomAccessFile raf, byte[] needle, long from, long len) throws IOException {
        if (needle.length == 0 || from < 0) return -1;
        int chunk = 262144;
        byte[] buf = new byte[chunk + needle.length];
        long pos = from;
        while (pos < len) {
            raf.seek(pos);
            int n = raf.read(buf, 0, (int) Math.min(chunk + needle.length - 1, len - pos));
            if (n <= 0) return -1;
            int lim = Math.min(n, chunk);
            outer:
            for (int i = 0; i < lim; i++) {
                if (buf[i] != needle[0]) continue;
                for (int j = 1; j < needle.length; j++) {
                    if (i + j >= n) break outer;
                    if (buf[i + j] != needle[j]) continue outer;
                }
                return pos + i;
            }
            // (the last chunk is covered whole; a match starting in the overlap was found above)
            long step = Math.min(chunk, Math.max(1, n - needle.length + 1));
            if (step <= 0) return -1;
            pos += step;
        }
        return -1;
    }

    private static void copyRange(RandomAccessFile raf, long start, long end, File dest) throws IOException {
        raf.seek(start);
        try (OutputStream f = new BufferedOutputStream(new FileOutputStream(dest))) {
            byte[] buf = new byte[65536];
            long left = end - start;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) break;
                f.write(buf, 0, n);
                left -= n;
            }
        }
    }

    // ---- bytes and settings -----------------------------------------------------------------------------------------

    private static String readLine(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < MAX_HEADER; i++) {
            int c = in.read();
            if (c < 0) return b.length() == 0 ? null : b.toString();
            if (c == '\n') return b.toString().endsWith("\r") ? b.substring(0, b.length() - 1) : b.toString();
            b.append((char) c);
        }
        return null;
    }

    /** n bytes from in, exactly (the request's body) */
    private static void copyN(InputStream in, OutputStream out, long n) throws IOException {
        byte[] buf = new byte[65536];
        long left = n;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) throw new IOException("body ended early");
            out.write(buf, 0, r);
            left -= r;
        }
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String wwwAuth) throws IOException {
        send(out, code, type, body, wwwAuth, "", false);
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String wwwAuth, String extra) throws IOException {
        send(out, code, type, body, wwwAuth, extra, false);
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String wwwAuth, String extra, boolean headOnly) throws IOException {
        String text = code == 200 ? "OK" : code == 201 ? "Created" : code == 301 ? "Moved Permanently" : code == 303 ? "See Other"
            : code == 400 ? "Bad Request" : code == 401 ? "Unauthorized" : code == 403 ? "Forbidden" : code == 404 ? "Not Found"
            : code == 405 ? "Method Not Allowed" : code == 411 ? "Length Required" : code == 416 ? "Range Not Satisfiable" : code == 500 ? "Internal Server Error" : "Error";
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(text).append("\r\nContent-Type: ").append(type)
            .append("\r\nContent-Length: ").append(body.length).append("\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n");
        if (wwwAuth != null) h.append("WWW-Authenticate: ").append(wwwAuth).append("\r\n");
        h.append(extra).append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!headOnly && body.length > 0) out.write(body);
        out.flush();
    }

    /** a settings.conf or accounts.conf value: the last "key = value" / "key=value" line, trimmed */
    private static String conf(File f, String key, String def) {
        String r = def;
        if (f == null || !f.isFile()) return r;
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(f))) {
            StringBuilder ln = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') { r = confLine(ln.toString(), key, r); ln.setLength(0); }
                else if (c != '\r') ln.append((char) c);
            }
            if (ln.length() > 0) r = confLine(ln.toString(), key, r);
        } catch (IOException ignored) { }
        return r;
    }

    private static String confLine(String ln, String key, String r) {
        String t = ln.trim();
        if (t.isEmpty() || t.startsWith("#")) return r;
        int eq = t.indexOf('=');
        if (eq <= 0) return r;
        if (t.substring(0, eq).trim().equals(key)) return t.substring(eq + 1).trim();
        return r;
    }

    private static void log(String s) {
        try {
            if (Core.data == null) return;
            File dir = new File(Core.data, "logs");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File f = new File(dir, "fileserver.log");
            if (f.length() > 256 * 1024) {
                File old = new File(dir, "fileserver.log.1");
                if (!f.renameTo(old)) f.delete();
            }
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            try (OutputStream o = new FileOutputStream(f, true)) {
                o.write((ts + " " + s + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) { }
    }
}
