package l2unpacker;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Args {
    final String command;
    private final Map<String, String> options = new LinkedHashMap<>();
    private final List<String> positionals = new ArrayList<>();

    private Args(String command) {
        this.command = command;
    }

    static Args parse(String[] raw) {
        if (raw == null || raw.length == 0) {
            throw new IllegalArgumentException(
                    "command required: info | inspect | export | export-effects | map-emitters | dump | decrypt | staticmesh-masks | map-staticmesh-masks | map-staticmesh-vertices | terrain-normals");
        }
        Args args = new Args(raw[0].toLowerCase());
        for (int i = 1; i < raw.length; i++) {
            String token = raw[i];
            if (token.startsWith("--")) {
                String key = token.substring(2);
                if (i + 1 >= raw.length) {
                    throw new IllegalArgumentException("missing value for --" + key);
                }
                args.options.put(key, raw[++i]);
            } else {
                args.positionals.add(token);
            }
        }
        return args;
    }

    String require(String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing --" + key);
        }
        return value;
    }

    String get(String key) {
        return options.get(key);
    }

    String get(String key, String fallback) {
        String value = options.get(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
