package jp.igapyon.mikurdb;

/** Runs in a separate JVM because the watchdog deliberately halts the process. */
public final class WatchdogProbe {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "extend".equals(args[0])) {
            ProcessWatchdog watchdog = ProcessWatchdog.start(200);
            watchdog.setTimeoutMillis(3000);
            Thread.sleep(400);
            return;
        }
        ProcessWatchdog watchdog = ProcessWatchdog.start(5000);
        watchdog.setTimeoutMillis(200);
        if (args.length > 0 && "normal".equals(args[0])) return;
        Thread.sleep(30000);
    }
}
