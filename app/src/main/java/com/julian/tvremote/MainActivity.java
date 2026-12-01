package com.julian.tvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements TvClient.Listener {
    private static final int BG = 0xFF14122B;
    private static final int BTN = 0xFF4B4A59;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private TvClient tv;
    private SharedPreferences prefs;
    private TextView statusText;
    private View statusDot;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        tv = new TvClient(this);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        if (prefs.getString("ip", "").isEmpty()) ui.postDelayed(this::showSettings, 400);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ensureConnected(null);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.execute(() -> tv.close());
    }

    // ---------- TvClient.Listener ----------
    @Override public void onStatus(final String msg, final boolean connected) {
        ui.post(() -> {
            statusText.setText(msg);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(connected ? 0xFF33CC66 : 0xFFEE5555);
            statusDot.setBackground(d);
        });
    }

    @Override public void onToken(String token) {
        prefs.edit().putString("token", token).apply();
    }

    // ---------- Conexión ----------
    private void ensureConnected(final Runnable then) {
        final String ip = prefs.getString("ip", "");
        if (ip.isEmpty()) { onStatus("Configura la IP del TV (⚙)", false); return; }
        io.execute(() -> {
            try {
                if (!tv.isOpen()) {
                    onStatus("Conectando…", false);
                    tv.connect(ip, prefs.getString("token", ""));
                    Thread.sleep(700);
                }
                if (then != null) then.run();
            } catch (Exception e) {
                onStatus("No se pudo conectar. ¿TV encendido y en el mismo WiFi?", false);
            }
        });
    }

    private void sendKey(final String key) {
        ensureConnected(() -> {
            try { tv.sendKey(key); }
            catch (Exception e) {
                if (key.equals("KEY_POWER")) wake();
                onStatus("Error al enviar", false);
            }
        });
        if (!tv.isOpen() && key.equals("KEY_POWER")) io.execute(this::wake);
    }

    private void launchApp(final String app) {
        ensureConnected(() -> {
            try { tv.launch(app); } catch (Exception e) { onStatus("Error al abrir la app", false); }
        });
    }

    private void wake() {
        String mac = prefs.getString("mac", "").replaceAll("[^0-9a-fA-F]", "");
        if (mac.length() != 12) return;
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            byte[] m = new byte[6];
            for (int i = 0; i < 6; i++) m[i] = (byte) Integer.parseInt(mac.substring(i * 2, i * 2 + 2), 16);
            byte[] pkt = new byte[6 + 16 * 6];
            for (int i = 0; i < 6; i++) pkt[i] = (byte) 0xFF;
            for (int i = 0; i < 16; i++) System.arraycopy(m, 0, pkt, 6 + i * 6, 6);
            s.send(new DatagramPacket(pkt, pkt.length, InetAddress.getByName("255.255.255.255"), 9));
        } catch (Exception ignored) { }
    }

    private String discover() {
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        try {
            lock = wm.createMulticastLock("tvremote");
            lock.setReferenceCounted(false);
            lock.acquire();
        } catch (Exception ignored) { }
        try (DatagramSocket s = new DatagramSocket()) {
            s.setSoTimeout(1000);
            byte[] q = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n"
                    + "ST: urn:samsung.com:device:RemoteControlReceiver:1\r\n\r\n").getBytes();
            InetAddress g = InetAddress.getByName("239.255.255.250");
            s.send(new DatagramPacket(q, q.length, g, 1900));
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end) {
                try {
                    DatagramPacket p = new DatagramPacket(new byte[2048], 2048);
                    s.receive(p);
                    return p.getAddress().getHostAddress();
                } catch (SocketTimeoutException e) {
                    s.send(new DatagramPacket(q, q.length, g, 1900));
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (lock != null && lock.isHeld()) lock.release();
        }
        return null;
    }

    // ---------- Ajustes ----------
    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        box.setPadding(p, dp(10), p, 0);
        final EditText ip = new EditText(this);
        ip.setHint("IP del TV, ej. 192.168.100.50");
        ip.setText(prefs.getString("ip", ""));
        ip.setInputType(InputType.TYPE_CLASS_TEXT);
        final EditText mac = new EditText(this);
        mac.setHint("MAC del TV (opcional, para encender)");
        mac.setText(prefs.getString("mac", ""));
        mac.setInputType(InputType.TYPE_CLASS_TEXT);
        Button find = new Button(this);
        find.setText("Buscar TV automáticamente");
        find.setOnClickListener(v -> {
            Toast.makeText(this, "Buscando…", Toast.LENGTH_SHORT).show();
            io.execute(() -> {
                final String found = discover();
                ui.post(() -> {
                    if (found != null) ip.setText(found);
                    else Toast.makeText(this, "No se encontró. Escribe la IP a mano.", Toast.LENGTH_LONG).show();
                });
            });
        });
        TextView hint = new TextView(this);
        hint.setText("La IP está en el TV: Ajustes → General → Red → Estado de la red → Configuración de IP.\n"
                + "La primera vez el TV pedirá permiso: elige Permitir.");
        hint.setTextSize(12);
        hint.setPadding(0, dp(10), 0, 0);
        box.addView(ip);
        box.addView(mac);
        box.addView(find);
        box.addView(hint);
        new AlertDialog.Builder(this)
                .setTitle("Ajustes del TV")
                .setView(box)
                .setPositiveButton("Guardar", (d, w) -> {
                    String newIp = ip.getText().toString().trim();
                    SharedPreferences.Editor ed = prefs.edit();
                    if (!newIp.equals(prefs.getString("ip", ""))) ed.putString("token", "");
                    ed.putString("ip", newIp).putString("mac", mac.getText().toString().trim()).apply();
                    io.execute(() -> tv.close());
                    ui.postDelayed(() -> ensureConnected(null), 300);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    // ---------- Interfaz ----------
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private View buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.addView(new GlassBg(this), new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(0x00000000);
        sv.setFillViewport(true);
        frame.addView(sv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout root = vertical();
        root.setPadding(dp(14), dp(14), dp(14), dp(30));
        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // estado
        LinearLayout st = new LinearLayout(this);
        st.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        st.addView(statusDot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        statusText = new TextView(this);
        statusText.setTextColor(0xFFAAAAAA);
        statusText.setTextSize(13);
        statusText.setPadding(dp(8), 0, 0, 0);
        statusText.setText("…");
        st.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button cfg = new Button(this);
        cfg.setText("⚙");
        cfg.setTextColor(0xFFFFFFFF);
        cfg.setBackground(glass(0, 12, 0x88));
        cfg.setOnClickListener(v -> showSettings());
        st.addView(cfg, new LinearLayout.LayoutParams(dp(52), dp(40)));
        root.addView(st);
        onStatus("Iniciando…", false);

        root.addView(row(
                key("⏻", "KEY_POWER", 0, true, false), key("GUIDE", "KEY_GUIDE", 0, true, false),
                key("HDMI", "KEY_HDMI", 0, true, false), key("⌂", "KEY_HOME", 0, true, false)));
        root.addView(row(app("NETFLIX", "netflix", 0xFFC4151C, 0xFFFFFFFF),
                app("YouTube", "youtube", 0xFFE62117, 0xFFFFFFFF),
                app("Spotify", "spotify", 0xFF1DB954, 0xFF04210F)));
        root.addView(row(app("Disney+", "disney", 0xFF113CCF, 0xFFFFFFFF),
                app("HBO Max", "hbo", 0xFF6B2FD6, 0xFFFFFFFF)));

        LinearLayout tools = row(key("TOOLS", "KEY_TOOLS", BTN, false, false), spacer(), spacer(), key("INFO", "KEY_INFO", BTN, false, false));
        root.addView(tools);

        // cruceta
        root.addView(row(spacer(), key("▲", "KEY_UP", BTN, false, true), spacer()));
        root.addView(row(key("◀", "KEY_LEFT", BTN, false, true), key("OK", "KEY_ENTER", 0xFF9B6BFF, false, false), key("▶", "KEY_RIGHT", BTN, false, true)));
        root.addView(row(spacer(), key("▼", "KEY_DOWN", BTN, false, true), spacer()));

        root.addView(row(key("↩", "KEY_RETURN", BTN, false, false), spacer(), key("EXIT", "KEY_EXIT", BTN, false, false)));

        // volumen / canal
        LinearLayout vc = new LinearLayout(this);
        vc.setGravity(Gravity.CENTER);
        vc.addView(rocker("VOL", "KEY_VOLUP", "KEY_VOLDOWN"), new LinearLayout.LayoutParams(0, dp(190), 1f));
        LinearLayout mid = vertical();
        mid.setGravity(Gravity.CENTER);
        mid.addView(key("MENU", "KEY_MENU", BTN, false, false), fixed(dp(46)));
        mid.addView(key("🔇", "KEY_MUTE", BTN, false, false), fixed(dp(46)));
        mid.addView(key("FUENTE", "KEY_SOURCE", BTN, false, false), fixed(dp(46)));
        vc.addView(mid, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        vc.addView(rocker("CH", "KEY_CHUP", "KEY_CHDOWN"), new LinearLayout.LayoutParams(0, dp(190), 1f));
        root.addView(vc);

        root.addView(row(key("⏪", "KEY_REWIND", BTN, false, false), key("▶", "KEY_PLAY", BTN, false, false),
                key("⏸", "KEY_PAUSE", BTN, false, false), key("⏩", "KEY_FF", BTN, false, false)));
        return frame;
    }

    private LinearLayout vertical() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout.LayoutParams fixed(int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        lp.setMargins(dp(8), dp(6), dp(8), dp(6));
        return lp;
    }

    private LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.setMargins(0, dp(5), 0, dp(5));
        r.setLayoutParams(rp);
        for (View v : views) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(58), 1f);
            lp.setMargins(dp(5), 0, dp(5), 0);
            r.addView(v, lp);
        }
        return r;
    }

    private View spacer() { return new View(this); }

    private GradientDrawable round(int fill, int radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(dp(2), stroke);
        return g;
    }

    /** Vidrio translúcido: degradado blanco suave + borde claro. tint=0 para neutro. */
    private GradientDrawable glass(int tint, int radiusDp, int strokeAlpha) {
        int a, b;
        if (tint == 0) { a = 0x38FFFFFF; b = 0x12FFFFFF; }
        else { a = (tint & 0x00FFFFFF) | 0x80000000; b = (tint & 0x00FFFFFF) | 0x30000000; }
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{a, b});
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(1), (strokeAlpha << 24) | 0x00FFFFFF);
        return g;
    }

    /** outline=true: botón con borde; fill=0 y outline=false: relleno por defecto. */
    private Button key(String label, final String keyCode, int fill, boolean outline, boolean repeat) {
        Button b = baseButton(label);
        if (outline) b.setBackground(glass(0, 20, 0x88));
        else b.setBackground(glass(fill == BTN || fill == 0 ? 0 : fill, 20, 0x66));
        attach(b, repeat, () -> sendKey(keyCode));
        return b;
    }

    private Button app(String label, final String appKey, int fill, int textColor) {
        Button b = baseButton(label);
        b.setBackground(glass(fill, 16, 0x77));
        b.setTextColor(0xFFFFFFFF);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(13);
        attach(b, false, () -> launchApp(appKey));
        return b;
    }

    private Button baseButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFEEEEEE);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private LinearLayout rocker(String label, final String up, final String down) {
        LinearLayout r = vertical();
        r.setBackground(glass(0, 38, 0x66));
        r.setGravity(Gravity.CENTER);
        Button plus = baseButton("+");
        plus.setBackground(round(0x00000000, 0, 0));
        plus.setTextSize(26);
        attach(plus, true, () -> sendKey(up));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(0xFFEEEEEE);
        t.setGravity(Gravity.CENTER);
        Button minus = baseButton("−");
        minus.setBackground(round(0x00000000, 0, 0));
        minus.setTextSize(26);
        attach(minus, true, () -> sendKey(down));
        r.addView(plus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        r.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(minus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(190), 1f);
        lp.setMargins(dp(14), 0, dp(14), 0);
        r.setLayoutParams(lp);
        return r;
    }

    /** Pulsa al tocar; si repeat, repite mientras se mantiene presionado. */
    private void attach(final View v, final boolean repeat, final Runnable action) {
        final Runnable loop = new Runnable() {
            @Override public void run() {
                action.run();
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                ui.postDelayed(this, 170);
            }
        };
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    view.setAlpha(0.6f);
                    action.run();
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    if (repeat) ui.postDelayed(loop, 450);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.setAlpha(1f);
                    ui.removeCallbacks(loop);
                    return true;
                default:
                    return true;
            }
        });
    }

    /** Fondo con degradado y manchas de color, para que el vidrio se vea. */
    static class GlassBg extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        GlassBg(Context c) { super(c); }

        @Override protected void onDraw(Canvas cv) {
            int w = getWidth(), h = getHeight();
            p.setShader(new LinearGradient(0, 0, w, h, 0xFF14122B, 0xFF2A1650, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, h, p);
            blob(cv, w * 0.15f, h * 0.12f, w * 0.75f, 0xFF7C4DFF);
            blob(cv, w * 0.95f, h * 0.45f, w * 0.70f, 0xFF2F6DF6);
            blob(cv, w * 0.10f, h * 0.85f, w * 0.75f, 0xFFE0408A);
        }

        private void blob(Canvas cv, float x, float y, float r, int color) {
            p.setShader(new RadialGradient(x, y, r, (color & 0x00FFFFFF) | 0x99000000, color & 0x00FFFFFF, Shader.TileMode.CLAMP));
            cv.drawCircle(x, y, r, p);
        }
    }
}
