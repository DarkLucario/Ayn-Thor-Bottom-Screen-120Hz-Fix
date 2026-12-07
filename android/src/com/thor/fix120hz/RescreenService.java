package com.thor.fix120hz;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class RescreenService extends Service {
    public static final String ACTION_STOP = "com.thor.fix120hz.ACTION_STOP";
    private static final String CHANNEL_ID = "thor_rescreen_bg";
    private static final int NOTIF_ID = 1201;

    private static final ExecutorService ROOT_EXEC = Executors.newSingleThreadExecutor();
    private static Process suProc;
    private static BufferedWriter suIn;
    private static BufferedReader suOut;

    private static volatile String wakeBottomCmd = "";
    private static volatile String wakeTopCmd = "";
    private static volatile boolean reapplyOnWake = false;
    private static volatile boolean running = false;

    private BroadcastReceiver screenReceiver;

    public interface RootCallback {
        void onDone(String err);
    }

    public static void setWakeState(boolean enabled, String bottomCmd, String topCmd) {
        reapplyOnWake = enabled;
        if (bottomCmd != null) wakeBottomCmd = bottomCmd;
        if (topCmd != null) wakeTopCmd = topCmd;
    }

    public static boolean isRunning() {
        return running;
    }

    private static synchronized void ensureShell() throws Exception {
        if (suProc != null) {
            try {
                suProc.exitValue();
                closeShell();
            } catch (IllegalThreadStateException alive) {
                return;
            }
        }
        suProc = new ProcessBuilder("su").redirectErrorStream(true).start();
        suIn = new BufferedWriter(new OutputStreamWriter(suProc.getOutputStream()), 8192);
        suOut = new BufferedReader(new InputStreamReader(suProc.getInputStream()), 4096);
    }

    private static synchronized void closeShell() {
        try { if (suIn != null) suIn.close(); } catch (Exception ignored) {}
        try { if (suOut != null) suOut.close(); } catch (Exception ignored) {}
        try { if (suProc != null) suProc.destroy(); } catch (Exception ignored) {}
        suIn = null;
        suOut = null;
        suProc = null;
    }

    public static String execRootSync(String cmd) {
        final String marker = "__THOR_DONE_" + System.nanoTime() + "__";
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                ensureShell();
                suIn.write(cmd);
                suIn.write("\necho " + marker + ":$?\n");
                suIn.flush();
                StringBuilder out = new StringBuilder();
                String line;
                while ((line = suOut.readLine()) != null) {
                    if (line.startsWith(marker + ":")) {
                        int code = 0;
                        try {
                            code = Integer.parseInt(line.substring(marker.length() + 1).trim());
                        } catch (NumberFormatException ignored) {}
                        if (code == 0) return null;
                        String msg = out.toString().trim();
                        return "su exit " + code + (msg.isEmpty() ? "" : (": " + msg));
                    }
                    out.append(line).append('\n');
                }
                closeShell();
            } catch (Exception e) {
                closeShell();
                if (attempt == 1) return e.getMessage();
            }
        }
        return "Root shell failed";
    }

    public static void execRootAsync(final String cmd, final RootCallback cb) {
        ROOT_EXEC.execute(() -> {
            String err = execRootSync(cmd);
            if (cb != null) cb.onDone(err);
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        createChannel();
        Notification notif = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notif);
        }

        screenReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!reapplyOnWake) return;
                if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                    String b = wakeBottomCmd;
                    String t = wakeTopCmd;
                    if (b != null && !b.isEmpty()) execRootAsync(b, null);
                    if (t != null && !t.isEmpty()) execRootAsync(t, null);
                }
            }
        };
        registerReceiver(screenReceiver, new IntentFilter(Intent.ACTION_SCREEN_ON));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (screenReceiver != null) {
            try { unregisterReceiver(screenReceiver); } catch (Exception ignored) {}
            screenReceiver = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
            CHANNEL_ID, "Thor Rescreen Background", NotificationManager.IMPORTANCE_MIN
        );
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        Intent stopIntent = new Intent(this, RescreenService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
        );
        return new Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Thor Rescreen Active")
            .setContentText("Persistent root DSI session ready")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(openPi)
            .addAction(new Notification.Action.Builder(null, "Stop", stopPi).build())
            .setOngoing(true)
            .build();
    }
}
