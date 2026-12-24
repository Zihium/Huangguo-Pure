package com.huangguo.pure;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.net.wifi.WifiManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 极简局域网 HTTP 文件服务器（支持 Range 断点/进度拖动，含 content:// MediaStore 文件），
 * 只暴露显式注册过的缓存文件（带随机 token 路径），供 DLNA 电视直接拉取手机已下载剧集。
 */
public final class LanCastServer {

    private static final class Entry {
        String token;
        String storedUri;
        String mime;
        String name;
    }

    private static LanCastServer instance;

    private final Context app;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();
    private ServerSocket server;
    private ExecutorService pool;
    private Thread acceptThread;
    private volatile boolean running = false;

    private LanCastServer(Context ctx) {
        this.app = ctx.getApplicationContext();
    }

    public static synchronized LanCastServer get(Context c) {
        if (instance == null) instance = new LanCastServer(c);
        if (!instance.running) instance.startServer();
        return instance;
    }

    public static synchronized void stopGlobal() {
        if (instance != null) {
            instance.stopServer();
            instance = null;
        }
    }

    private void startServer() {
        try {
            server = new ServerSocket(0);
            pool = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "lan-cast-io");
                t.setDaemon(true);
                return t;
            });
            running = true;
            acceptThread = new Thread(this::acceptLoop, "lan-cast-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (Throwable t) {
            running = false;
            closeQuietly(server);
        }
    }

    public boolean isRunning() {
        return running;
    }

    /** 注册一个本地缓存（content:// 或路径），返回电视可访问的局域网 http 地址 */
    public synchronized String register(Context c, String storedUri, String titleHint) {
        if (!running || server == null || storedUri == null || storedUri.isEmpty()) return "";
        String resolved = MediaSave.resolvePlayable(app, storedUri);
        if (resolved == null) resolved = storedUri;
        Entry e = new Entry();
        e.token = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        e.storedUri = resolved;
        boolean ts = resolved.toLowerCase(Locale.ROOT).contains(".ts") || MediaSave.isTs(app, resolved);
        e.mime = ts ? "video/mp2t" : "video/mp4";
        String ext = ts ? ".ts" : ".mp4";
        e.name = safeName(titleHint) + ext;
        entries.put(e.token, e);

        String ip = localIpv4(app);
        if (ip == null || ip.isEmpty()) {
            entries.remove(e.token);
            return "";
        }
        return "http://" + ip + ":" + server.getLocalPort() + "/v/" + e.token + "/" + e.name;
    }

    public synchronized void stopServer() {
        running = false;
        closeQuietly(server);
        server = null;
        entries.clear();
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private static String safeName(String s) {
        if (s == null) return "video";
        String r = s.replaceAll("[^\\w\\u4e00-\\u9fa5-]", "_");
        return r.isEmpty() ? "video" : r;
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket s = server.accept();
                s.setSoTimeout(15_000);
                pool.execute(() -> serve(s));
            } catch (IOException e) {
                if (!running) break;
            } catch (Throwable ignored) {
            }
        }
    }

    private void serve(Socket s) {
        OutputStream out = null;
        StreamBox box = null;
        try {
            InputStream in = s.getInputStream();
            out = s.getOutputStream();
            String first = readLine(in);
            if (first == null || first.isEmpty()) return;
            String[] parts = first.split(" ");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.ROOT) : "GET";
            String path = parts.length > 1 ? parts[1] : "/";

            String range = null;
            String line;
            int guard = 0;
            while ((line = readLine(in)) != null && !line.isEmpty() && guard++ < 64) {
                String low = line.toLowerCase(Locale.ROOT);
                if (low.startsWith("range:")) range = line.substring(6).trim();
            }

            if ("/ping".equals(path)) {
                writeHead(out, 200, "OK", "text/plain; charset=utf-8", 4, null, null, false);
                if (!"HEAD".equals(method)) out.write("pong".getBytes("UTF-8"));
                out.flush();
                return;
            }

            Entry e = null;
            String[] segs = path.split("/");
            for (int i = 0; i < segs.length; i++) {
                if ("v".equals(segs[i]) && i + 1 < segs.length) {
                    e = entries.get(segs[i + 1]);
                    break;
                }
            }
            if (e == null) {
                writeSimple(out, 404, "Not Found");
                return;
            }

            box = openStream(app, e.storedUri);
            if (box == null) {
                writeSimple(out, 404, "File Missing");
                return;
            }

            long total = box.length;
            long start = 0L;
            long end = total - 1;
            boolean partial = false;
            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring(6).trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    try {
                        String a = spec.substring(0, dash).trim();
                        String b = spec.substring(dash + 1).trim();
                        if (!a.isEmpty()) {
                            start = Long.parseLong(a);
                            if (!b.isEmpty()) end = Math.min(total - 1, Long.parseLong(b));
                        } else if (!b.isEmpty()) {
                            long tail = Long.parseLong(b);
                            start = Math.max(0L, total - tail);
                        }
                        if (start >= 0 && start < total) partial = true;
                        else start = 0;
                    } catch (Exception ignored) {
                        start = 0;
                        end = total - 1;
                        partial = false;
                    }
                }
            }
            if (end < start) end = total - 1;
            long count = Math.max(0L, end - start + 1);

            box.seek(start);
            writeHead(out, partial ? 206 : 200, partial ? "Partial Content" : "OK",
                    e.mime, count, partial ? new long[]{start, end, total} : null, range, true);
            if (!"HEAD".equals(method)) {
                byte[] buf = new byte[64 * 1024];
                long left = count;
                while (left > 0) {
                    int n = box.in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            if (box != null) box.close();
            try {
                if (out != null) out.close();
            } catch (Throwable ignored) {
            }
            try {
                s.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeSimple(OutputStream out, int code, String status) throws IOException {
        byte[] body = status.getBytes("UTF-8");
        writeHead(out, code, status, "text/plain; charset=utf-8", body.length, null, null, true);
        out.write(body);
        out.flush();
    }

    private static void writeHead(OutputStream out, int code, String status, String mime,
                                  long len, long[] rangeTriple, String rangeHdr, boolean extra)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ').append(status).append("\r\n");
        sb.append("Content-Type: ").append(mime).append("\r\n");
        sb.append("Content-Length: ").append(len).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        if (rangeTriple != null) {
            sb.append("Content-Range: bytes ").append(rangeTriple[0]).append('-')
                    .append(rangeTriple[1]).append('/').append(rangeTriple[2]).append("\r\n");
        }
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes("ISO-8859-1"));
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder(128);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 2048) break;
        }
        if (c == -1 && sb.length() == 0) return null;
        return sb.toString();
    }

    private static final class StreamBox {
        InputStream in;
        long length;
        long offset;
        AssetFileDescriptor afd;

        void seek(long pos) {
            try {
                if (in instanceof FileInputStream) {
                    ((FileInputStream) in).getChannel().position(offset + Math.max(0L, pos));
                } else {
                    long rem = offset + Math.max(0L, pos);
                    while (rem > 0) {
                        long sk = in.skip(rem);
                        if (sk <= 0) {
                            if (in.read() < 0) break;
                            sk = 1;
                        }
                        rem -= sk;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        void close() {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
            try {
                if (afd != null) afd.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static StreamBox openStream(Context c, String stored) {
        String uriStr = MediaSave.resolvePlayable(c, stored);
        if (uriStr == null) uriStr = stored;
        try {
            StreamBox b = new StreamBox();
            if (uriStr.startsWith("content://")) {
                Uri u = Uri.parse(uriStr);
                b.afd = c.getContentResolver().openAssetFileDescriptor(u, "r");
                if (b.afd == null) return null;
                b.length = b.afd.getLength();
                b.offset = Math.max(0L, b.afd.getStartOffset());
                b.in = new FileInputStream(b.afd.getFileDescriptor());
                if (b.length <= 0) b.length = MediaSave.sizeOf(c, stored);
            } else {
                String p = uriStr.startsWith("file://") ? Uri.parse(uriStr).getPath() : uriStr;
                File f = new File(p);
                if (!f.isFile()) return null;
                b.length = f.length();
                b.in = new FileInputStream(f);
            }
            return b.length > 0 ? b : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取本机局域网 IPv4 地址（优先 Wi-Fi，其次非回环 site-local 网卡） */
    public static String localIpv4(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                android.net.wifi.WifiInfo info = wm.getConnectionInfo();
                if (info != null) {
                    int ip = info.getIpAddress();
                    if (ip != 0) {
                        return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "."
                                + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress() && a.isSiteLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void closeQuietly(java.io.Closeable c) {
        try {
            if (c != null) c.close();
        } catch (Throwable ignored) {
        }
    }
}
