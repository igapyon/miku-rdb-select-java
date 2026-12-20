package jp.igapyon.mikurdb;

/** Last-resort process deadline, independent of JDBC and cleanup. */
final class ProcessWatchdog {
    static final int EXIT_CODE = 7;
    private final long started = System.nanoTime();
    private long durationNanos;

    private ProcessWatchdog(long timeoutMillis) {
        durationNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
    }

    static ProcessWatchdog start(long timeoutMillis) {
        ProcessWatchdog instance = new ProcessWatchdog(timeoutMillis);
        Thread thread = new Thread(instance::watch, "process-watchdog");
        thread.setDaemon(true);
        thread.start();
        return instance;
    }

    synchronized void setTimeoutMillis(long timeoutMillis) {
        durationNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        notifyAll();
    }

    private synchronized void watch() {
        for (;;) {
            long remaining = durationNanos - (System.nanoTime() - started);
            if (remaining <= 0) break;
            try { java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining); }
            catch (InterruptedException ignored) { /* Keep the process deadline. */ }
        }
        Runtime.getRuntime().halt(EXIT_CODE);
    }
}
