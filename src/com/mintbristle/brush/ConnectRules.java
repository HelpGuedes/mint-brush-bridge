package com.mintbristle.brush;

/**
 * When to connect to the brush, and when to leave it alone. A brush that keeps hanging up is not
 * called again and again: after a few tries its broadcasts have to do, until Connect is pressed.
 * No Android here, so it can be tested on a PC. Times are in milliseconds.
 */
final class ConnectRules {
    static final int TRIES = 3;
    private static final long AWAKE = 3_000, FIRST_PAUSE = 5_000, LONGEST_PAUSE = 60_000;

    private int misses;
    private long notBefore;
    private boolean readOnce; // an idle brush is read once, then left alone
    private boolean listenNow; // it hung up during this brushing: no more tries until it is over

    /** Connect was pressed: a fresh start. */
    void pressed(long now) {
        misses = 0;
        notBefore = now;
        readOnce = listenNow = false;
    }

    /** The connection works: everything was read. */
    void following() { misses = 0; readOnce = true; }

    /** It failed, or ended before everything was read, or ended while brushing. Returns true when this was the last try. */
    boolean missed(long now, boolean brushing) {
        misses++;
        notBefore = now + Math.min(LONGEST_PAUSE, FIRST_PAUSE << Math.min(misses - 1, 6));
        if (brushing) listenNow = true;
        return misses == TRIES;
    }

    void notBrushing() { listenNow = false; }

    boolean gaveUp() { return misses >= TRIES; }

    /** heardAgo: how long since its last broadcast. mustWrite: something waits to be saved to it. */
    boolean want(long now, long heardAgo, boolean brushing, boolean switchedOff, boolean mustWrite) {
        if (heardAgo > AWAKE || now < notBefore || switchedOff || gaveUp()) return false;
        if (mustWrite && !brushing) return true;
        return brushing ? !listenNow : !readOnce;
    }
}
