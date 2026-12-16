package com.mintbristle.brush;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.UUID;

/**
 * Finds the brush and follows it. The same rules as the glasses plugin's brush_link.c: connect for
 * live values; if the brush drops the connection while brushing, read its broadcasts for the rest of
 * that session; leave an idle brush alone after reading it once. Everything runs on one handler.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation") // the older callbacks work on every Android version
final class BrushReader {
    static final int SEARCHING = 1, CONNECTING = 2, CONNECTED = 3, HEARING = 4;

    interface Listener {
        void onBrush(int link, BrushCodec.Brush brush);
        void onSaved(int request, int result, int seconds);
        void onLog(String text);
    }

    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final long HEARD = 10_000, OPERATION = 8_000, CONNECT = 15_000;
    private static final long SETTLE = 600; // give a new connection a moment before asking for anything
    private static final long SCAN_AGAIN = 20 * 60_000; // Android slows down scans that run for half an hour
    private static final long SAVE_WAIT = 115_000;

    private static final class Step {
        final char what; // s subscribe, r read, w write
        final int target;
        final boolean required;
        final byte[] value;
        Step(char what, int target, boolean required, byte[] value) { this.what = what; this.target = target; this.required = required; this.value = value; }
    }

    private final Context context;
    private final BluetoothAdapter adapter;
    private final Handler handler;
    private final Listener listener;
    private final BrushCodec.Brush brush = new BrushCodec.Brush();
    private final ArrayDeque<Step> steps = new ArrayDeque<>();

    private final ConnectRules rules = new ConnectRules();
    private boolean running, scanning, connected, following, timeFresh;
    private int loggedRaw = -1;
    private long loggedAt;
    private String address; // the brush being followed
    private BluetoothGatt gatt;
    private Step waiting;
    private long waitingSince, heardAt, scanSince, timeAt, connectSince;
    private int saveRequest = -1, saveSeconds;
    private long saveSince;
    private boolean saving;

    BrushReader(Context context, BluetoothAdapter adapter, Handler handler, Listener listener) {
        this.context = context;
        this.adapter = adapter;
        this.handler = handler;
        this.listener = listener;
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    // ---- outside ----

    void start() {
        if (running) return;
        running = true;
        heardAt = now() - HEARD * 10;
        handler.post(tick);
    }

    void stop() {
        running = false;
        handler.removeCallbacks(tick);
        stopScan();
        closeGatt();
    }

    /** Look for it now and connect, also when it was left alone before. */
    void connect() {
        rules.pressed(now());
        if (gatt == null) listener.onLog("looking for the brush");
    }

    void saveTimer(int request, int seconds) {
        if (saveRequest >= 0) finishSave(3);
        saveRequest = request;
        saveSeconds = seconds;
        saveSince = now();
        listener.onLog("saving " + seconds + " s to the brush");
    }

    int link() {
        if (connected) return CONNECTED;
        if (gatt != null) return CONNECTING;
        return now() - heardAt < HEARD && brush.activity != BrushCodec.OFF ? HEARING : SEARCHING;
    }

    BrushCodec.Brush brush() { return brush; }

    // ---- every quarter second ----

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            decide(now());
            handler.postDelayed(this, 250);
        }
    };

    private void decide(long now) {
        if (!adapter.isEnabled()) { scanning = false; closeGatt(); return; }
        if (saveRequest >= 0 && !saving && now - saveSince > SAVE_WAIT) finishSave(now - heardAt < SAVE_WAIT ? 3 : 4);
        if (gatt != null) {
            if (!connected && now - connectSince > CONNECT) { failed("no connection"); return; }
            if (waiting != null && now - waitingSince > OPERATION) { failed("no answer about " + Integer.toHexString(waiting.target)); return; }
            if (connected && following && waiting == null) {
                if (saveRequest >= 0 && !brush.brushing()) startSave();
                else if (brush.activity == BrushCodec.BRUSHING && now - timeAt > 1_500) { timeAt = now; add('r', BrushCodec.TIME, false, null); next(); }
            }
            return;
        }
        if (wantConnection(now)) { openGatt(now); return; }
        if (scanning && now - scanSince > SCAN_AGAIN) stopScan();
        if (!scanning) startScan(now);
    }

    private boolean wantConnection(long now) {
        return address != null && rules.want(now, now - heardAt, brush.brushing(), brush.activity == BrushCodec.OFF, saveRequest >= 0);
    }

    /** True when its connections keep failing and only its broadcasts are used. */
    boolean gaveUp() { return rules.gaveUp(); }

    /** The brush needs no pairing, and an old one can make Android cut every connection. */
    boolean paired() { return address != null && adapter.isEnabled() && adapter.getRemoteDevice(address).getBondState() != BluetoothDevice.BOND_NONE; }

    private void missed() {
        if (rules.missed(now(), brush.brushing())) {
            listener.onLog("the brush keeps hanging up: reading its broadcasts instead");
            if (paired()) listener.onLog("the brush is paired with this phone; remove it in the Bluetooth settings");
        }
    }

    // ---- broadcasts ----

    private void startScan(long now) {
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null || now - scanSince < 7_000 && scanSince != 0) return; // Android allows five starts in 30 s
        scanSince = now;
        // The filter also keeps the scan going while the screen is off.
        ScanFilter filter = new ScanFilter.Builder().setManufacturerData(BrushCodec.COMPANY, new byte[0]).build();
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try {
            scanner.startScan(Collections.singletonList(filter), settings, scan);
            scanning = true;
        } catch (RuntimeException e) { listener.onLog("scan refused: " + e.getMessage()); }
    }

    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        try {
            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner != null) scanner.stopScan(scan);
        } catch (RuntimeException e) { listener.onLog("scan stop: " + e.getMessage()); }
    }

    private final ScanCallback scan = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult result) { handler.post(() -> heard(result)); }
        @Override public void onScanFailed(int code) { handler.post(() -> { scanning = false; listener.onLog("scan failed, code " + code); }); }
    };

    private void heard(ScanResult result) {
        ScanRecord record = result.getScanRecord();
        if (!running || record == null || gatt != null) return;
        String from = result.getDevice().getAddress();
        long now = now();
        if (address != null && !address.equals(from) && now - heardAt < 30_000) return; // somebody else's brush
        if (!BrushCodec.broadcast(record.getManufacturerSpecificData(BrushCodec.COMPANY), brush)) return;
        if (!from.equals(address)) listener.onLog("brush found, model " + brush.model + ", protocol " + brush.protocol + ", " + result.getRssi() + " dBm");
        address = from;
        heardAt = now;
        brush.rssi = result.getRssi();
        if (!brush.brushing()) rules.notBrushing();
        logBroadcast(record.getManufacturerSpecificData(BrushCodec.COMPANY), now);
        listener.onBrush(link(), brush);
    }

    /** One line when the brush changes what it does, and every ten seconds while brushing. */
    private void logBroadcast(byte[] data, long now) {
        if (brush.raw == loggedRaw && !(brush.activity == BrushCodec.BRUSHING && now - loggedAt > 10_000)) return;
        loggedRaw = brush.raw;
        loggedAt = now;
        StringBuilder hex = new StringBuilder();
        for (byte b : data) hex.append(String.format(" %02X", b));
        listener.onLog("broadcast: state " + brush.raw + ", " + brush.seconds + " s," + hex);
    }

    // ---- connection ----

    private void openGatt(long now) {
        stopScan();
        connectSince = now;
        listener.onLog((brush.brushing() ? "connecting while brushing" : "connecting") + (paired() ? " (paired with this phone)" : ""));
        BluetoothDevice device = adapter.getRemoteDevice(address);
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler);
        if (gatt == null) { missed(); return; }
        listener.onBrush(CONNECTING, brush);
    }

    private void closeGatt() {
        BluetoothGatt old = gatt;
        gatt = null;
        connected = following = false;
        waiting = null;
        steps.clear();
        if (old != null) { old.disconnect(); old.close(); }
    }

    private void failed(String why) {
        listener.onLog("brush connection failed: " + why);
        missed();
        if (saving) finishSave(3);
        closeGatt();
    }

    private void add(char what, int target, boolean required, byte[] value) { steps.add(new Step(what, target, required, value)); }

    private void next() {
        while (gatt != null && waiting == null && !steps.isEmpty()) {
            Step step = steps.poll();
            BluetoothGattCharacteristic c = find(step.target);
            boolean sent = false;
            if (c != null) {
                waiting = step;
                waitingSince = now();
                if (step.what == 'r') sent = gatt.readCharacteristic(c);
                else if (step.what == 's') sent = subscribe(c);
                else {
                    c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                    c.setValue(step.value);
                    sent = gatt.writeCharacteristic(c);
                }
            }
            if (sent) return;
            waiting = null;
            if (step.required) { refused(step, c == null ? "the brush has no " : "Android refused "); return; }
        }
        if (gatt != null && waiting == null && !following) {
            following = true;
            rules.following();
            listener.onLog("following the brush, battery " + (brush.battery == BrushCodec.NONE ? "unknown" : brush.battery + " %"));
            listener.onBrush(CONNECTED, brush);
        }
    }

    private void refused(Step step, String why) {
        String what = why + Integer.toHexString(step.target);
        if (saving) { listener.onLog(what); steps.clear(); finishSave(3); } else failed(what);
    }

    private boolean subscribe(BluetoothGattCharacteristic c) {
        BluetoothGattDescriptor descriptor = c.getDescriptor(CCCD);
        if (descriptor == null || !gatt.setCharacteristicNotification(c, true)) return false;
        boolean notify = (c.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0;
        descriptor.setValue(notify ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE);
        return gatt.writeDescriptor(descriptor);
    }

    private BluetoothGattCharacteristic find(int shortId) {
        UUID uuid = BrushCodec.uuid(shortId);
        for (BluetoothGattService service : gatt.getServices()) {
            BluetoothGattCharacteristic c = service.getCharacteristic(uuid);
            if (c != null) return c;
        }
        return null;
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int state) {
            handler.post(() -> {
                if (g != gatt) return;
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    connected = true;
                    waiting = new Step('d', 0xFF00, true, null);
                    waitingSince = now();
                    listener.onLog("connected after " + (now() - connectSince) + " ms");
                    handler.postDelayed(() -> { if (g == gatt && !g.discoverServices()) failed("services refused"); }, SETTLE);
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    if (!connected) { failed("status " + status); return; }
                    String at = waiting != null ? (waiting.what == 'd' ? " while listing services" : " at " + Integer.toHexString(waiting.target)) : "";
                    boolean expected = following && !brush.brushing();
                    listener.onLog("brush hung up after " + (now() - connectSince) + " ms" + at + ", status " + status);
                    // An idle brush hangs up by itself after half a minute. Anything else went wrong.
                    if (!expected) missed();
                    if (saving) finishSave(3);
                    closeGatt();
                }
            });
        }

        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            handler.post(() -> {
                if (g != gatt) return;
                waiting = null;
                if (status != BluetoothGatt.GATT_SUCCESS) { failed("services, status " + status); return; }
                add('s', BrushCodec.STATE, true, null);
                add('s', BrushCodec.TIME, true, null);
                add('s', BrushCodec.PRESSURE, false, null);
                add('s', BrushCodec.MODE, false, null);
                for (int what : new int[] {BrushCodec.MODEL, BrushCodec.PRESSURE, BrushCodec.MODE}) add('r', what, false, null);
                add('r', BrushCodec.STATE, true, null);
                for (int what : new int[] {BrushCodec.TIME, BrushCodec.BATTERY, BrushCodec.TIMER, BrushCodec.HEAD}) add('r', what, false, null);
                next();
            });
        }

        @Override public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            byte[] value = c.getValue();
            handler.post(() -> done(g, status, value));
        }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { handler.post(() -> done(g, status, null)); }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { handler.post(() -> done(g, status, null)); }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] value = c.getValue();
            int what = BrushCodec.shortId(c.getUuid());
            handler.post(() -> { if (g == gatt && value != null) value(what, value); });
        }
    };

    private void done(BluetoothGatt g, int status, byte[] value) {
        if (g != gatt || waiting == null) return;
        Step step = waiting;
        waiting = null;
        if (status != BluetoothGatt.GATT_SUCCESS) {
            if (step.required) { refused(step, "status " + status + " for "); return; }
            listener.onLog("brush refused " + Integer.toHexString(step.target) + ", status " + status);
        } else if (value != null) {
            value(step.target, value);
            if (saving && step.target == BrushCodec.TIMER) finishSave(brush.timer == saveSeconds ? 1 : 2);
        }
        next();
    }

    // ---- values ----

    private void value(int what, byte[] d) {
        if (d.length == 0) return;
        int first = d[0] & 0xFF;
        switch (what) {
            case BrushCodec.MODEL:
                if (d.length >= 3) { brush.model = first; brush.protocol = d[1] & 0xFF; brush.software = d[2] & 0xFF; }
                return;
            case BrushCodec.BATTERY: brush.battery = BrushCodec.battery(brush.protocol, d); return;
            case BrushCodec.TIMER: brush.timer = BrushCodec.timer(d); return;
            case BrushCodec.HEAD: brush.headDays = BrushCodec.headDays(brush.protocol, d); return;
            case BrushCodec.STATE: {
                boolean before = brush.brushing();
                brush.raw = first;
                brush.activity = BrushCodec.activity(first, brush.activity);
                if (brush.activity == BrushCodec.BRUSHING && !before) {
                    // The time still shows the last session until the first new second.
                    timeFresh = false;
                    timeAt = now();
                    listener.onLog("brushing started");
                }
                if (!brush.brushing()) rules.notBrushing();
                break;
            }
            case BrushCodec.TIME:
                if (d.length < 2 || (d[1] & 0xFF) > 59) return;
                brush.seconds = first * 60 + (d[1] & 0xFF);
                timeAt = now();
                timeFresh = true;
                break;
            case BrushCodec.PRESSURE: brush.pressure = BrushCodec.pressure(first); break;
            case BrushCodec.MODE: brush.mode = BrushCodec.mode(first); break;
            default: return;
        }
        heardAt = now();
        if (brush.activity != BrushCodec.BRUSHING || timeFresh) listener.onBrush(CONNECTED, brush);
    }

    /** False while the brush just started and its time is still the last session's. */
    boolean timeKnown() { return !connected || brush.activity != BrushCodec.BRUSHING || timeFresh; }

    // ---- saving, as the official app and Bürstli: key, announcement, value, read back ----

    private void startSave() {
        saving = true;
        if (BrushCodec.needsAccess(brush.protocol)) add('w', BrushCodec.ACCESS, true, BrushCodec.access());
        add('w', BrushCodec.COMMAND, true, BrushCodec.announceTimer());
        add('w', BrushCodec.TIMER, true, BrushCodec.timerValue(saveSeconds));
        add('r', BrushCodec.TIMER, true, null);
        next();
    }

    private void finishSave(int result) {
        int request = saveRequest;
        saveRequest = -1;
        saving = false;
        listener.onLog(new String[] {"", "timer saved", "brush kept its old timer", "timer not saved", "no brush to save to"}[result]);
        listener.onSaved(request, result, brush.timer);
    }
}
