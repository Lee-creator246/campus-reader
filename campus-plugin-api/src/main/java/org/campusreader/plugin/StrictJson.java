package org.campusreader.plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict JSON parsing and writing for BCPP contract documents.
 *
 * Parsing rules (aligned with CampusConfigImport): duplicate object keys rejected, nesting
 * capped at {@link #MAX_DEPTH}, unescaped control characters rejected, only the JSON escape
 * set accepted with surrogate pairs validated, trailing content rejected, integers become
 * Long and numbers with fraction/exponent become Double. Writing is deterministic and
 * escapes exactly the JSON-mandated characters.
 */
final class StrictJson {
    static final int MAX_DEPTH = 32;

    private StrictJson() {
    }

    static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("json: null input");
        }
        Parser parser = new Parser(text);
        parser.skipWhitespace();
        Object value = parser.readValue(0);
        parser.skipWhitespace();
        if (parser.position < parser.text.length()) {
            throw new IllegalArgumentException("json: trailing content at offset " + parser.position);
        }
        return value;
    }

    private static final class Parser {
        private final String text;
        private int position;

        Parser(String text) {
            this.text = text;
        }

        boolean atEnd() {
            return position >= text.length();
        }

        void skipWhitespace() {
            while (!atEnd()) {
                char c = text.charAt(position);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                position++;
            }
        }

        private char peek() {
            if (atEnd()) {
                throw new IllegalArgumentException("json: unexpected end of input");
            }
            return text.charAt(position);
        }

        private void expect(char c) {
            if (atEnd() || text.charAt(position) != c) {
                throw new IllegalArgumentException("json: expected '" + c + "' at offset " + position);
            }
            position++;
        }

        Object readValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("json: nesting deeper than " + MAX_DEPTH);
            }
            char c = peek();
            switch (c) {
                case '{':
                    return readObject(depth);
                case '[':
                    return readArray(depth);
                case '"':
                    return readString();
                case 't':
                    return readLiteral("true", Boolean.TRUE);
                case 'f':
                    return readLiteral("false", Boolean.FALSE);
                case 'n':
                    return readLiteral("null", null);
                default:
                    return readNumber();
            }
        }

        private Object readLiteral(String literal, Object value) {
            if (position + literal.length() > text.length()
                    || !text.startsWith(literal, position)) {
                throw new IllegalArgumentException("json: malformed literal at offset " + position);
            }
            position += literal.length();
            return value;
        }

        private Map<String, Object> readObject(int depth) {
            expect('{');
            Map<String, Object> object = new LinkedHashMap<String, Object>();
            skipWhitespace();
            if (peek() == '}') {
                position++;
                return object;
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') {
                    throw new IllegalArgumentException("json: object key must be a string at offset " + position);
                }
                String key = readString();
                if (object.containsKey(key)) {
                    throw new IllegalArgumentException("json: duplicate key \"" + key + "\"");
                }
                skipWhitespace();
                expect(':');
                skipWhitespace();
                object.put(key, readValue(depth + 1));
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    position++;
                    continue;
                }
                if (c == '}') {
                    position++;
                    return object;
                }
                throw new IllegalArgumentException("json: expected ',' or '}' at offset " + position);
            }
        }

        private List<Object> readArray(int depth) {
            expect('[');
            List<Object> array = new ArrayList<Object>();
            skipWhitespace();
            if (peek() == ']') {
                position++;
                return array;
            }
            while (true) {
                skipWhitespace();
                array.add(readValue(depth + 1));
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    position++;
                    continue;
                }
                if (c == ']') {
                    position++;
                    return array;
                }
                throw new IllegalArgumentException("json: expected ',' or ']' at offset " + position);
            }
        }

        private String readString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                if (atEnd()) {
                    throw new IllegalArgumentException("json: unterminated string");
                }
                char c = text.charAt(position++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    out.append(readEscape());
                    continue;
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("json: unescaped control character in string");
                }
                out.append(c);
            }
        }

        private String readEscape() {
            if (atEnd()) {
                throw new IllegalArgumentException("json: truncated escape");
            }
            char c = text.charAt(position++);
            switch (c) {
                case '"': return "\"";
                case '\\': return "\\";
                case '/': return "/";
                case 'b': return "\b";
                case 'f': return "\f";
                case 'n': return "\n";
                case 'r': return "\r";
                case 't': return "\t";
                case 'u':
                    int high = readHex4();
                    if (Character.isHighSurrogate((char) high)) {
                        if (position + 1 < text.length() && text.charAt(position) == '\\'
                                && text.charAt(position + 1) == 'u') {
                            position += 2;
                            int low = readHex4();
                            if (!Character.isLowSurrogate((char) low)) {
                                throw new IllegalArgumentException("json: orphan high surrogate");
                            }
                            return new String(Character.toChars(
                                    Character.toCodePoint((char) high, (char) low)));
                        }
                        throw new IllegalArgumentException("json: unpaired high surrogate");
                    }
                    if (Character.isLowSurrogate((char) high)) {
                        throw new IllegalArgumentException("json: unpaired low surrogate");
                    }
                    return new String(Character.toChars(high));
                default:
                    throw new IllegalArgumentException("json: unsupported escape \\" + c);
            }
        }

        private int readHex4() {
            if (position + 4 > text.length()) {
                throw new IllegalArgumentException("json: truncated \\u escape");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                char c = text.charAt(position + i);
                int digit = Character.digit(c, 16);
                if (digit < 0) {
                    throw new IllegalArgumentException("json: bad \\u escape digit");
                }
                value = (value << 4) | digit;
            }
            position += 4;
            return value;
        }

        private Object readNumber() {
            int start = position;
            if (peek() == '-') {
                position++;
            }
            while (!atEnd()) {
                char c = text.charAt(position);
                if ((c >= '0' && c <= '9') || c == '+' || c == '-' || c == '.' || c == 'e' || c == 'E') {
                    position++;
                } else {
                    break;
                }
            }
            String number = text.substring(start, position);
            if (number.isEmpty() || number.equals("-")) {
                throw new IllegalArgumentException("json: bad number at offset " + start);
            }
            return parseNumber(number, start);
        }

        private Object parseNumber(String number, int start) {
            boolean integral = true;
            for (int i = 0; i < number.length(); i++) {
                char c = number.charAt(i);
                if (c == '.' || c == 'e' || c == 'E') {
                    integral = false;
                    break;
                }
            }
            try {
                if (integral) {
                    if (number.length() > 1 && number.charAt(0) == '0') {
                        throw new IllegalArgumentException("json: leading zero at offset " + start);
                    }
                    if (number.length() > 1 && number.startsWith("-0") && number.charAt(2) != '.'
                            && number.charAt(2) != 'e' && number.charAt(2) != 'E') {
                        throw new IllegalArgumentException("json: leading zero at offset " + start);
                    }
                    if (number.replace("-", "").length() > 19) {
                        throw new IllegalArgumentException("json: integer out of range at offset " + start);
                    }
                    return Long.valueOf(number);
                }
                return Double.valueOf(number);
            } catch (NumberFormatException badNumber) {
                throw new IllegalArgumentException("json: bad number at offset " + start);
            }
        }
    }

    /** Minimal deterministic writer; callers drive structure, Writer handles escaping. */
    static final class Writer {
        private final StringBuilder out = new StringBuilder();
        private final List<Boolean> hasMember = new ArrayList<Boolean>();

        Writer beginObject() {
            out.append('{');
            hasMember.add(Boolean.FALSE);
            return this;
        }

        Writer endObject() {
            hasMember.remove(hasMember.size() - 1);
            out.append('}');
            markParentMember();
            return this;
        }

        Writer beginArray() {
            out.append('[');
            hasMember.add(Boolean.FALSE);
            return this;
        }

        Writer endArray() {
            hasMember.remove(hasMember.size() - 1);
            out.append(']');
            markParentMember();
            return this;
        }

        Writer name(String key) {
            if (hasMember.isEmpty() || hasMember.get(hasMember.size() - 1) == null) {
                throw new IllegalStateException("json writer: name outside object");
            }
            if (hasMember.get(hasMember.size() - 1)) {
                out.append(',');
            }
            out.append(quote(key)).append(':');
            hasMember.set(hasMember.size() - 1, Boolean.FALSE);
            return this;
        }

        /** A completed container value counts as a member/element of the enclosing frame. */
        private void markParentMember() {
            if (!hasMember.isEmpty()) {
                hasMember.set(hasMember.size() - 1, Boolean.TRUE);
            }
        }

        private void commaIfNeeded() {
            if (hasMember.isEmpty()) {
                throw new IllegalStateException("json writer: value outside document");
            }
            if (hasMember.get(hasMember.size() - 1)) {
                out.append(',');
            }
            hasMember.set(hasMember.size() - 1, Boolean.TRUE);
        }

        Writer value(String value) {
            commaIfNeeded();
            out.append(value == null ? "null" : quote(value));
            return this;
        }

        Writer value(long value) {
            commaIfNeeded();
            out.append(value);
            return this;
        }

        Writer value(double value) {
            commaIfNeeded();
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                throw new IllegalArgumentException("json writer: NaN/Infinity not representable");
            }
            out.append(Double.toString(value));
            return this;
        }

        Writer value(boolean value) {
            commaIfNeeded();
            out.append(value);
            return this;
        }

        Writer valueNull() {
            commaIfNeeded();
            out.append("null");
            return this;
        }

        String toStringUtf8Length() {
            return out.toString();
        }

        @Override
        public String toString() {
            return out.toString();
        }
    }

    static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        out.append('"');
        return out.toString();
    }

    /** Serializes an already-parsed JSON value tree (Map/List/String/Long/Double/Boolean/null). */
    static void writeValue(Writer writer, Object value) {
        if (value == null) {
            writer.valueNull();
        } else if (value instanceof String) {
            writer.value((String) value);
        } else if (value instanceof Long) {
            writer.value((Long) value);
        } else if (value instanceof Integer) {
            writer.value(((Integer) value).longValue());
        } else if (value instanceof Double) {
            writer.value((Double) value);
        } else if (value instanceof Boolean) {
            writer.value((Boolean) value);
        } else if (value instanceof Map) {
            writer.beginObject();
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) value).entrySet()) {
                writer.name(entry.getKey());
                writeValue(writer, entry.getValue());
            }
            writer.endObject();
        } else if (value instanceof List) {
            writer.beginArray();
            for (Object item : (List<Object>) value) {
                writeValue(writer, item);
            }
            writer.endArray();
        } else {
            throw new IllegalArgumentException("json writer: unsupported value type "
                    + value.getClass().getName());
        }
    }

    /** UTF-8 byte length of the serialized form; used for payload size caps. */
    static int serializedByteLength(Object value) {
        Writer writer = new Writer();
        writeValue(writer, value);
        return writer.toStringUtf8Length().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
}
