package com.mintbristle.brush;

/**
 * When to hold the connection to the glasses. Over the serial way there is room for one app at a
 * time: while this app has it, MemoMind's own app is shown as disconnected and cannot close or
 * update anything. So it is only borrowed for brushing, and given back right after.
 * No Android here, so it can be tested on a PC. Times are in milliseconds.
 */
final class BorrowRules {
    static final long AFTER = 8_000; // long enough for the glasses to hear that brushing ended
    static final long PAUSED = 65_000; // a pause of a minute ends the session on the glasses

    private long until = Long.MIN_VALUE;

    /** Called often with what the brush does now. heard: something from it arrived lately. */
    void brush(long now, int activity, boolean heard) {
        if (heard && activity == BrushCodec.BRUSHING) until = Math.max(until, now + PAUSED);
        else if (heard && activity != BrushCodec.PAUSED) until = Math.min(until, now + AFTER);
    }

    /** Something has to be told to the glasses, whatever the brush does. */
    void message(long now) { until = Math.max(until, now + AFTER); }

    boolean need(long now) { return now < until; }
}
