package com.julian.tvremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.DisplayMetrics;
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
    private float scale = 1f; // escala según el ancho de pantalla
    private TvClient tv;
    private SharedPreferences prefs;
    private TextView statusText;
    private View statusDot;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        tv = TvClient.shared();
        tv.setListener(this);
        startKeepAlive();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float wdp = Math.min(dm.widthPixels / dm.density, 480f);
        scale = Math.max(0.75f, Math.min(1.25f, wdp / 411f));
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        if (prefs.getString("ip", "").isEmpty()) ui.postDelayed(this::showSettings, 400);
    }

    @Override
    protected void onResume() {
        super.onResume();
        tv.setListener(this);
        ensureConnected(null);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        tv.setListener(null); // la conexión sigue viva en el servicio
    }

    private void startKeepAlive() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
        try { startForegroundService(new android.content.Intent(this, KeepAliveService.class)); }
        catch (Exception ignored) { }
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
        prefs.edit().putString("token", token).commit();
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
                try { // conexión caída: reconectar con el token guardado y reintentar una vez
                    tv.close();
                    tv.connect(prefs.getString("ip", ""), prefs.getString("token", ""));
                    Thread.sleep(700);
                    tv.sendKey(key);
                } catch (Exception e2) {
                    if (key.equals("KEY_POWER")) wake();
                    onStatus("Error al enviar", false);
                }
            }
        });
        if (!tv.isOpen() && key.equals("KEY_POWER")) io.execute(this::wake);
    }

    private void launchApp(final String app) {
        ensureConnected(() -> {
            try { tv.launch(app); }
            catch (Exception e) {
                try {
                    tv.close();
                    tv.connect(prefs.getString("ip", ""), prefs.getString("token", ""));
                    Thread.sleep(700);
                    tv.launch(app);
                } catch (Exception e2) { onStatus("Error al abrir la app", false); }
            }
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
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int ACCENT = 0xFF9B6BFF;
    private static final int T_POWER = 1, T_HOME = 2, T_BACK = 3, T_UP = 4, T_DOWN = 5, T_LEFT = 6, T_RIGHT = 7,
            T_PLAY = 8, T_PAUSE = 9, T_REW = 10, T_FF = 11, T_MUTE = 12, T_PLUS = 13, T_MINUS = 14, T_SOURCE = 15;

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density * scale); }

    /** Tamaño de texto escalado a la pantalla. */
    private float ts(float sp) { return sp * scale; }

    private View buildUi() {
        FrameLayout frame = new FrameLayout(this);
        frame.addView(new GlassBg(this), new FrameLayout.LayoutParams(MATCH, MATCH));
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        frame.addView(sv, new FrameLayout.LayoutParams(MATCH, MATCH));
        LinearLayout root = vertical();
        root.setPadding(dp(18), dp(16), dp(18), dp(40));
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int maxW = Math.round(480 * dm.density);
        sv.addView(root, new FrameLayout.LayoutParams(Math.min(dm.widthPixels, maxW), WRAP, Gravity.CENTER_HORIZONTAL));

        // encabezado: estado + ajustes
        LinearLayout st = new LinearLayout(this);
        st.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        st.addView(statusDot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        statusText = new TextView(this);
        statusText.setTextColor(0xCCFFFFFF);
        statusText.setTextSize(ts(13));
        statusText.setPadding(dp(10), 0, dp(8), 0);
        st.addView(statusText, new LinearLayout.LayoutParams(0, WRAP, 1f));
        FrameLayout cfg = new FrameLayout(this);
        cfg.setBackground(shape(0, 0, true, 0x66));
        TextView gear = new TextView(this);
        gear.setText("⚙");
        gear.setTextColor(0xFFFFFFFF);
        gear.setTextSize(ts(20));
        cfg.addView(gear, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
        cfg.setOnClickListener(v -> showSettings());
        st.addView(cfg, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(st);
        onStatus("Iniciando…", false);

        // fila superior
        root.addView(spread(
                circ(T_POWER, null, 0xFFE5484D, 56, "KEY_POWER"),
                circ(0, "HDMI", 0, 56, "KEY_HDMI"),
                circ(T_SOURCE, null, 0, 56, "KEY_SOURCE"),
                circ(0, "GUIDE", 0, 56, "KEY_GUIDE")));

        // apps
        LinearLayout apps = panel();
        apps.addView(tileRow(tile("NETFLIX", "netflix", 0xFFE50914), tile("YouTube", "youtube", 0xFFFF5A36)));
        apps.addView(tileRow(tile("Spotify", "spotify", 0xFF1DB954), tile("Disney+", "disney", 0xFF2F6DF6)));
        apps.addView(tileRow(tile("HBO Max", "hbo", 0xFF8A4DFF)));
        root.addView(apps);

        // navegación
        LinearLayout nav = panel();
        nav.addView(spread(chip("TOOLS", "KEY_TOOLS"), chip("INFO", "KEY_INFO"), chip("MENU", "KEY_MENU")));
        FrameLayout dpad = new FrameLayout(this);
        dpad.setBackground(shape(0, 0, true, 0x55));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(250), dp(250));
        dlp.gravity = Gravity.CENTER_HORIZONTAL;
        dlp.setMargins(0, dp(8), 0, dp(8));
        dpad.setLayoutParams(dlp);
        dpad.addView(keyView(0, "OK", ACCENT, 92, 92, true, "KEY_ENTER", false), new FrameLayout.LayoutParams(dp(92), dp(92), Gravity.CENTER));
        FrameLayout.LayoutParams up = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        up.topMargin = dp(10);
        dpad.addView(arrow(T_UP, "KEY_UP"), up);
        FrameLayout.LayoutParams dn = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dn.bottomMargin = dp(10);
        dpad.addView(arrow(T_DOWN, "KEY_DOWN"), dn);
        FrameLayout.LayoutParams lf = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        lf.leftMargin = dp(10);
        dpad.addView(arrow(T_LEFT, "KEY_LEFT"), lf);
        FrameLayout.LayoutParams rt = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        rt.rightMargin = dp(10);
        dpad.addView(arrow(T_RIGHT, "KEY_RIGHT"), rt);
        nav.addView(dpad);
        nav.addView(spread(circ(T_BACK, null, 0, 54, "KEY_RETURN"), circ(T_HOME, null, 0, 54, "KEY_HOME"), circ(0, "EXIT", 0, 54, "KEY_EXIT")));
        root.addView(nav);

        // volumen / mute / canal
        LinearLayout vc = panel();
        vc.addView(spread(rocker("VOL", "KEY_VOLUP", "KEY_VOLDOWN"), circ(T_MUTE, null, 0, 58, "KEY_MUTE"), rocker("CH", "KEY_CHUP", "KEY_CHDOWN")));
        root.addView(vc);

        // multimedia
        LinearLayout media = panel();
        media.addView(spread(circ(T_REW, null, 0, 56, "KEY_REWIND"), circ(T_PLAY, null, 0, 56, "KEY_PLAY"),
                circ(T_PAUSE, null, 0, 56, "KEY_PAUSE"), circ(T_FF, null, 0, 56, "KEY_FF")));
        root.addView(media);
        return frame;
    }

    private LinearLayout vertical() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Vidrio translúcido: degradado blanco suave (o teñido) con borde claro. */
    private GradientDrawable shape(int tint, int radiusDp, boolean oval, int strokeAlpha) {
        int a, b;
        if (tint == 0) { a = 0x38FFFFFF; b = 0x12FFFFFF; }
        else { a = (tint & 0x00FFFFFF) | 0x80000000; b = (tint & 0x00FFFFFF) | 0x30000000; }
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{a, b});
        if (oval) g.setShape(GradientDrawable.OVAL);
        else g.setCornerRadius(dp(radiusDp));
        if (strokeAlpha > 0) g.setStroke(dp(1), (strokeAlpha << 24) | 0x00FFFFFF);
        return g;
    }

    private LinearLayout panel() {
        LinearLayout p = vertical();
        p.setBackground(shape(0, 30, false, 0x44));
        p.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.setMargins(0, dp(16), 0, 0);
        p.setLayoutParams(lp);
        return p;
    }

    private View sp() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }

    /** Reparte los elementos con espacio igual entre ellos. */
    private LinearLayout spread(View... vs) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(sp());
        for (View v : vs) { r.addView(v); r.addView(sp()); }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.setMargins(0, dp(8), 0, dp(8));
        r.setLayoutParams(lp);
        return r;
    }

    private LinearLayout tileRow(View... tiles) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(MATCH, WRAP);
        rp.setMargins(0, dp(5), 0, dp(5));
        r.setLayoutParams(rp);
        for (View t : tiles) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(66), 1f);
            lp.setMargins(dp(5), 0, dp(5), 0);
            r.addView(t, lp);
        }
        return r;
    }

    private View tile(String label, final String appKey, int tint) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(shape(tint, 22, false, 0x77));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(ts(16));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        f.addView(t, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
        attach(f, false, () -> launchApp(appKey));
        return f;
    }

    private View chip(String label, String key) {
        return keyView(0, label, 0, 88, 40, false, key, false);
    }

    private View circ(int icon, String text, int tint, int sizeDp, String key) {
        return keyView(icon, text, tint, sizeDp, sizeDp, true, key, false);
    }

    private View keyView(int icon, String text, int tint, int w, int h, boolean oval, final String key, boolean repeat) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(shape(tint, h / 2, oval, 0x66));
        View c;
        FrameLayout.LayoutParams cp;
        if (icon != 0) {
            c = new IconView(this, icon);
            cp = new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER);
        } else {
            TextView t = new TextView(this);
            t.setText(text);
            t.setTextColor(0xFFFFFFFF);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextSize(ts("OK".equals(text) ? 22 : 12));
            c = t;
            cp = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER);
        }
        f.addView(c, cp);
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(w), dp(h)));
        attach(f, repeat, () -> sendKey(key));
        return f;
    }

    private View arrow(int icon, final String key) {
        FrameLayout f = new FrameLayout(this);
        f.addView(new IconView(this, icon), new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
        attach(f, true, () -> sendKey(key));
        return f;
    }

    private View rocker(String label, String up, String down) {
        LinearLayout r = vertical();
        r.setBackground(shape(0, 35, false, 0x66));
        r.setGravity(Gravity.CENTER_HORIZONTAL);
        r.addView(rockerBtn(T_PLUS, up), new LinearLayout.LayoutParams(MATCH, 0, 1f));
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(0xCCFFFFFF);
        t.setTextSize(ts(13));
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        r.addView(t, new LinearLayout.LayoutParams(MATCH, WRAP));
        r.addView(rockerBtn(T_MINUS, down), new LinearLayout.LayoutParams(MATCH, 0, 1f));
        r.setLayoutParams(new LinearLayout.LayoutParams(dp(72), dp(180)));
        return r;
    }

    private View rockerBtn(int icon, final String key) {
        FrameLayout f = new FrameLayout(this);
        f.addView(new IconView(this, icon), new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
        attach(f, true, () -> sendKey(key));
        return f;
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
                    view.setAlpha(0.55f);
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

    /** Íconos dibujados a mano (no dependen de la fuente del teléfono). */
    static class IconView extends View {
        private final int type;
        private final Paint st = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fl = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Context c, int type) {
            super(c);
            this.type = type;
            st.setStyle(Paint.Style.STROKE);
            st.setColor(0xFFFFFFFF);
            st.setStrokeCap(Paint.Cap.ROUND);
            st.setStrokeJoin(Paint.Join.ROUND);
            fl.setStyle(Paint.Style.FILL);
            fl.setColor(0xFFFFFFFF);
            fl.setPathEffect(null);
        }

        private void poly(Canvas c, float s, Paint p, boolean close, float... xy) {
            Path path = new Path();
            path.moveTo(xy[0] * s, xy[1] * s);
            for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i] * s, xy[i + 1] * s);
            if (close) path.close();
            c.drawPath(path, p);
        }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight());
            st.setStrokeWidth(s * 0.09f);
            switch (type) {
                case MainActivity.T_POWER:
                    c.drawArc(new RectF(s * 0.18f, s * 0.22f, s * 0.82f, s * 0.86f), -55, 290, false, st);
                    c.drawLine(s * 0.5f, s * 0.1f, s * 0.5f, s * 0.5f, st);
                    break;
                case MainActivity.T_SOURCE:
                    c.drawRoundRect(new RectF(s * 0.38f, s * 0.2f, s * 0.9f, s * 0.8f), s * 0.1f, s * 0.1f, st);
                    c.drawLine(s * 0.08f, s * 0.5f, s * 0.6f, s * 0.5f, st);
                    poly(c, s, st, false, 0.45f, 0.36f, 0.6f, 0.5f, 0.45f, 0.64f);
                    break;
                case MainActivity.T_HOME:
                    poly(c, s, st, false, 0.12f, 0.5f, 0.5f, 0.16f, 0.88f, 0.5f);
                    poly(c, s, st, false, 0.24f, 0.42f, 0.24f, 0.84f, 0.76f, 0.84f, 0.76f, 0.42f);
                    break;
                case MainActivity.T_BACK: {
                    poly(c, s, st, false, 0.42f, 0.3f, 0.25f, 0.45f, 0.42f, 0.6f);
                    Path p = new Path();
                    p.moveTo(s * 0.25f, s * 0.45f);
                    p.lineTo(s * 0.62f, s * 0.45f);
                    p.quadTo(s * 0.82f, s * 0.45f, s * 0.82f, s * 0.62f);
                    p.quadTo(s * 0.82f, s * 0.78f, s * 0.62f, s * 0.78f);
                    p.lineTo(s * 0.4f, s * 0.78f);
                    c.drawPath(p, st);
                    break;
                }
                case MainActivity.T_UP: poly(c, s, fl, true, 0.5f, 0.28f, 0.78f, 0.68f, 0.22f, 0.68f); break;
                case MainActivity.T_DOWN: poly(c, s, fl, true, 0.5f, 0.72f, 0.78f, 0.32f, 0.22f, 0.32f); break;
                case MainActivity.T_LEFT: poly(c, s, fl, true, 0.28f, 0.5f, 0.68f, 0.22f, 0.68f, 0.78f); break;
                case MainActivity.T_RIGHT: poly(c, s, fl, true, 0.72f, 0.5f, 0.32f, 0.22f, 0.32f, 0.78f); break;
                case MainActivity.T_PLAY: poly(c, s, fl, true, 0.34f, 0.22f, 0.78f, 0.5f, 0.34f, 0.78f); break;
                case MainActivity.T_PAUSE:
                    c.drawRoundRect(new RectF(s * 0.28f, s * 0.22f, s * 0.43f, s * 0.78f), s * 0.04f, s * 0.04f, fl);
                    c.drawRoundRect(new RectF(s * 0.57f, s * 0.22f, s * 0.72f, s * 0.78f), s * 0.04f, s * 0.04f, fl);
                    break;
                case MainActivity.T_REW:
                    poly(c, s, fl, true, 0.18f, 0.5f, 0.5f, 0.26f, 0.5f, 0.74f);
                    poly(c, s, fl, true, 0.5f, 0.5f, 0.82f, 0.26f, 0.82f, 0.74f);
                    break;
                case MainActivity.T_FF:
                    poly(c, s, fl, true, 0.82f, 0.5f, 0.5f, 0.26f, 0.5f, 0.74f);
                    poly(c, s, fl, true, 0.5f, 0.5f, 0.18f, 0.26f, 0.18f, 0.74f);
                    break;
                case MainActivity.T_MUTE:
                    poly(c, s, fl, true, 0.1f, 0.4f, 0.28f, 0.4f, 0.5f, 0.2f, 0.5f, 0.8f, 0.28f, 0.6f, 0.1f, 0.6f);
                    c.drawLine(s * 0.62f, s * 0.38f, s * 0.86f, s * 0.62f, st);
                    c.drawLine(s * 0.86f, s * 0.38f, s * 0.62f, s * 0.62f, st);
                    break;
                case MainActivity.T_PLUS:
                    c.drawLine(s * 0.22f, s * 0.5f, s * 0.78f, s * 0.5f, st);
                    c.drawLine(s * 0.5f, s * 0.22f, s * 0.5f, s * 0.78f, st);
                    break;
                case MainActivity.T_MINUS:
                    c.drawLine(s * 0.22f, s * 0.5f, s * 0.78f, s * 0.5f, st);
                    break;
                default:
                    break;
            }
        }
    }
}
