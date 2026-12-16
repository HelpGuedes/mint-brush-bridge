package com.mintbristle.brush;

import java.util.UUID;

/**
 * What an Oral-B iO says over Bluetooth, and the few things this app may say back.
 *
 * Ported from Bürstli's OralBCodec (https://github.com/damnms/buerstli, GPL-3.0, used with its
 * developer's permission), iO brushes only, plus the live values documented by
 * https://github.com/thomasgregg/oralb-ha (MIT). No Android here, so it can be tested on a PC.
 */
final class BrushCodec {
    static final int COMPANY = 0x00DC; // Procter & Gamble

    // Shared with the glasses plugin (session.h, brush_link.h).
    static final int OFF = 0, BRUSHING = 1, PAUSED = 2, IDLE = 3;
    static final int UNKNOWN = 0, LIGHT = 1, GOOD = 2, HARD = 3, OK = 4;
    static final int NONE = 0xFF;

    static final int MODEL = 0xFF02, STATE = 0xFF04, BATTERY = 0xFF05, MODE = 0xFF07, TIME = 0xFF08, PRESSURE = 0xFF0B,
        ACCESS = 0xFF10, COMMAND = 0xFF21, TIMER = 0xFF26, HEAD = 0xFF2D;

    private BrushCodec() {}

    static UUID uuid(int shortId) {
        return UUID.fromString(String.format("a0f0%04x-5047-4d53-8208-4f72616c2d42", shortId));
    }

    /** The short id of one of the brush's own characteristics, or 0. */
    static int shortId(UUID uuid) {
        String text = uuid.toString();
        return text.startsWith("a0f0") && text.endsWith("-5047-4d53-8208-4f72616c2d42") ? Integer.parseInt(text.substring(4, 8), 16) : 0;
    }

    /** Everything known about the brush. */
    static final class Brush {
        int raw = NONE, activity = IDLE, pressure = UNKNOWN, mode = NONE;
        int seconds;
        int model = NONE, protocol = NONE, series = NONE, software = NONE, battery = NONE, timer = NONE, headDays = 0xFFFF, rssi;

        boolean brushing() { return activity == BRUSHING || activity == PAUSED; }
    }

    private static int u(byte[] data, int at) { return data[at] & 0xFF; }

    private static boolean isIo(int model) {
        return model >= 48 && model <= 50 || model >= 52 && model <= 54 || model == 165 || model == 166;
    }

    /** Reads a broadcast (the bytes after the company id). False for anything but an iO. */
    static boolean broadcast(byte[] d, Brush brush) {
        if (d == null || d.length < 9 || u(d, 0) < 6 || !isIo(u(d, 1)) || u(d, 6) > 59) return false;
        brush.protocol = u(d, 0);
        brush.model = u(d, 1);
        brush.software = u(d, 2);
        brush.raw = u(d, 3);
        brush.activity = activity(brush.raw, brush.activity);
        // A pressed button says nothing about pressure; otherwise it only says "too hard" or not.
        brush.pressure = (d[4] & 0x0C) != 0 ? UNKNOWN : (d[4] & 0x80) != 0 ? HARD : OK;
        brush.seconds = u(d, 5) * 60 + u(d, 6);
        brush.mode = mode(u(d, 7));
        if (brush.protocol >= 8 && d.length >= 10) brush.series = u(d, 9);
        return true;
    }

    static int activity(int raw, int before) {
        switch (raw) {
            case 3: return BRUSHING;
            case 9: return PAUSED;
            case 1: case 2: case 4: case 5: case 6: case 7: case 8: case 10: return IDLE;
            case 115: case 116: return OFF;
            default: return before;
        }
    }

    static int mode(int value) { return value <= 6 || value == 11 || value == 12 ? value : NONE; }

    static int pressure(int value) { return value == 0 ? LIGHT : value == 1 ? GOOD : value == 2 ? HARD : UNKNOWN; }

    static int battery(int protocol, byte[] d) {
        if (d.length == 0) return NONE;
        int level = protocol < 4 ? u(d, 0) : u(d, 0) & 0x7F;
        return level <= 100 ? level : NONE;
    }

    static int headDays(int protocol, byte[] d) {
        if (d.length != (protocol >= 7 ? 9 : 5)) return 0xFFFF;
        if (protocol >= 7 ? u(d, 0) >= 0xFE : u(d, 0) > 1) return 0xFFFF;
        return u(d, 1) | u(d, 2) << 8;
    }

    /** Seconds per area when four equal areas are set, 0 when off, NONE otherwise. */
    static int timer(byte[] d) {
        if (d.length != 8) return NONE;
        int count = 0;
        while (count < 8 && u(d, count) != 0xFF) {
            if (d[count] != d[0]) return NONE;
            count++;
        }
        if (count == 1 && d[0] == 0) return 0;
        return count == 4 && d[0] != 0 ? u(d, 0) : NONE;
    }

    // ---- the only writes there are. The brush also takes resets; none are here. ----

    static boolean needsAccess(int protocol) { return protocol >= 7 && protocol <= 9; }
    static byte[] access() { return new byte[] {0x4D, 0x47, 0x53}; }
    static byte[] announceTimer() { return new byte[] {0x2A}; }
    static byte[] timerValue(int seconds) {
        if (seconds < 10 || seconds > 60 || seconds % 5 != 0) throw new IllegalArgumentException(seconds + " s");
        byte s = (byte) seconds, no = (byte) 0xFF;
        return new byte[] {s, s, s, s, no, no, no, no};
    }
}
