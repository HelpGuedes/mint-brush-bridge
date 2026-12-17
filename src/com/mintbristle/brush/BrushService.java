package com.mintbristle.brush;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/** Keeps reading the brush and passing it to the glasses while the phone is in a pocket. */
public final class BrushService extends Service implements BrushReader.Listener {
    static final String STOP = "stop", CONNECT = "connect";
    private static final String CHANNEL = "brush";

    /** The running service, for the screen. Only touched on the main thread. */
    static BrushService running;
    private static final ArrayDeque<String> LOG = new ArrayDeque<>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private BrushReader reader;
    private GlassesLink glasses;
    int glassesState = GlassesLink.OFF;
    String glassesHow = "";
    private final BorrowRules borrow = new BorrowRules();
    private byte[] sent = new byte[0];
    private long sentAt;

    static void log(String text) {
        synchronized (LOG) {
            LOG.addFirst(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + " " + text);
            while (LOG.size() > 300) LOG.removeLast();
        }
        android.util.Log.i("MintBrush", text);
    }

    static String logText() { synchronized (LOG) { return String.join("\n", LOG); } }

    int brushLink() { return reader == null ? 0 : reader.link(); }
    boolean listenOnly() { return reader != null && reader.gaveUp(); }
    boolean brushPaired() { return reader != null && reader.paired(); }
    BrushCodec.Brush brush() { return reader == null ? new BrushCodec.Brush() : reader.brush(); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action)) { stopSelf(); return START_NOT_STICKY; }
        if (reader == null && !begin()) { stopSelf(); return START_NOT_STICKY; }
        if (CONNECT.equals(action)) reader.connect();
        return START_NOT_STICKY;
    }

    @SuppressLint("MissingPermission")
    private boolean begin() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Brush connection", NotificationManager.IMPORTANCE_LOW));
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            else startForeground(1, notification());
        } catch (RuntimeException e) { log("could not start: " + e.getMessage()); return false; }
        BluetoothManager bluetooth = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = bluetooth == null ? null : bluetooth.getAdapter();
        if (adapter == null) { log("this phone has no Bluetooth"); return false; }
        running = this;
        reader = new BrushReader(this, adapter, handler, this);
        reader.start();
        log("started");
        openGlasses(adapter);
        handler.post(tick);
        return true;
    }

    void openGlasses(BluetoothAdapter adapter) {
        if (glasses != null) glasses.end();
        glasses = null;
        glassesState = GlassesLink.OFF;
        BluetoothDevice device = MainActivity.chosenGlasses(this, adapter);
        if (device == null) { log("no glasses chosen"); return; }
        glasses = new GlassesLink(this, adapter, device, new GlassesLink.Listener() {
            @Override public void onGlasses(int state, String how) { handler.post(() -> { glassesState = state; glassesHow = how; }); }
            @Override public void onAsked(byte[] payload) { handler.post(() -> asked(payload)); }
            @Override public void onLog(String text) { log(text); }
        });
        glasses.start();
    }

    /** The glasses plugin passes on what was pressed in its phone app: 1 connect, 2 save the timer. */
    private void asked(byte[] p) {
        if (reader == null || p.length < 4 || p[0] != 1) return;
        if (p[1] == 1) reader.connect();
        int seconds = p[3] & 0xFF;
        if (p[1] == 2 && seconds >= 10 && seconds <= 60 && seconds % 5 == 0) reader.saveTimer(p[2] & 0xFF, seconds);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (reader == null) return;
            pass(false);
            handler.postDelayed(this, 500);
        }
    };

    /** A change goes out at once; otherwise every second while brushing, and every three to say we are here. */
    private void pass(boolean news) {
        if (glasses == null) return;
        boolean heard = reader.link() == BrushReader.CONNECTED || reader.link() == BrushReader.HEARING;
        borrow.brush(SystemClock.elapsedRealtime(), reader.brush().activity, heard);
        glasses.need(borrow.need(SystemClock.elapsedRealtime()));
        if (!reader.timeKnown()) return;
        byte[] payload = GlassesMessages.brush(reader.link(), reader.brush());
        long now = SystemClock.elapsedRealtime();
        boolean changed = !Arrays.equals(payload, sent);
        long gap = reader.brush().brushing() ? 1_000 : 3_000;
        if (!(news && changed) && now - sentAt < gap) return;
        sent = payload;
        sentAt = now;
        glasses.report(payload);
    }

    @Override public void onBrush(int link, BrushCodec.Brush brush) { pass(true); }
    @Override public void onSaved(int request, int result, int seconds) {
        if (glasses == null) return;
        borrow.message(SystemClock.elapsedRealtime());
        glasses.need(true);
        glasses.sendNow(GlassesMessages.saved(request, result, seconds));
    }
    @Override public void onLog(String text) { log(text); }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, BrushService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.tooth)
            .setContentTitle("Reading your brush")
            .setContentText("Passing it to your glasses")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
            .build();
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (reader != null) { reader.stop(); log("stopped"); }
        if (glasses != null) glasses.end();
        reader = null;
        glasses = null;
        if (running == this) running = null;
        super.onDestroy();
    }

    static void start(Context context, String action) {
        context.startForegroundService(new Intent(context, BrushService.class).setAction(action));
    }
}
