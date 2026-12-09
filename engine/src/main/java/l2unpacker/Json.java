package l2unpacker;

import java.util.Collection;
import java.util.Iterator;
import java.util.Map;

final class Json {
    private Json() {
    }

    static String object(Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("key/value pairs required");
        }
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        for (int i = 0; i < keyValues.length; i += 2) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(quote(String.valueOf(keyValues[i])));
            sb.append(':');
            sb.append(value(keyValues[i + 1]));
        }
        sb.append('}');
        return sb.toString();
    }

    static String array(Collection<?> items) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        Iterator<?> it = items.iterator();
        while (it.hasNext()) {
            sb.append(value(it.next()));
            if (it.hasNext()) {
                sb.append(',');
            }
        }
        sb.append(']');
        return sb.toString();
    }

    static String value(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Boolean || value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long || value instanceof Float
                || value instanceof Double) {
            return String.valueOf(value);
        }
        if (value instanceof Collection<?>) {
            return array((Collection<?>) value);
        }
        if (value instanceof Map<?, ?>) {
            StringBuilder sb = new StringBuilder();
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(quote(String.valueOf(e.getKey())));
                sb.append(':');
                sb.append(value(e.getValue()));
            }
            sb.append('}');
            return sb.toString();
        }
        String text = String.valueOf(value);
        if (text.length() > 0 && (text.charAt(0) == '{' || text.charAt(0) == '[')) {
            return text;
        }
        return quote(text);
    }

    static String quote(String text) {
        if (text == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(text.length() + 16);
        sb.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 32) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
