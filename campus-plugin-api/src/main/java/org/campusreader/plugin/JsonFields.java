package org.campusreader.plugin;

import java.util.List;
import java.util.Map;

/** Shared typed accessors for contract documents; every failure names the offending path. */
final class JsonFields {
    private JsonFields() {
    }

    static String str(Map<String, Object> map, String key, int minLength, int maxLength,
            boolean required, String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new IllegalArgumentException(path + "." + key + ": required");
            }
            return null;
        }
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(path + "." + key + ": must be a string");
        }
        String text = (String) value;
        if (text.length() < minLength || text.length() > maxLength) {
            throw new IllegalArgumentException(path + "." + key + ": length out of range");
        }
        return text;
    }

    static Long num(Map<String, Object> map, String key, boolean required, String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new IllegalArgumentException(path + "." + key + ": required");
            }
            return null;
        }
        if (!(value instanceof Long)) {
            throw new IllegalArgumentException(path + "." + key + ": must be an integer");
        }
        return (Long) value;
    }

    static Boolean bool(Map<String, Object> map, String key, boolean required, String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new IllegalArgumentException(path + "." + key + ": required");
            }
            return null;
        }
        if (!(value instanceof Boolean)) {
            throw new IllegalArgumentException(path + "." + key + ": must be a boolean");
        }
        return (Boolean) value;
    }

    @SuppressWarnings("unchecked")
    static List<Object> array(Map<String, Object> map, String key, int maxItems, boolean required,
            String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new IllegalArgumentException(path + "." + key + ": required");
            }
            return null;
        }
        if (!(value instanceof List)) {
            throw new IllegalArgumentException(path + "." + key + ": must be an array");
        }
        List<Object> items = (List<Object>) value;
        if (items.size() > maxItems) {
            throw new IllegalArgumentException(path + "." + key + ": more than " + maxItems + " items");
        }
        return items;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Map<String, Object> map, String key, boolean required, String path) {
        Object value = map.get(key);
        if (value == null) {
            if (required) {
                throw new IllegalArgumentException(path + "." + key + ": required");
            }
            return null;
        }
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException(path + "." + key + ": must be an object");
        }
        return (Map<String, Object>) value;
    }

    static Object raw(Map<String, Object> map, String key, boolean required, String path) {
        Object value = map.get(key);
        if (value == null && required && !map.containsKey(key)) {
            throw new IllegalArgumentException(path + "." + key + ": required");
        }
        return value;
    }
}
