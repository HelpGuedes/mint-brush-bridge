package com.mintbristle.brush;

/** Run by build.py with plain Java. */
public final class RulesTest {
    private static int checks;

    private static void same(Object expected, Object actual) {
        checks++;
        if (!expected.equals(actual)) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    /** Counts connections while the brush is heard all the time and hangs up at once, every time. */
    private static int tries(ConnectRules rules, long from, long until, boolean brushing) {
        int tries = 0;
        for (long now = from; now < until; now += 250) {
            if (!rules.want(now, 100, brushing, false, false)) continue;
            tries++;
            rules.missed(now + 300, brushing);
        }
        return tries;
    }

    public static void main(String[] args) {
        // What happened on a real iO6: it hung up within half a second, every time.
        ConnectRules rules = new ConnectRules();
        same(3, tries(rules, 0, 10 * 60_000, false));
        same(true, rules.gaveUp());
        same(false, rules.want(11 * 60_000, 100, false, false, true));
        // Pressing Connect gives it three more.
        rules.pressed(11 * 60_000);
        same(true, rules.want(11 * 60_000, 100, false, false, false));
        same(3, tries(rules, 11 * 60_000, 20 * 60_000, false));

        // Hanging up while brushing: listen for the rest of that session, try again at the next.
        rules = new ConnectRules();
        same(1, tries(rules, 0, 120_000, true));
        rules.notBrushing();
        same(true, rules.want(130_000, 100, true, false, false));

        // The pauses grow.
        rules = new ConnectRules();
        same(false, rules.missed(0, false));
        same(false, rules.want(4_900, 100, false, false, false));
        same(true, rules.want(5_000, 100, false, false, false));
        same(false, rules.missed(5_000, false));
        same(false, rules.want(14_900, 100, false, false, false));
        same(true, rules.want(15_000, 100, false, false, false));
        same(true, rules.missed(15_000, false));

        // A working connection: read once while idle, again for brushing and for saving.
        rules = new ConnectRules();
        rules.missed(0, false);
        rules.following();
        same(false, rules.want(60_000, 100, false, false, false));
        same(true, rules.want(60_000, 100, true, false, false));
        same(true, rules.want(60_000, 100, false, false, true));
        same(false, rules.want(60_000, 4_000, true, false, false));
        same(false, rules.want(60_000, 100, true, true, false));

        // The glasses are only borrowed while brushing.
        BorrowRules borrow = new BorrowRules();
        same(false, borrow.need(0));
        for (long now = 0; now < 60_000; now += 500) { borrow.brush(now, BrushCodec.IDLE, true); same(false, borrow.need(now)); }
        borrow.brush(60_000, BrushCodec.BRUSHING, true);
        same(true, borrow.need(60_000));
        // Paused: kept for as long as the session can still go on.
        for (long now = 61_000; now < 120_000; now += 500) borrow.brush(now, BrushCodec.PAUSED, true);
        same(true, borrow.need(120_000));
        same(false, borrow.need(126_000));
        // Switched off: given back after eight seconds, however often it is repeated.
        borrow.brush(200_000, BrushCodec.BRUSHING, true);
        for (long now = 201_000; now < 209_500; now += 500) borrow.brush(now, BrushCodec.IDLE, true);
        same(true, borrow.need(208_900));
        same(false, borrow.need(209_100));
        // Out of reach while brushing: not held for ever.
        borrow.brush(300_000, BrushCodec.BRUSHING, true);
        borrow.brush(310_000, BrushCodec.BRUSHING, false);
        same(false, borrow.need(365_100));
        borrow.message(400_000);
        same(true, borrow.need(407_000));
        same(false, borrow.need(408_100));

        System.out.println(checks + " checks of the connection rules passed");
    }
}
