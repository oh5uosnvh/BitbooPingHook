package com.bitboo.pinghook;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 把解密后的链路描述 JSON（{"stream":{...}}）转成：
 *   - share link（vless:// / anytls:// / ss://）
 *   - Clash / Mihomo proxy 对象
 */
public final class NodeConverter {

    public static class Result {
        public String proto;
        public String share;
        public JSONObject clash;
        /** bitboo-D / bitboo-R for modified VLESS nodes, empty for ordinary nodes. */
        public String bitbooMode;
    }

    private NodeConverter() {
    }

    private static final class Addr {
        String host;
        int port;
        String sni;
        List<String> alpn;
    }

    private static Addr dialAddr(JSONObject relay) throws Exception {
        Addr a = new Addr();
        a.alpn = new ArrayList<>();
        String sni = "";
        JSONObject cur = relay;
        // 剥离 relay 层直到 tcp（带 addr）
        JSONObject node = relay;
        int guard = 0;
        while (true) {
            String layerSni = node.optString("sni", "");
            if (sni.isEmpty() && !layerSni.isEmpty()) sni = layerSni;
            JSONArray layerAlpn = node.optJSONArray("alpn");
            if (a.alpn.isEmpty() && layerAlpn != null) {
                for (int i = 0; i < layerAlpn.length(); i++) a.alpn.add(layerAlpn.optString(i));
            }
            if ("tcp".equals(node.optString("type", ""))) break;
            if (!node.has("inner") || guard++ >= 8) break;
            JSONObject inner = node.optJSONObject("inner");
            if (inner == null) break;
            node = inner;
        }
        String addr = node.optString("addr", "");
        if (addr.isEmpty()) {
            // 兜底：从最内层拿
            JSONObject t = cur;
            while (t.has("inner") && t.optJSONObject("inner") != null) {
                t = t.optJSONObject("inner");
            }
            addr = t.optString("addr", "");
        }
        if (addr.isEmpty()) throw new Exception("no inner addr");
        int idx = addr.lastIndexOf(':');
        if (idx < 0) throw new Exception("bad addr " + addr);
        a.host = addr.substring(0, idx).replace("[", "").replace("]", "").trim();
        a.port = Integer.parseInt(addr.substring(idx + 1).trim());
        a.sni = sni;
        return a;
    }

    private static String enc(Object s) {
        try {
            return URLEncoder.encode(String.valueOf(s), "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return String.valueOf(s);
        }
    }

    private static Result anytls(JSONObject stream, String name) throws Exception {
        Addr a = dialAddr(stream.optJSONObject("relay"));
        String password = stream.optString("password", "");
        StringBuilder sb = new StringBuilder();
        sb.append("anytls://").append(enc(password)).append("@").append(a.host).append(":").append(a.port);
        sb.append("?insecure=1");
        if (!a.sni.isEmpty()) sb.append("&sni=").append(enc(a.sni));
        if (!a.alpn.isEmpty()) sb.append("&alpn=").append(enc(join(a.alpn, ",")));
        sb.append("#").append(enc(name));

        JSONObject c = new JSONObject();
        c.put("name", name);
        c.put("type", "anytls");
        c.put("server", a.host);
        c.put("port", a.port);
        c.put("password", password);
        c.put("udp", true);
        c.put("client-fingerprint", "chrome");
        c.put("skip-cert-verify", true);
        if (!a.sni.isEmpty()) c.put("sni", a.sni);
        if (!a.alpn.isEmpty()) c.put("alpn", new JSONArray(a.alpn));

        Result r = new Result();
        r.proto = "anytls";
        r.share = sb.toString();
        r.clash = c;
        return r;
    }

    private static Result ss(JSONObject stream, String name) throws Exception {
        String method = stream.optString("method", "");
        String password = stream.optString("password", "");
        JSONObject relay = stream.optJSONObject("relay");
        Addr a = dialAddr(relay);

        JSONObject c = new JSONObject();
        c.put("name", name);
        c.put("type", "ss");
        c.put("server", a.host);
        c.put("port", a.port);
        c.put("cipher", method);
        c.put("password", password);
        c.put("udp", true);

        String userinfo = Crypto.b64UrlNoPad(method + ":" + password);
        String query = "";
        String rtype = relay.optString("type", "");
        if ("shadow_tls".equals(rtype) || "shadow-tls".equals(rtype) || "stls".equals(rtype)) {
            String version = relay.optString("mode", "v2").replace("v", "");
            if (version.isEmpty()) version = "2";
            String stlsPwd = relay.optString("password", "");
            String stlsHost = relay.optString("sni", relay.optString("host", ""));
            c.put("plugin", "shadow-tls");
            c.put("client-fingerprint", "chrome");
            JSONObject po = new JSONObject();
            po.put("host", stlsHost);
            po.put("password", stlsPwd);
            po.put("version", Integer.parseInt(version));
            c.put("plugin-opts", po);
            query = "?plugin=" + enc("shadow-tls;host=" + stlsHost + ";password=" + stlsPwd + ";version=" + version);
        }
        String share = "ss://" + userinfo + "@" + a.host + ":" + a.port + query + "#" + enc(name);

        Result r = new Result();
        r.proto = "ss";
        r.share = share;
        r.clash = c;
        return r;
    }

    private static Result vless(JSONObject stream, String name) throws Exception {
        String uuid = stream.optString("uuid", "");
        JSONObject relay = stream.optJSONObject("relay");
        String relayType = relay.optString("type", "");
        boolean isBitbooD = "xhttp".equals(relayType) && !relay.optString("psk", "").isEmpty();
        boolean isBitbooR = "bitmux".equals(relayType);
        JSONObject xhttp = "xhttp".equals(relayType) ? relay : new JSONObject();
        JSONObject tls = xhttp.optJSONObject("inner");
        if (tls == null) tls = relay;
        Addr a = dialAddr(tls);

        String path = isBitbooR ? "" : xhttp.optString("path", "/");
        String hosthdr = isBitbooR ? "" : xhttp.optString("host", "");
        String mode = isBitbooR ? "" : xhttp.optString("mode", "auto");
        String psk = xhttp.optString("psk", "");
        if (psk.isEmpty()) psk = relay.optString("psk", "");
        String sni = a.sni.isEmpty() ? hosthdr : a.sni;
        String alpnStr = a.alpn.isEmpty() ? "h2" : join(a.alpn, ",");

        // BitBoo nodes must carry the protocol switch in the UUID itself.
        // Neko checks uuid.contains("#bitboo-"), so encode '#' as %23 inside userinfo.
        String shareUuid = uuid;
        String bitbooMode = "";
        if (isBitbooD) {
            shareUuid = uuid + "%23bitboo-D";
            bitbooMode = "D";
        } else if (isBitbooR) {
            shareUuid = uuid + "%23bitboo-R";
            bitbooMode = "R";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("vless://").append(shareUuid).append("@").append(a.host).append(":").append(a.port);
        sb.append("?type=xhttp&security=tls");
        sb.append("&sni=").append(enc(sni));
        sb.append("&alpn=").append(enc(alpnStr));
        if (!hosthdr.isEmpty()) sb.append("&host=").append(enc(hosthdr));
        if (!path.isEmpty()) sb.append("&path=").append(enc(path));
        if (!mode.isEmpty()) sb.append("&mode=").append(enc(mode));
        sb.append("&allowInsecure=1");
        if (!psk.isEmpty()) sb.append("&psk=").append(enc(psk));
        if (isBitbooR) sb.append("&route=").append(enc("bitboogood"));
        sb.append("#").append(enc(name));

        JSONObject c = new JSONObject();
        c.put("name", name);
        c.put("type", "vless");
        c.put("server", a.host);
        c.put("port", a.port);
        c.put("uuid", uuid);
        c.put("udp", true);
        c.put("tls", true);
        c.put("servername", sni);
        c.put("skip-cert-verify", true);
        c.put("network", "xhttp");
        JSONObject xo = new JSONObject();
        xo.put("path", path);
        xo.put("host", hosthdr);
        xo.put("mode", mode);
        if (!psk.isEmpty()) xo.put("psk", psk);
        c.put("xhttp-opts", xo);
        if (!a.alpn.isEmpty()) c.put("alpn", new JSONArray(a.alpn));

        Result r = new Result();
        r.proto = isBitbooR ? "bitboo-R" : (isBitbooD ? "bitboo-D" : "vless");
        r.share = sb.toString();
        r.clash = c;
        r.bitbooMode = bitbooMode;
        return r;
    }

    public static Result convert(String plain, String name) throws Exception {
        JSONObject root = new JSONObject(plain);
        JSONObject stream = root.optJSONObject("stream");
        if (stream == null) stream = root;
        String t = stream.optString("type", "");
        if ("anytls".equals(t)) return anytls(stream, name);
        if ("ss".equals(t) || "shadowsocks".equals(t)) return ss(stream, name);
        if ("vless".equals(t)) return vless(stream, name);
        return null;
    }

    private static String join(List<String> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(l.get(i));
        }
        return sb.toString();
    }
}
