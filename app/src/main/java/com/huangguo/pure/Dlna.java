package com.huangguo.pure;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DLNA / UPnP AVTransport 客户端：SSDP 发现 + 播放控制 + 音量 + 进度。
 *
 * 兼容性做法：
 *  1. 发现阶段同时用 MediaRenderer、AVTransport、upnp:rootdevice 三个 ST 搜，
 *     小米电视、部分盒子只对 rootdevice 有响应；
 *  2. 设备描述里可能有好几个 service（AVTransport / RenderingControl /
 *     ConnectionManager），逐个按 serviceType 精确取各自的 controlURL；
 *  3. SOAP 失败时把响应体也读出来，方便 UI 上给一句人话的错误。
 */
public final class Dlna {

    public static class Device {
        public String name = "";
        public String location = "";
        /** AVTransport 的 controlURL */
        public String controlUrl = "";
        /** RenderingControl 的 controlURL（音量），可能为空 */
        public String renderingUrl = "";
        /** 设备描述里的 manufacturer，用来显示「小米电视」之类 */
        public String vendor = "";

        public String label() {
            if (vendor == null || vendor.isEmpty()) return name;
            if (name.toLowerCase(Locale.US).contains(vendor.toLowerCase(Locale.US))) return name;
            return name + " · " + vendor;
        }
    }

    public interface Cb {
        void onFound(List<Device> list, boolean done);
    }

    /** 传输状态，取值与 UPnP AVTransport 的 TransportState 一致 */
    public static final String PLAYING = "PLAYING";
    public static final String PAUSED = "PAUSED_PLAYBACK";
    public static final String STOPPED = "STOPPED";

    private Dlna() {
    }

    // ---------------------------------------------------------------- 发现

    /**
     * 发现同一 Wi-Fi 下的投屏设备。
     *
     * Android 默认丢弃 239.255.255.250 的组播包，必须拿 MulticastLock 临时放开，
     * receive 才能等到设备的 SSDP 响应 —— 这是「搜不到设备」最常见的原因。
     */
    public static void discover(final Context ctx, final Cb cb) {
        new Thread(() -> {
            final List<Device> out = new ArrayList<>();
            final Set<String> seen = new HashSet<>();
            WifiManager.MulticastLock mlock = null;
            DatagramSocket sock = null;
            try {
                try {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        mlock = wm.createMulticastLock("hg_dlna");
                        mlock.setReferenceCounted(false);
                        mlock.acquire();
                    }
                } catch (Throwable ignored) {
                }

                sock = new DatagramSocket();
                sock.setSoTimeout(800);
                // 三个 ST 都发一遍：小米电视 / 部分盒子只回 rootdevice，
                // 只搜 MediaRenderer 会漏掉它们
                String[] sts = {
                        "urn:schemas-upnp-org:device:MediaRenderer:1",
                        "urn:schemas-upnp-org:service:AVTransport:1",
                        "upnp:rootdevice"
                };
                for (String st : sts) {
                    String msg = "M-SEARCH * HTTP/1.1\r\n"
                            + "HOST: 239.255.255.250:1900\r\n"
                            + "MAN: \"ssdp:discover\"\r\n"
                            + "MX: 3\r\n"
                            + "ST: " + st + "\r\n\r\n";
                    byte[] data = msg.getBytes();
                    try {
                        sock.send(new DatagramPacket(data, data.length,
                                InetAddress.getByName("239.255.255.250"), 1900));
                    } catch (Throwable ignored) {
                    }
                }

                long end = System.currentTimeMillis() + 4500L;
                long resendAt = System.currentTimeMillis() + 1200L;
                byte[] buf = new byte[8192];
                while (System.currentTimeMillis() < end) {
                    if (System.currentTimeMillis() > resendAt) {
                        resendAt = Long.MAX_VALUE;
                        try {
                            String again = "M-SEARCH * HTTP/1.1\r\n"
                                    + "HOST: 239.255.255.250:1900\r\n"
                                    + "MAN: \"ssdp:discover\"\r\n"
                                    + "MX: 2\r\n"
                                    + "ST: ssdp:all\r\n\r\n";
                            byte[] d2 = again.getBytes();
                            sock.send(new DatagramPacket(d2, d2.length,
                                    InetAddress.getByName("239.255.255.250"), 1900));
                        } catch (Throwable ignored) {
                        }
                    }
                    DatagramPacket r = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(r);
                    } catch (SocketTimeoutException te) {
                        continue;
                    } catch (Throwable te) {
                        break;
                    }
                    String resp = new String(r.getData(), 0, r.getLength(), "UTF-8");
                    String loc = header(resp, "LOCATION");
                    android.util.Log.i("HgCast", "SSDP from " + r.getAddress().getHostAddress()
                            + "  LOCATION=" + loc);
                    if (loc == null || loc.isEmpty() || seen.contains(loc)) continue;
                    seen.add(loc);
                    Device d = describe(loc);
                    android.util.Log.i("HgCast", "describe " + loc + " -> "
                            + (d == null ? "null" : d.name + " ctrl=" + d.controlUrl));
                    if (d == null || d.controlUrl == null || d.controlUrl.isEmpty()) continue;
                    boolean dup = false;
                    for (Device exist : out) {
                        if (exist.controlUrl.equals(d.controlUrl)) {
                            dup = true;
                            break;
                        }
                    }
                    if (dup) continue;
                    out.add(d);
                    cb.onFound(new ArrayList<>(out), false);
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (sock != null) sock.close();
                } catch (Throwable ignored) {
                }
                try {
                    if (mlock != null && mlock.isHeld()) mlock.release();
                } catch (Throwable ignored) {
                }
            }
            cb.onFound(out, true);
        }, "dlna-discover").start();
    }

    private static String header(String resp, String key) {
        for (String line : resp.split("\r\n")) {
            int i = line.indexOf(':');
            if (i <= 0) continue;
            if (line.substring(0, i).trim().equalsIgnoreCase(key)) {
                return line.substring(i + 1).trim();
            }
        }
        return null;
    }

    private static Device describe(String location) {
        try {
            String xml = fetch(location, 4000);
            if (xml == null) return null;
            Device d = new Device();
            d.location = location;
            d.name = pick(xml, "friendlyName");
            if (d.name.isEmpty()) d.name = "DLNA 设备";
            d.vendor = pick(xml, "manufacturer");
            d.controlUrl = serviceUrl(xml, location, "AVTransport");
            d.renderingUrl = serviceUrl(xml, location, "RenderingControl");
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 设备描述里通常有多个 service，每个都有自己的 controlURL。
     * 按 serviceType 里的关键字找对应的那个，取不到再退回第一个。
     */
    private static String serviceUrl(String xml, String location, String serviceKey) {
        Matcher sm = Pattern.compile("<service>(.*?)</service>",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(xml);
        String key = serviceKey.toLowerCase(Locale.US);
        while (sm.find()) {
            String s = sm.group(1);
            if (s.toLowerCase(Locale.US).contains(key)) {
                String c = pick(s, "controlURL");
                if (c != null && !c.isEmpty()) return absoluteUrl(location, c);
            }
        }
        if ("AVTransport".equals(serviceKey)) {
            String c = pick(xml, "controlURL");
            if (c != null && !c.isEmpty()) return absoluteUrl(location, c);
        }
        return "";
    }

    private static String absoluteUrl(String location, String path) {
        try {
            if (path.startsWith("http")) return path;
            URL base = new URL(location);
            String prefix = base.getProtocol() + "://" + base.getHost()
                    + (base.getPort() > 0 ? ":" + base.getPort() : "");
            return path.startsWith("/") ? prefix + path : prefix + "/" + path;
        } catch (Throwable t) {
            return path;
        }
    }

    private static String pick(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + "[^>]*>(.*?)</" + tag + ">",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String fetch(String urlStr, int timeout) {
        HttpURLConnection c = null;
        try {
            URL url = new URL(urlStr);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", "Android/1.0 UPnP/1.1 Huangguo/1.0");
            c.setRequestProperty("Connection", "close");
            if (c.getResponseCode() != 200) {
                android.util.Log.w("HgCast", "fetch " + urlStr + " -> HTTP " + c.getResponseCode());
                return null;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            return sb.toString();
        } catch (Throwable t) {
            android.util.Log.w("HgCast", "fetch " + urlStr + " failed: " + t);
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------------------------------------------------------------- 播放控制

    public static boolean setUri(Device dev, String url, String title) {
        return setUri(dev, url, title, "application/vnd.apple.mpegurl");
    }

    public static boolean setUri(Device dev, String url, String title, String mime) {
        String proto = (mime == null || mime.isEmpty())
                ? "application/vnd.apple.mpegurl" : mime;
        String meta = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
                + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                + "<dc:title>" + escape(title) + "</dc:title>"
                + "<upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"http-get:*:" + proto + ":*\">"
                + escape(url) + "</res></item></DIDL-Lite>";
        return soap(dev.controlUrl, "SetAVTransportURI",
                "<InstanceID>0</InstanceID><CurrentURI>" + escape(url)
                        + "</CurrentURI><CurrentURIMetaData>" + escape(meta)
                        + "</CurrentURIMetaData>");
    }

    public static boolean play(Device dev) {
        return soap(dev.controlUrl, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>");
    }

    public static boolean pause(Device dev) {
        return soap(dev.controlUrl, "Pause", "<InstanceID>0</InstanceID>");
    }

    public static boolean stop(Device dev) {
        return soap(dev.controlUrl, "Stop", "<InstanceID>0</InstanceID>");
    }

    /** 跳到某个秒数 */
    public static boolean seek(Device dev, long seconds) {
        return soap(dev.controlUrl, "Seek",
                "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>"
                        + hhmmss(seconds) + "</Target>");
    }

    /** 取播放状态：PLAYING / PAUSED_PLAYBACK / STOPPED / ... */
    public static String transportState(Device dev) {
        String resp = soapRaw(dev.controlUrl, "GetTransportInfo", "<InstanceID>0</InstanceID>");
        if (resp == null) return "";
        return pick(resp, "CurrentTransportState");
    }

    /** 取进度：返回 {当前位置秒, 总时长秒}，失败返回 null */
    public static long[] position(Device dev) {
        String resp = soapRaw(dev.controlUrl, "GetPositionInfo", "<InstanceID>0</InstanceID>");
        if (resp == null) return null;
        String cur = pick(resp, "RelTime");
        String dur = pick(resp, "TrackDuration");
        if (cur.isEmpty() && dur.isEmpty()) return null;
        long total = parseTime(dur);
        if (total <= 0) {
            // 不少电视的 TrackDuration 直接给 00:00:00，时长藏在 GetMediaInfo 里
            String mi = soapRaw(dev.controlUrl, "GetMediaInfo", "<InstanceID>0</InstanceID>");
            if (mi != null) total = parseTime(pick(mi, "MediaDuration"));
        }
        return new long[]{parseTime(cur), total};
    }

    /** 取音量 0–100，失败返回 -1 */
    public static int volume(Device dev) {
        if (dev.renderingUrl == null || dev.renderingUrl.isEmpty()) return -1;
        String resp = soapRaw(dev.renderingUrl, "GetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel>");
        if (resp == null) return -1;
        String v = pick(resp, "CurrentVolume");
        try {
            return Integer.parseInt(v.trim());
        } catch (Throwable t) {
            return -1;
        }
    }

    public static boolean setVolume(Device dev, int vol) {
        if (dev.renderingUrl == null || dev.renderingUrl.isEmpty()) return false;
        return soap(dev.renderingUrl, "SetVolume",
                "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>"
                        + Math.max(0, Math.min(100, vol)) + "</DesiredVolume>");
    }

    /** 投屏结束：先 Stop 再把 URI 清空，部分电视会因此回到待机/主页 */
    public static void shutdown(Device dev) {
        if (dev == null) return;
        new Thread(() -> {
            try {
                stop(dev);
                Thread.sleep(250);
                soap(dev.controlUrl, "SetAVTransportURI",
                        "<InstanceID>0</InstanceID><CurrentURI></CurrentURI>"
                                + "<CurrentURIMetaData></CurrentURIMetaData>");
            } catch (Throwable ignored) {
            }
        }, "dlna-stop").start();
    }

    // ---------------------------------------------------------------- SOAP

    private static boolean soap(String controlUrl, String action, String body) {
        return soapRaw(controlUrl, action, body) != null;
    }

    /** 发一条 SOAP 命令，返回响应 XML；失败返回 null */
    private static String soapRaw(String controlUrl, String action, String body) {
        HttpURLConnection c = null;
        try {
            String service = action.startsWith("GetVolume") || action.startsWith("SetVolume")
                    ? "urn:schemas-upnp-org:service:RenderingControl:1"
                    : "urn:schemas-upnp-org:service:AVTransport:1";
            String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                    + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                    + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                    + "<u:" + action + " xmlns:u=\"" + service + "\">"
                    + body + "</u:" + action + "></s:Body></s:Envelope>";
            c = (HttpURLConnection) new URL(controlUrl).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(3500);
            c.setReadTimeout(3500);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION", "\"" + service + "#" + action + "\"");
            byte[] out = envelope.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(out.length);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            java.io.InputStream is = code >= 200 && code < 300
                    ? c.getInputStream() : c.getErrorStream();
            if (is == null) return code >= 200 && code < 300 ? "" : null;
            BufferedReader r = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return code >= 200 && code < 300 ? sb.toString() : null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---------------------------------------------------------------- 工具

    private static String hhmmss(long sec) {
        long s = Math.max(0, sec);
        return String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    private static long parseTime(String t) {
        if (t == null || t.isEmpty()) return 0L;
        try {
            String[] p = t.trim().split(":");
            if (p.length == 3) {
                return Long.parseLong(p[0]) * 3600 + Long.parseLong(p[1]) * 60
                        + (long) Double.parseDouble(p[2]);
            }
            if (p.length == 2) {
                return Long.parseLong(p[0]) * 60 + (long) Double.parseDouble(p[1]);
            }
            return (long) Double.parseDouble(p[0]);
        } catch (Throwable e) {
            return 0L;
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
