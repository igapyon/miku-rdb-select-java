package jp.igapyon.mikurdb;

final class QueryLimits {
    static final long MAX_BYTES = 64L * 1024 * 1024;
    static final int MAX_ROWS = 10000;
    static final int FETCH_SIZE = 100;
    static final int QUERY_TIMEOUT_SECONDS = normalizeQueryTimeoutSeconds(180);
    static final int MAX_INPUT_BYTES = 1024 * 1024;
    static int normalizeQueryTimeoutSeconds(int seconds) {
        return seconds > 0 ? seconds : 30;
    }

    private QueryLimits() {}
}
