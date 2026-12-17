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
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.SystemClock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The connection to the glasses, after MemoMind's Bluetooth guide. It documents two ways in, and not
 * which one a given firmware offers while MemoMind's own app is connected. So this tries them in turn,
 * and only counts one as connected once the glasses have answered a heartbeat. Low energy comes first:
 * it can be shared with MemoMind's app. The serial ways cannot, so those are only borrowed.
 */
@SuppressLint("MissingPermission")
@SuppressWarnings("deprecation")
final class GlassesLink extends Thread {
    static final int OFF = 0, TRYING = 1, CONNECTED = 2, NO_PLUGIN = 3, WAITING = 4;
    private static final int LOW_ENERGY = 0, UNSECURED = 1, SECURED = 2;

    interface Listener {
        void onGlasses(int state, String how);
        void onAsked(byte[] payload); // the glasses plugin wants something from this app
        void onLog(String text);
    }

    private interface Pipe {
        void send(byte[] frame) throws IOException;
        void close();
    }

    private static final UUID SERIAL = UUID.fromString("00007033-0000-1000-8000-00805f9b34fb");
    private static final UUID WRITE = UUID.fromString("00002021-0000-1000-8000-00805f9b34fb");
    private static final UUID NOTIFY = UUID.fromString("00002022-0000-1000-8000-00805f9b34fb");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final int NO_ANSWER = -1, NOT_RUNNING = 7;

    private final Context context;
    private final BluetoothAdapter adapter;
    private final BluetoothDevice device;
    private final Listener listener;
    private final BlockingQueue<GlassesMessages.Message> answers = new ArrayBlockingQueue<>(16);
    private final BlockingQueue<byte[]> urgent = new ArrayBlockingQueue<>(8);
    private final GlassesMessages.Reader reader = new GlassesMessages.Reader();
    private final Object news = new Object();

    private volatile boolean running = true;
    private volatile boolean broken;
    private volatile Pipe pipe;
    private byte[] latest; // the newest brush report; older ones are not worth sending
    private int event;
    private int state = -1;
    private volatile boolean needed;
    private int lowEnergyMisses; // after two, it is not asked again until the next start

    GlassesLink(Context context, BluetoothAdapter adapter, BluetoothDevice device, Listener listener) {
        super("glasses");
        this.context = context;
        this.adapter = adapter;
        this.device = device;
        this.listener = listener;
    }

    void report(byte[] payload) { synchronized (news) { latest = payload; news.notifyAll(); } }
    void sendNow(byte[] payload) { urgent.offer(payload); synchronized (news) { news.notifyAll(); } }

    /** Whether there is brushing to pass on. Without it a borrowed connection is given back. */
    void need(boolean now) {
        if (needed == now) return;
        needed = now;
        synchronized (news) { news.notifyAll(); }
    }

    void end() {
        running = false;
        Pipe open = pipe;
        if (open != null) open.close();
        interrupt();
    }

    private void tell(int now, String how) {
        if (now == state) return;
        state = now;
        listener.onGlasses(now, how);
    }

    @Override public void run() {
        long pause = 1_000;
        while (running) {
            for (int way = LOW_ENERGY; running && way <= SECURED; way++) {
                if (way == LOW_ENERGY ? lowEnergyMisses >= 2 : !needed) continue;
                tell(TRYING, "");
                String name = new String[] {"low energy", "serial", "serial, secured"}[way];
                if (!open(way, name)) { if (way == LOW_ENERGY) lowEnergyMisses++; continue; }
                pause = 1_000;
                long since = SystemClock.elapsedRealtime();
                listener.onLog("glasses connected: " + name);
                String why = talk(name, way != LOW_ENERGY);
                long lasted = SystemClock.elapsedRealtime() - since;
                listener.onLog("glasses connection ended after " + lasted / 1000 + " s: " + why);
                // One that does not last is no better than none: the serial way gets its turn.
                if (way == LOW_ENERGY) lowEnergyMisses = lasted > 10_000 ? 0 : lowEnergyMisses + 1;
                break;
            }
            close();
            if (!running) break;
            tell(needed || lowEnergyMisses < 2 ? TRYING : WAITING, "");
            try {
                if (needed) sleep(pause);
                else synchronized (news) { if (!needed) news.wait(lowEnergyMisses < 2 ? 10_000 : 60_000); }
            } catch (InterruptedException e) { break; }
            pause = needed ? Math.min(pause * 2, 10_000) : 1_000;
        }
        close();
        tell(OFF, "");
    }

    private void close() {
        Pipe old = pipe;
        pipe = null;
        if (old != null) old.close();
    }

    private boolean open(int way, String name) {
        broken = false;
        answers.clear();
        try {
            pipe = way == LOW_ENERGY ? new LowEnergy() : new Serial(way == UNSECURED);
            if (ask(GlassesMessages.heartbeat(nextEvent()), 3_000) != 0) throw new IOException("no answer to the heartbeat");
            return true;
        } catch (IOException | InterruptedException e) {
            if (running) listener.onLog("glasses, " + name + ": " + e.getMessage());
            close();
            return false;
        }
    }

    private int nextEvent() { event = event % 255 + 1; return event; }

    /** Sends and waits for the answer to exactly this message. */
    private int ask(byte[] frame, long wait) throws IOException, InterruptedException {
        answers.clear();
        pipe.send(frame);
        long until = SystemClock.elapsedRealtime() + wait;
        for (long left = wait; left > 0 && !broken; left = until - SystemClock.elapsedRealtime()) {
            GlassesMessages.Message answer = answers.poll(Math.min(left, 250), TimeUnit.MILLISECONDS);
            // An empty answer only means "go on sending".
            if (answer == null || answer.event != (frame[4] & 0xFF) || answer.body.length == 0) continue;
            return answer.status();
        }
        return NO_ANSWER;
    }

    /** Returns why it ended. */
    private String talk(String name, boolean borrowed) {
        int silent = 0;
        long beat = SystemClock.elapsedRealtime();
        int told = 0;
        try {
            while (running && !broken) {
                if (borrowed && !needed && urgent.isEmpty()) return "given back to the MemoMind app";
                byte[] payload = urgent.poll();
                if (payload == null) {
                    synchronized (news) {
                        if (latest == null && urgent.isEmpty()) news.wait(1_000);
                        payload = latest;
                        latest = null;
                    }
                }
                int status;
                if (payload != null) status = ask(GlassesMessages.toPlugin(nextEvent(), payload), 2_000);
                else if (SystemClock.elapsedRealtime() - beat > 10_000) status = ask(GlassesMessages.heartbeat(nextEvent()), 2_000);
                else continue;
                beat = SystemClock.elapsedRealtime();
                if (status == NO_ANSWER) {
                    if (++silent >= 4) return "no more answers";
                    continue;
                }
                silent = 0;
                if (payload == null) continue;
                if (status != 0 && status != told) listener.onLog("glasses plugin answered " + status + (status == NOT_RUNNING ? ": not running" : ""));
                told = status;
                tell(status == 0 ? CONNECTED : NO_PLUGIN, name);
            }
        } catch (IOException | InterruptedException e) {
            return running ? String.valueOf(e.getMessage()) : "stopped";
        }
        return running ? "the glasses hung up" : "stopped";
    }

    private void received(byte[] data, int count) {
        for (GlassesMessages.Message message : reader.add(data, count)) {
            if (message.service == GlassesMessages.PLUGIN && message.command == GlassesMessages.FROM_PLUGIN) {
                byte[] channel = message.field(7);
                byte[] payload = message.field(1);
                if (channel != null && channel.length == 2 && payload != null
                    && ((channel[0] & 0xFF) << 8 | channel[1] & 0xFF) == GlassesMessages.OUR_CHANNEL) listener.onAsked(payload);
            } else answers.offer(message);
        }
    }

    // ---- Classic Bluetooth, a serial line ----

    private final class Serial implements Pipe {
        private final BluetoothSocket socket;
        private volatile boolean closed;
        private final OutputStream out;

        Serial(boolean unsecured) throws IOException {
            socket = unsecured ? device.createInsecureRfcommSocketToServiceRecord(SERIAL) : device.createRfcommSocketToServiceRecord(SERIAL);
            try {
                socket.connect();
                out = socket.getOutputStream();
            } catch (IOException e) {
                try { socket.close(); } catch (IOException ignored) { /* it never opened */ }
                throw e;
            }
            Thread listen = new Thread(this::listen, "glasses-in");
            listen.setDaemon(true);
            listen.start();
        }

        private void listen() {
            byte[] buffer = new byte[1024];
            try (InputStream in = socket.getInputStream()) {
                for (int count; (count = in.read(buffer)) >= 0;) received(buffer, count);
            } catch (IOException e) { /* closed */ }
            if (!closed) broken = true; // the glasses hung up, not us
        }

        @Override public void send(byte[] frame) throws IOException { out.write(frame); out.flush(); }
        @Override public void close() { closed = true; try { socket.close(); } catch (IOException ignored) { /* closed anyway */ } }
    }

    // ---- Bluetooth Low Energy ----

    private final class LowEnergy extends BluetoothGattCallback implements Pipe {
        private final BlockingQueue<Integer> steps = new ArrayBlockingQueue<>(8);
        private final BluetoothGatt gatt;
        private BluetoothGattCharacteristic write;
        private int limit = 20;

        LowEnergy() throws IOException, InterruptedException {
            gatt = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) throw new IOException("Android refused");
            try {
                await("connection", 8_000);
                steps.clear();
                if (gatt.requestMtu(247)) await("message size", 4_000);
                steps.clear();
                if (!gatt.discoverServices()) throw new IOException("services refused");
                await("services", 10_000);
                BluetoothGattCharacteristic notify = null;
                for (BluetoothGattService service : gatt.getServices()) {
                    if (service.getCharacteristic(WRITE) != null && service.getCharacteristic(NOTIFY) != null) {
                        write = service.getCharacteristic(WRITE);
                        notify = service.getCharacteristic(NOTIFY);
                    }
                }
                if (notify == null) throw new IOException("these glasses have no open low energy service");
                BluetoothGattDescriptor descriptor = notify.getDescriptor(CCCD);
                if (descriptor == null || !gatt.setCharacteristicNotification(notify, true)) throw new IOException("no answers possible");
                descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                steps.clear();
                if (!gatt.writeDescriptor(descriptor)) throw new IOException("subscription refused");
                await("subscription", 5_000);
            } catch (IOException | InterruptedException e) {
                close();
                throw e;
            }
        }

        private void await(String what, long wait) throws IOException, InterruptedException {
            Integer status = steps.poll(wait, TimeUnit.MILLISECONDS);
            if (status == null) throw new IOException(what + ": no answer");
            if (status != 0) throw new IOException(what + ": status " + status);
        }

        @Override public void send(byte[] frame) throws IOException {
            if (frame.length > limit) throw new IOException("message of " + frame.length + " bytes, only " + limit + " fit");
            write.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            write.setValue(frame);
            steps.clear();
            if (!gatt.writeCharacteristic(write)) throw new IOException("write refused");
            try { await("write", 5_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("stopped"); }
        }

        @Override public void close() { gatt.disconnect(); gatt.close(); }

        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int now) {
            if (now == BluetoothProfile.STATE_CONNECTED) steps.offer(0);
            else { broken = true; steps.offer(status == 0 ? -1 : status); }
        }
        @Override public void onMtuChanged(BluetoothGatt g, int mtu, int status) { if (status == 0) limit = mtu - 3; steps.offer(0); }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) { steps.offer(status); }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) { steps.offer(status); }
        @Override public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) { steps.offer(status); }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            byte[] value = c.getValue();
            if (value != null) received(value, value.length);
        }
    }
}
