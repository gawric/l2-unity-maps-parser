package l2unpacker;

final class Progress {
    private Progress() {
    }

    static void report(String message, int current, int total) {
        System.err.println(Json.object(
                "type", "progress",
                "message", message,
                "current", current,
                "total", total
        ));
        System.err.flush();
    }
}
