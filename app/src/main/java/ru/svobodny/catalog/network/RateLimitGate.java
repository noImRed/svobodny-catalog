package ru.svobodny.catalog.network;

import java.io.IOException;
import java.util.function.LongSupplier;

/**
 * Global pause after the RuStore API answers 429 or 503 (reverse-api v2.2 §15.4).
 * The first limited response blocks requests for 60 s; repeated limits extend the
 * pause to 120 s and then 240 s. A successful response resets the sequence.
 * Requests fail fast during the pause instead of sleeping on worker threads.
 */
public final class RateLimitGate {
    /** Thrown when a request is refused because the API asked us to slow down. */
    public static final class RateLimitedException extends IOException {
        public final long retryAfterSeconds;

        RateLimitedException(long retryAfterSeconds) {
            super("Сервер RuStore временно ограничил запросы. Попробуйте через "
                    + Math.max(1, (retryAfterSeconds + 59) / 60) + " мин.");
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    static final long[] PAUSE_SECONDS = {60, 120, 240};

    private final LongSupplier clockMillis;
    private long blockedUntilMillis;
    private int strikes;

    public RateLimitGate() {
        this(System::currentTimeMillis);
    }

    /** @param clockMillis time source in milliseconds (injectable for tests) */
    public RateLimitGate(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /** Throws {@link RateLimitedException} while a pause is in effect. */
    public synchronized void checkAllowed() throws RateLimitedException {
        long remainingMillis = blockedUntilMillis - clockMillis.getAsLong();
        if (remainingMillis > 0) throw new RateLimitedException((remainingMillis + 999) / 1000);
    }

    /** Records a 429/503 answer and starts the next pause in the sequence. */
    public synchronized long onLimited() {
        strikes++;
        long pause = pauseSeconds(strikes);
        blockedUntilMillis = clockMillis.getAsLong() + pause * 1000L;
        return pause;
    }

    /** Records a normal answer; the next limit starts again at 60 s. */
    public synchronized void onSuccess() {
        strikes = 0;
    }

    /** Pause length for the n-th consecutive limited response (1-based). */
    static long pauseSeconds(int strike) {
        return PAUSE_SECONDS[Math.min(Math.max(strike, 1), PAUSE_SECONDS.length) - 1];
    }
}
