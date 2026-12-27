package dev.dispatch;

import java.util.*;

/**
 * Deliberately small JSON codec for this HTTP contract: requests contain a JSON
 * object with string values. Reject duplicate keys, malformed escapes and
 * trailing data. A general application should use a mature serialization library.
 */
final class Json {
    private Json() { }

    static Map<String, String> parseObject(String text) {
        var parser = new Parser(text);
        parser.ws();
        parser.expect('{');
        parser.ws();
        var values = new LinkedHashMap<String, String>();
        if (!parser.take('}')) {
            do {
                parser.ws();
                String key = parser.string();
                parser.ws();
                parser.expect(':');
                parser.ws();
                String value = parser.string();
                if (values.putIfAbsent(key, value) != null) parser.fail();
                parser.ws();
            } while (parser.take(','));
            parser.expect('}');
        }
        parser.ws();
        if (parser.i != text.length()) parser.fail();
        return values;
    }

    static String quote(String value) {
        if (value == null) return "null";
        var out = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int)c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    static String order(Orders.Order order) {
        return "{\"id\":" + quote(order.id().toString()) +
            ",\"reference\":" + quote(order.reference()) +
            ",\"destination\":" + quote(order.destination()) +
            ",\"status\":" + quote(order.status().name()) +
            ",\"driver\":" + quote(order.driver()) +
            ",\"createdAt\":" + quote(order.createdAt().toString()) +
            ",\"updatedAt\":" + quote(order.updatedAt().toString()) + "}";
    }

    static String error(Orders.Problem problem) {
        return "{\"error\":" + quote(problem.code()) + ",\"message\":" + quote(problem.message()) + "}";
    }

    private static final class Parser {
        private final String text;
        private int i;
        private Parser(String text) { this.text = text; }

        void ws() {
            while (i < text.length() && " \r\n\t".indexOf(text.charAt(i)) >= 0) i++;
        }
        boolean take(char c) {
            if (i < text.length() && text.charAt(i) == c) { i++; return true; }
            return false;
        }
        void expect(char c) { if (!take(c)) fail(); }
        void fail() {
            throw new Orders.Failure(400, "INVALID_JSON", "Expected a JSON object containing string values.");
        }
        String string() {
            expect('"');
            var out = new StringBuilder();
            while (i < text.length()) {
                char c = text.charAt(i++);
                if (c == '"') {
                    String result = out.toString();
                    // Reject unpaired surrogate code units instead of silently replacing them.
                    if (result.codePoints().anyMatch(cp -> cp >= 0xD800 && cp <= 0xDFFF)) fail();
                    return result;
                }
                if (c < 0x20) fail();
                if (c != '\\') { out.append(c); continue; }
                if (i == text.length()) fail();
                char escaped = text.charAt(i++);
                switch (escaped) {
                    case '"', '\\', '/' -> out.append(escaped);
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'u' -> {
                        if (i + 4 > text.length()) fail();
                        int code = 0;
                        for (int j = 0; j < 4; j++) {
                            int digit = Character.digit(text.charAt(i++),16);
                            if (digit < 0) fail();
                            code = code * 16 + digit;
                        }
                        out.append((char) code);
                    }
                    default -> fail();
                }
            }
            fail();
            return "";
        }
    }
}
