package com.huangguo.pure;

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

    public static void discover(final Cb cb) {
        new Thread(() -> {
            final List<Device> out = new ArrayList<>();
            final Set<String> seen = new HashSet<>();
            DatagramSocket sock = null;
            try {
                String msg = "M-SEARCH * HTTP/1.1\r\n"
                        + "HOST: 239.255.255.250:1900\r\n"
                        + "MAN: \"ssdp:discover\"\r\n"
                        + "MX: 2\r\n"
                        + "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n";
                sock = new DatagramSocket();
                sock.setSoTimeout(900);
                byte[] data = msg.getBytes();
                sock.send(new DatagramPacket(data, data.length,
                        InetAddress.getByName("239.255.255.250"), 1900));
                long end = System.currentTimeMillis() + 3500L;
                byte[] buf = new byte[8192];
                while (System.currentTimeMillis() < end) {
                    DatagramPacket r = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(r);
                    } catch (SocketTimeoutException te) {
                        continue;
                    }
                    String resp = new String(r.getData(), 0, r.getLength());
                    String loc = header(resp, "LOCATION");
                    if (loc == null || seen.contains(loc)) continue;
                    seen.add(loc);
                    Device d = describe(loc);
                    if (d == null || d.controlUrl.isEmpty()) continue;
                    out.add(d);
                    cb.onFound(new ArrayList<>(out), false);
                }
            } catch (Throwable ignored) {
            } finally {
                if (sock != null) sock.close();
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
            String ctrl = pick(xml, "controlURL");
            if (d.name.isEmpty()) d.name = "DLNA 设备";
            if (ctrl != null && !ctrl.isEmpty()) {
                if (ctrl.startsWith("http")) d.controlUrl = ctrl;
                else {
                    URL base = new URL(location);
                    String prefix = base.getProtocol() + "://" + base.getHost()
                            + (base.getPort() > 0 ? ":" + base.getPort() : "");
                    d.controlUrl = ctrl.startsWith("/") ? prefix + ctrl : prefix + "/" + ctrl;
                }
            }
            return d;
        } catch (Throwable t) {
            return null;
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
            BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()));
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
                soap(dev.controlUrl, "SetAVTransportURI",
                        "<InstanceID>0</InstanceID><CurrentURI>" + escape(url)
                                + "</CurrentURI><CurrentURIMetaData>" + escape(meta)
                                + "</CurrentURIMetaData>");
                Thread.sleep(400);
                soap(dev.controlUrl, "Play",
                        "<InstanceID>0</InstanceID><Speed>1</Speed>");
            } catch (Throwable ignored) {
            }
        }, "dlna-play").start();
    }

    private static void soap(String controlUrl, String action, String body) throws Exception {
        String envelope = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                + "<u:" + action + " xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"
                + body + "</u:" + action + "></s:Body></s:Envelope>";
        HttpURLConnection c = (HttpURLConnection) new URL(controlUrl).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(4000);
        c.setReadTimeout(4000);
        c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"");
        c.setRequestProperty("SOAPACTION",
                "\"urn:schemas-upnp-org:service:AVTransport:1#" + action + "\"");
        OutputStream os = c.getOutputStream();
        os.write(envelope.getBytes("UTF-8"));
        os.flush();
        os.close();
        c.getResponseCode();
        c.disconnect();
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
