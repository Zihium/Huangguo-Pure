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
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 极简 DLNA/UPnP AVTransport 客户端：SSDP 发现 + SetAVTransportURI + Play */
public final class Dlna {

    public static class Device {
        public String name = "";
        public String location = "";
        public String controlUrl = "";
    }

    public interface Cb {
        void onFound(List<Device> list, boolean done);
    }

    private Dlna() {
    }

    /**
     * 发现同一 Wi-Fi 下的 DLNA 投屏设备。
     *
     * 之前收不到设备，根因是没拿组播锁：Android 默认丢弃 239.255.255.250 的组播包，
     * 必须用 WifiManager.MulticastLock 临时放开，receive 才能等到设备的 SSDP 响应。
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

                String msg = "M-SEARCH * HTTP/1.1\r\n"
                        + "HOST: 239.255.255.250:1900\r\n"
                        + "MAN: \"ssdp:discover\"\r\n"
                        + "MX: 3\r\n"
                        + "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
                sock = new DatagramSocket();
                sock.setSoTimeout(1000);
                byte[] data = msg.getBytes();
                sock.send(new DatagramPacket(data, data.length,
                        InetAddress.getByName("239.255.255.250"), 1900));
                // 隔 1 秒再补一发：部分路由器会丢第一个组播包
                try {
                    Thread.sleep(1000);
                    sock.send(new DatagramPacket(data, data.length,
                            InetAddress.getByName("239.255.255.250"), 1900));
                } catch (Throwable ignored) {
                }

                long end = System.currentTimeMillis() + 4000L;
                byte[] buf = new byte[8192];
                while (System.currentTimeMillis() < end) {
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
                    if (loc == null || loc.isEmpty() || seen.contains(loc)) continue;
                    seen.add(loc);
                    Device d = describe(loc);
                    if (d == null || d.controlUrl == null || d.controlUrl.isEmpty()) continue;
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
            String ctrl = avTransportControlUrl(xml);
            if (ctrl != null && !ctrl.isEmpty()) {
                d.controlUrl = absoluteUrl(location, ctrl);
            }
            return d;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 设备描述里通常有多个 service（AVTransport / RenderingControl / ConnectionManager），
     * 每个都有各自的 controlURL。之前取第一个 controlURL，很可能取成了别的 service，
     * SOAP 发过去不认。这里专门找 serviceType 含 AVTransport 的那个。
     */
    private static String avTransportControlUrl(String xml) {
        Matcher sm = Pattern.compile("<service>(.*?)</service>",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(xml);
        while (sm.find()) {
            String s = sm.group(1);
            if (s.toLowerCase(java.util.Locale.US).contains("avtransport")) {
                String c = pick(s, "controlURL");
                if (c != null && !c.isEmpty()) return c;
            }
        }
        return pick(xml, "controlURL");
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
            c.setRequestProperty("User-Agent", "Android/1.0 UPnP/1.1 Huangguo/1.0");
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 把当前地址推给电视并开始播放 */
    public static void play(final Device dev, final String url, final String title) {
        new Thread(() -> {
            try {
                String meta = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
                        + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                        + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                        + "<item id=\"0\" parentID=\"-1\" restricted=\"1\">"
                        + "<dc:title>" + escape(title) + "</dc:title>"
                        + "<upnp:class>object.item.videoItem</upnp:class>"
                        + "<res protocolInfo=\"http-get:*:application/vnd.apple.mpegurl:*\">"
                        + escape(url) + "</res></item></DIDL-Lite>";
                boolean ok = soap(dev.controlUrl, "SetAVTransportURI",
                        "<InstanceID>0</InstanceID><CurrentURI>" + escape(url)
                                + "</CurrentURI><CurrentURIMetaData>" + escape(meta)
                                + "</CurrentURIMetaData>");
                if (!ok) return;
                Thread.sleep(400);
                soap(dev.controlUrl, "Play",
                        "<InstanceID>0</InstanceID><Speed>1</Speed>");
            } catch (Throwable ignored) {
            }
        }, "dlna-play").start();
    }

    private static boolean soap(String controlUrl, String action, String body) {
        HttpURLConnection c = null;
        try {
            String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                    + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                    + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                    + "<u:" + action + " xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
                    + body + "</u:" + action + "></s:Body></s:Envelope>";
            c = (HttpURLConnection) new URL(controlUrl).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
            c.setRequestProperty("SOAPACTION",
                    "\"urn:schemas-upnp-org:service:AVTransport:1#" + action + "\"");
            byte[] out = envelope.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(out.length);
            OutputStream os = c.getOutputStream();
            os.write(out);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            // 读掉响应体，确保请求完整结束；部分设备不读完会当请求失败
            java.io.InputStream is = c.getInputStream();
            byte[] tmp = new byte[512];
            while (is.read(tmp) > 0) {
            }
            is.close();
            return code >= 200 && code < 300;
        } catch (Throwable t) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}

