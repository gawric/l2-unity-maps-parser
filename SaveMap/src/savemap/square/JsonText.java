package savemap.square;

/** Shared JSON text. Parts must not invent a second escape. */
public final class JsonText {
    private JsonText() {
    }

    public static String quote(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
