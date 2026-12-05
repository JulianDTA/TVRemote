package com.julian.tvremote;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Cliente mínimo del protocolo remoto de Samsung Tizen (WebSocket). Java puro, sin dependencias. */
public class TvClient {
    public interface Listener {
        void onStatus(String msg, boolean connected);
        void onToken(String token);
    }

    private static final String NAME_B64 = "Q29udHJvbCBSZW1vdG8="; // "Control Remoto"
    private static TvClient SHARED;
    public static synchronized TvClient shared() { if (SHARED == null) SHARED = new TvClient(); return SHARED; }

    private volatile Listener listener;
    private volatile String lastMsg = "Desconectado";
    private volatile boolean lastConnected = false;
    private final SecureRandom rnd = new SecureRandom();
    private final Object writeLock = new Object();
    private volatile Socket sock;
    private volatile OutputStream out;
    private volatile boolean open = false;
    private final List<String[]> installed = new ArrayList<>(); // {appId, name}
    private volatile int port = 0;
    private volatile String secureError = "";
    private volatile String sentToken = "";

    private TvClient() { }

    public void setListener(Listener l) {
        listener = l;
        if (l != null) l.onStatus(lastMsg, lastConnected);
    }

    private void status(String msg, boolean connected) {
        lastMsg = msg; lastConnected = connected;
        Listener l = listener;
        if (l != null) l.onStatus(msg, connected);
    }

    /** Mantiene viva la conexión (ping WebSocket). */
    public void ping() {
        OutputStream o = out;
        if (!open || o == null) return;
        try { sendFrame(o, 9, new byte[0]); } catch (IOException ignored) { }
    }

    public boolean isOpen() { return open; }

    public synchronized void connect(String ip, String token) throws IOException {
        close();
        String path = "/api/v2/channels/samsung.remote.control?name=" + NAME_B64
                + (token != null && !token.isEmpty() ? "&token=" + token : "");
        Socket s;
        secureError = "";
        sentToken = token == null ? "" : token;
        try {
            s = openWs(ip, 8002, true, path);
            port = 8002;
        } catch (IOException e) {
            secureError = String.valueOf(e.getMessage());
            s = openWs(ip, 8001, false, path); // TVs antiguos (no devuelven token)
            port = 8001;
        }
        sock = s;
        out = s.getOutputStream();
        open = true;
        status("Esperando que aceptes en el TV…", false);
        final Socket fs = s;
        Thread t = new Thread(() -> readLoop(fs), "tv-read");
        t.setDaemon(true);
        t.start();
    }

    public synchronized void close() {
        open = false;
        Socket s = sock;
        sock = null;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    // ---------- teclas y apps ----------
    public void sendKey(String key) throws IOException {
        sendText("{\"method\":\"ms.remote.control\",\"params\":{\"Cmd\":\"Click\",\"DataOfCmd\":\"" + key
                + "\",\"Option\":\"false\",\"TypeOfRemote\":\"SendRemoteKey\"}}");
    }

    public void launch(String appKey) throws IOException {
        String id = resolveApp(appKey);
        sendText("{\"method\":\"ms.channel.emit\",\"params\":{\"event\":\"ed.apps.launch\",\"to\":\"host\",\"data\":{\"appId\":\""
                + id.replace("\"", "") + "\",\"action_type\":\"DEEP_LINK\"}}}");
    }

    private String resolveApp(String key) {
        String[] names; String[] ids;
        switch (key) {
            case "netflix": names = new String[]{"^netflix$"}; ids = new String[]{"3201907018807", "11101200001"}; break;
            case "youtube": names = new String[]{"^youtube$"}; ids = new String[]{"9Ur5IzDKqV.TizenYouTube", "111299001912"}; break;
            case "spotify": names = new String[]{"^spotify"}; ids = new String[]{"3201606009684"}; break;
            case "disney": names = new String[]{"^disney"}; ids = new String[]{"3201901017640"}; break;
            default: names = new String[]{"^(hbo ?max|max|hbo)$"}; ids = new String[]{"3202301029760"}; break;
        }
        synchronized (installed) {
            for (String n : names) {
                Pattern p = Pattern.compile(n, Pattern.CASE_INSENSITIVE);
                for (String[] a : installed) if (p.matcher(a[1].trim()).find()) return a[0];
            }
        }
        return ids[0];
    }

    // ---------- WebSocket ----------
    private Socket openWs(String ip, int port, boolean secure, String path) throws IOException {
        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(ip, port), 4000);
        plain.setSoTimeout(8000);
        Socket s = plain;
        try {
            if (secure) {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[]{new X509TrustManager() {
                    public void checkClientTrusted(X509Certificate[] c, String a) { }
                    public void checkServerTrusted(X509Certificate[] c, String a) { }
                    public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                }}, new SecureRandom());
                SSLSocket ss = (SSLSocket) ctx.getSocketFactory().createSocket(plain, ip, port, true);
                ss.startHandshake();
                s = ss;
            }
            byte[] k = new byte[16];
            rnd.nextBytes(k);
            String key = java.util.Base64.getEncoder().encodeToString(k);
            String req = "GET " + path + " HTTP/1.1\r\nHost: " + ip + ":" + port
                    + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
                    + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
            s.getOutputStream().write(req.getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            InputStream in = s.getInputStream();
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                int c = in.read();
                if (c < 0) throw new IOException("conexión cerrada");
                head.append((char) c);
                if (head.length() > 8192) throw new IOException("respuesta inválida");
            }
            if (!head.toString().startsWith("HTTP/1.1 101")) throw new IOException("handshake rechazado");
            s.setSoTimeout(0);
            return s;
        } catch (Exception e) {
            try { s.close(); } catch (IOException ignored) { }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(e.getMessage());
        }
    }

    private void sendText(String text) throws IOException {
        OutputStream o = out;
        if (!open || o == null) throw new IOException("sin conexión");
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        sendFrame(o, 1, payload);
    }

    private void sendFrame(OutputStream o, int opcode, byte[] payload) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0x80 | opcode);
        int len = payload.length;
        if (len < 126) b.write(0x80 | len);
        else if (len < 65536) { b.write(0x80 | 126); b.write(len >> 8); b.write(len & 0xff); }
        else {
            b.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) b.write((int) (((long) len >> (8 * i)) & 0xff));
        }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        b.write(mask);
        for (int i = 0; i < len; i++) b.write(payload[i] ^ mask[i % 4]);
        synchronized (writeLock) {
            o.write(b.toByteArray());
            o.flush();
        }
    }

    private void readLoop(Socket s) {
        try {
            DataInputStream in = new DataInputStream(s.getInputStream());
            ByteArrayOutputStream frag = new ByteArrayOutputStream();
            for (;;) {
                int b0 = in.read();
                if (b0 < 0) break;
                int b1 = in.readUnsignedByte();
                int op = b0 & 0x0f;
                boolean fin = (b0 & 0x80) != 0;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7f;
                if (len == 126) len = in.readUnsignedShort();
                else if (len == 127) len = in.readLong();
                byte[] mask = null;
                if (masked) { mask = new byte[4]; in.readFully(mask); }
                if (len > 8 * 1024 * 1024) break;
                byte[] p = new byte[(int) len];
                in.readFully(p);
                if (mask != null) for (int i = 0; i < p.length; i++) p[i] ^= mask[i % 4];
                if (op == 9) { OutputStream o = out; if (o != null) sendFrame(o, 10, p); }
                else if (op == 8) break;
                else if (op == 1 || op == 0) {
                    frag.write(p);
                    if (fin) {
                        String text = new String(frag.toByteArray(), StandardCharsets.UTF_8);
                        frag.reset();
                        handle(text);
                    }
                }
            }
        } catch (IOException ignored) {
        } finally {
            if (sock == s) {
                open = false;
                status("Desconectado", false);
            }
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    // ---------- mensajes del TV ----------
    private static final Pattern EVENT = Pattern.compile("\"event\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"?([^\",}\\s]+)");
    private static final Pattern OBJ = Pattern.compile("\\{[^{}]*\\}");
    private static final Pattern APPID = Pattern.compile("\"appId\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern NAME = Pattern.compile("\"name\"\\s*:\\s*\"([^\"]*)\"");

    private static String tail(String t) { return t == null || t.isEmpty() ? "ninguno" : "…" + t.substring(Math.max(0, t.length() - 3)); }

    private void handle(String text) {
        Matcher e = EVENT.matcher(text);
        if (!e.find()) return;
        String ev = e.group(1);
        if (ev.equals("ms.channel.connect")) {
            Matcher t = TOKEN.matcher(text);
            boolean got = t.find();
            if (got) { Listener l = listener; if (l != null) l.onToken(t.group(1)); }
            String info = port == 8002 ? (got ? " · emparejado ✓ (envié " + tail(sentToken) + ", TV dio " + tail(t.group(1)) + ")" : " · el TV no envió token (envié " + tail(sentToken) + ")")
                    : " · puerto 8001 sin cifrar (sin token; 8002 falló: " + secureError + ")";
            status("Conectado" + info, true);
            try {
                sendText("{\"method\":\"ms.channel.emit\",\"params\":{\"event\":\"ed.installedApp.get\",\"to\":\"host\"}}");
            } catch (IOException ignored) { }
        } else if (ev.equals("ms.channel.unauthorized")) {
            status("El TV rechazó la conexión. Acepta el aviso en el TV.", false);
        } else if (ev.equals("ed.installedApp.get")) {
            List<String[]> list = new ArrayList<>();
            Matcher o = OBJ.matcher(text);
            while (o.find()) {
                String obj = o.group();
                Matcher a = APPID.matcher(obj), n = NAME.matcher(obj);
                if (a.find() && n.find()) list.add(new String[]{a.group(1), n.group(1)});
            }
            synchronized (installed) { installed.clear(); installed.addAll(list); }
        }
    }
}
