package com.julian.tvremote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Mantiene el proceso (y la conexión con el TV) vivo para no pedir permiso en cada reconexión. */
public class KeepAliveService extends Service {
    private static final String CH = "keepalive";
    private static final String ACTION_STOP = "com.julian.tvremote.STOP";
    private volatile boolean running = false;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            running = false;
            new Thread(() -> TvClient.shared().close()).start();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Conexión con el TV", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, KeepAliveService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle("Control TV")
                .setContentText("Conexión con el TV activa")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Cerrar", stopPi).build())
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(1, n);
        if (!running) {
            running = true;
            Thread t = new Thread(() -> {
                while (running) {
                    try { Thread.sleep(20000); } catch (InterruptedException e) { return; }
                    TvClient.shared().ping();
                }
            }, "tv-ping");
            t.setDaemon(true);
            t.start();
        }
        return START_STICKY;
    }

    @Override public void onDestroy() { running = false; super.onDestroy(); }
}
