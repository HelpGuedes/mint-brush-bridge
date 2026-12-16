package com.mintbristle.brush;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * MemoMind's public "GM" messages, as far as this app needs them: a heartbeat, and messages to the
 * running glasses plugin. From GlassSDK/docs/PROTOCOL.md and BLUETOOTH_DEVELOPER_GUIDE.md.
 * No Android here, so it can be tested on a PC.
 */
final class GlassesMessages {
    static final int SYSTEM = 0x01, HEARTBEAT = 0x01;
    static final int PLUGIN = 0x0F, TO_PLUGIN = 0x28, FROM_PLUGIN = 0x29;
    static final int PLUGIN_CHANNEL = 0x4D42, OUR_CHANNEL = 0x4D44;

    private static final int MAX_FRAME = 512;

    private GlassesMessages() {}

    // ---- out ----

    static byte[] frame(int event, int service, int command, byte[] body) {
        int length = body.length + 9;
        if (length > MAX_FRAME) throw new IllegalArgumentException("message too long");
        byte[] out = new byte[length];
        out[0] = (byte) 0xFA;
        out[2] = (byte) (length >> 8);
        out[3] = (byte) length;
        out[4] = (byte) event;
        out[5] = (byte) service;
        out[6] = (byte) command;
        System.arraycopy(body, 0, out, 7, body.length);
        int sum = 0;
        for (int i = 0; i < length - 2; i++) sum += out[i] & 0xFF;
        out[length - 2] = (byte) (sum >> 8);
        out[length - 1] = (byte) sum;
        return out;
    }

    static byte[] heartbeat(int event) { return frame(event, SYSTEM, HEARTBEAT, new byte[0]); }

    static byte[] toPlugin(int event, byte[] payload) {
        byte[] body = new byte[10 + payload.length];
        body[0] = 7; // INT16 channel
        body[3] = 2;
        body[4] = (byte) (PLUGIN_CHANNEL >> 8);
        body[5] = (byte) PLUGIN_CHANNEL;
        body[6] = 1; // BYTES
        body[8] = (byte) (payload.length >> 8);
        body[9] = (byte) payload.length;
        System.arraycopy(payload, 0, body, 10, payload.length);
        return frame(event, PLUGIN, TO_PLUGIN, body);
    }

    /** link: 1 searching, 2 connecting, 3 connected, 4 hearing broadcasts. The plugin's on_brush() reads this. */
    static byte[] brush(int link, BrushCodec.Brush b) {
        int tenths = Math.min(0xFFFF, b.seconds * 10);
        return new byte[] {1, 9, (byte) link, (byte) b.activity, (byte) b.pressure, (byte) b.mode, (byte) (link == 3 ? 1 : 2), (byte) b.raw,
            (byte) (tenths >> 8), (byte) tenths, (byte) b.model, (byte) b.protocol, (byte) b.series, (byte) b.software, (byte) b.battery,
            (byte) b.timer, (byte) (b.headDays >> 8), (byte) b.headDays, (byte) b.rssi};
    }

    /** result: 1 saved, 2 not applied, 3 failed, 4 no brush. */
    static byte[] saved(int request, int result, int seconds) {
        return new byte[] {1, 10, (byte) request, (byte) result, (byte) seconds};
    }

    // ---- in ----

    static final class Message {
        int event, service, command;
        byte[] body;

        /** The value of the first field of this type, or null. */
        byte[] field(int type) {
            for (int at = 0; at + 4 <= body.length;) {
                int size = (body[at + 1] & 0xFF) << 16 | (body[at + 2] & 0xFF) << 8 | body[at + 3] & 0xFF;
                if (at + 4 + size > body.length) return null;
                if (body[at] == type) return java.util.Arrays.copyOfRange(body, at + 4, at + 4 + size);
                at += 4 + size;
            }
            return null;
        }

        /** For an answer: 0 when all is well, the plugin's or system's error otherwise, -1 without one. */
        int status() {
            byte[] value = field(service == PLUGIN ? 8 : 6);
            if (value == null) value = field(6);
            return value == null || value.length != 1 ? -1 : value[0] & 0xFF;
        }
    }

    /** Takes bytes as they come, and gives whole messages. Long ones arrive in several frames. */
    static final class Reader {
        private byte[] waiting = new byte[0];
        private Message open;
        private int openLength, openNext;
        private final ByteArrayOutputStream body = new ByteArrayOutputStream();

        List<Message> add(byte[] data, int count) {
            List<Message> messages = new ArrayList<>();
            byte[] all = new byte[waiting.length + count];
            System.arraycopy(waiting, 0, all, 0, waiting.length);
            System.arraycopy(data, 0, all, waiting.length, count);
            int at = 0;
            while (all.length - at >= 9) {
                int head = all[at] & 0xFF;
                int logical = (all[at + 1] & 0xFF) << 16 | (all[at + 2] & 0xFF) << 8 | all[at + 3] & 0xFF;
                boolean first = head == 0xFA;
                boolean next = open != null && head == openNext && logical == openLength;
                if (!first && !next || logical < 9 || logical > 80 * 1024) { at++; continue; }
                int rest = logical - 9 - (first ? 0 : body.size());
                int size = frameSize(all, at, Math.min(rest, MAX_FRAME - 9) + 9);
                if (size == 0) break; // not all here yet
                if (size < 0) { at++; continue; }
                if (first) {
                    open = new Message();
                    open.event = all[at + 4] & 0xFF;
                    open.service = all[at + 5] & 0xFF;
                    open.command = all[at + 6] & 0xFF;
                    openLength = logical;
                    openNext = 1;
                    body.reset();
                } else openNext++;
                body.write(all, at + 7, size - 9);
                at += size;
                if (body.size() >= openLength - 9) {
                    open.body = body.toByteArray();
                    messages.add(open);
                    open = null;
                }
            }
            waiting = java.util.Arrays.copyOfRange(all, at, all.length);
            return messages;
        }

        /** The frame's size, 0 when bytes are missing, -1 when the sum is wrong. */
        private static int frameSize(byte[] all, int at, int size) {
            if (all.length - at < size) return 0;
            int sum = 0;
            for (int i = at; i < at + size - 2; i++) sum += all[i] & 0xFF;
            return (sum & 0xFFFF) == ((all[at + size - 2] & 0xFF) << 8 | all[at + size - 1] & 0xFF) ? size : -1;
        }
    }
}
