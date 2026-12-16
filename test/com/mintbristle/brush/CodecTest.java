package com.mintbristle.brush;

import java.util.Arrays;
import java.util.List;

/** Run by build.py with plain Java. */
public final class CodecTest {
    private static int checks;

    private static void same(Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    private static byte[] bytes(String hex) {
        String[] parts = hex.trim().split("[ -]+");
        byte[] out = new byte[parts.length];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(parts[i], 16);
        return out;
    }

    private static String hex(byte[] data) {
        StringBuilder text = new StringBuilder();
        for (byte b : data) text.append(text.length() == 0 ? "" : " ").append(String.format("%02X", b));
        return text.toString();
    }

    public static void main(String[] args) {
        BrushCodec.Brush brush = new BrushCodec.Brush();

        // An iO6, as Bürstli's notes describe it: protocol 8, model 54, brushing, 1:05, too hard.
        same(true, BrushCodec.broadcast(bytes("08 36 52 03 80 01 05 00 02 04 04"), brush));
        same(BrushCodec.BRUSHING, brush.activity);
        same(65, brush.seconds);
        same(BrushCodec.HARD, brush.pressure);
        same(4, brush.series);
        same(true, BrushCodec.broadcast(bytes("08 36 52 09 00 01 06 00 02 04 04"), brush));
        same(BrushCodec.PAUSED, brush.activity);
        same(BrushCodec.OK, brush.pressure);
        same(true, BrushCodec.broadcast(bytes("08 36 52 03 08 01 06 07 02 04 04"), brush));
        same(BrushCodec.UNKNOWN, brush.pressure);
        same(BrushCodec.NONE, brush.mode);
        // Not an iO, too short, or nonsense.
        same(false, BrushCodec.broadcast(bytes("04 20 52 03 00 00 05 01 01 00 04"), brush));
        same(false, BrushCodec.broadcast(bytes("08 36 52 03"), brush));
        same(false, BrushCodec.broadcast(bytes("08 36 52 03 00 01 63 00 02 04 04"), brush));
        same(false, BrushCodec.broadcast(null, brush));

        same(57, BrushCodec.battery(8, bytes("39 10 27")));
        same(86, BrushCodec.headDays(8, bytes("00 56 00 EF 4E 00 00 00 00")));
        same(0xFFFF, BrushCodec.headDays(8, bytes("FF 56 00 EF 4E 00 00 00 00")));
        same(30, BrushCodec.timer(bytes("1E 1E 1E 1E FF FF FF FF")));
        same(0, BrushCodec.timer(bytes("00 FF FF FF FF FF FF FF")));
        same(BrushCodec.NONE, BrushCodec.timer(bytes("1E 1E 14 1E FF FF FF FF")));
        same("23 23 23 23 FF FF FF FF", hex(BrushCodec.timerValue(35)));
        same(0xFF26, BrushCodec.shortId(BrushCodec.uuid(BrushCodec.TIMER)));
        same("a0f0ff26-5047-4d53-8208-4f72616c2d42", BrushCodec.uuid(BrushCodec.TIMER).toString());
        for (int wrong : new int[] {0, 5, 33, 65, 255}) {
            boolean refused = false;
            try { BrushCodec.timerValue(wrong); } catch (IllegalArgumentException e) { refused = true; }
            same(true, refused);
        }

        // MemoMind's own examples (PROTOCOL.md), the second one with our channel instead of channel 1.
        same("FA 00 00 09 01 01 01 01 06", hex(GlassesMessages.heartbeat(1)));
        same("FA 00 00 16 01 0F 28 07 00 00 02 4D 42 01 00 00 03 41 42 43 02 AA", hex(GlassesMessages.toPlugin(1, bytes("41 42 43"))));

        // The same bytes as in the glasses plugin's test.
        brush = new BrushCodec.Brush();
        brush.raw = 3; brush.activity = BrushCodec.BRUSHING; brush.pressure = BrushCodec.GOOD; brush.mode = 0; brush.seconds = 48;
        brush.model = 54; brush.protocol = 8; brush.series = 4; brush.software = 0x52; brush.battery = 57; brush.timer = 30; brush.headDays = 86; brush.rssi = -56;
        same("01 09 03 01 02 00 01 03 01 E0 36 08 04 52 39 1E 00 56 C8", hex(GlassesMessages.brush(3, brush)));

        // Answers: split anywhere, after rubbish, several at once, and in two frames.
        byte[] ok = GlassesMessages.frame(7, 0x0F, 0x28, bytes("08 00 00 01 00 03 00 00 04 00 00 00 00"));
        byte[] notRunning = GlassesMessages.frame(8, 0x0F, 0x28, bytes("08 00 00 01 07 03 00 00 04 00 00 00 00"));
        for (int cut = 1; cut < ok.length; cut++) {
            GlassesMessages.Reader reader = new GlassesMessages.Reader();
            same(0, reader.add(Arrays.copyOf(ok, cut), cut).size());
            List<GlassesMessages.Message> rest = reader.add(Arrays.copyOfRange(ok, cut, ok.length), ok.length - cut);
            same(1, rest.size());
            same(0, rest.get(0).status());
        }
        GlassesMessages.Reader reader = new GlassesMessages.Reader();
        byte[] mixed = bytes("11 FA 22 " + hex(ok) + " " + hex(notRunning));
        List<GlassesMessages.Message> both = reader.add(mixed, mixed.length);
        same(2, both.size());
        same(7, both.get(1).status());
        same(8, both.get(1).event);
        byte[] damaged = ok.clone();
        damaged[8] ^= 1;
        same(0, new GlassesMessages.Reader().add(damaged, damaged.length).size());
        byte[] system = GlassesMessages.frame(1, 1, 1, bytes("06 00 00 01 00"));
        same(0, new GlassesMessages.Reader().add(system, system.length).get(0).status());

        byte[] ask = GlassesMessages.frame(3, 0x0F, 0x29, bytes("07 00 00 02 4D 44 01 00 00 04 01 02 05 23"));
        GlassesMessages.Message asked = new GlassesMessages.Reader().add(ask, ask.length).get(0);
        same("4D 44", hex(asked.field(7)));
        same("01 02 05 23", hex(asked.field(1)));

        System.out.println(checks + " checks passed");
    }
}
