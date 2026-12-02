package io.percy.report;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal JSON reader and writer so the JAR needs no third-party library.
 *
 * <p>Objects become {@link LinkedHashMap}, arrays become {@link ArrayList}, integers become {@link Long},
 * other numbers become {@link Double}.
 */
final class Json {
  private Json() {}

  static final class JsonException extends RuntimeException {
    JsonException(String message) {
      super(message);
    }
  }

  // ---------------------------------------------------------------- reading

  static Object parse(String text) {
    Parser p = new Parser(text);
    p.skipWs();
    Object value = p.value(0);
    p.skipWs();
    if (p.i != text.length()) {
      throw p.error("Unexpected trailing content");
    }
    return value;
  }

  /** Null-safe navigation: keys for objects, Integer indexes for arrays. Returns null on any miss. */
  static Object get(Object root, Object... path) {
    Object cur = root;
    for (Object step : path) {
      if (cur == null) {
        return null;
      }
      if (step instanceof String && cur instanceof Map) {
        cur = ((Map<?, ?>) cur).get(step);
      } else if (step instanceof Integer && cur instanceof List) {
        List<?> list = (List<?>) cur;
        int idx = (Integer) step;
        cur = idx >= 0 && idx < list.size() ? list.get(idx) : null;
      } else {
        return null;
      }
    }
    return cur;
  }

  static String str(Object root, Object... path) {
    Object v = get(root, path);
    return v == null ? null : String.valueOf(v);
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> obj(Object root, Object... path) {
    Object v = get(root, path);
    return v instanceof Map ? (Map<String, Object>) v : null;
  }

  @SuppressWarnings("unchecked")
  static List<Object> list(Object root, Object... path) {
    Object v = get(root, path);
    return v instanceof List ? (List<Object>) v : new ArrayList<>();
  }

  private static final class Parser {
    final String s;
    int i;

    Parser(String s) {
      this.s = s;
    }

    JsonException error(String message) {
      return new JsonException(message + " at position " + i);
    }

    void skipWs() {
      while (i < s.length()) {
        char c = s.charAt(i);
        if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
          i++;
        } else {
          break;
        }
      }
    }

    Object value(int depth) {
      if (depth > 200) {
        throw error("Nesting too deep");
      }
      if (i >= s.length()) {
        throw error("Unexpected end of input");
      }
      switch (s.charAt(i)) {
        case '{':
          return object(depth);
        case '[':
          return array(depth);
        case '"':
          return string();
        case 't':
          return literal("true", Boolean.TRUE);
        case 'f':
          return literal("false", Boolean.FALSE);
        case 'n':
          return literal("null", null);
        default:
          return number();
      }
    }

    Object literal(String word, Object result) {
      if (!s.startsWith(word, i)) {
        throw error("Invalid literal");
      }
      i += word.length();
      return result;
    }

    Map<String, Object> object(int depth) {
      Map<String, Object> map = new LinkedHashMap<>();
      i++;
      skipWs();
      if (i < s.length() && s.charAt(i) == '}') {
        i++;
        return map;
      }
      while (true) {
        skipWs();
        if (i >= s.length() || s.charAt(i) != '"') {
          throw error("Expected string key");
        }
        String key = string();
        skipWs();
        if (i >= s.length() || s.charAt(i) != ':') {
          throw error("Expected ':'");
        }
        i++;
        skipWs();
        map.put(key, value(depth + 1));
        skipWs();
        if (i >= s.length()) {
          throw error("Unterminated object");
        }
        char c = s.charAt(i++);
        if (c == '}') {
          return map;
        }
        if (c != ',') {
          i--;
          throw error("Expected ',' or '}'");
        }
      }
    }

    List<Object> array(int depth) {
      List<Object> list = new ArrayList<>();
      i++;
      skipWs();
      if (i < s.length() && s.charAt(i) == ']') {
        i++;
        return list;
      }
      while (true) {
        skipWs();
        list.add(value(depth + 1));
        skipWs();
        if (i >= s.length()) {
          throw error("Unterminated array");
        }
        char c = s.charAt(i++);
        if (c == ']') {
          return list;
        }
        if (c != ',') {
          i--;
          throw error("Expected ',' or ']'");
        }
      }
    }

    String string() {
      i++; // opening quote
      StringBuilder sb = new StringBuilder();
      while (true) {
        if (i >= s.length()) {
          throw error("Unterminated string");
        }
        char c = s.charAt(i++);
        if (c == '"') {
          return sb.toString();
        }
        if (c == '\\') {
          if (i >= s.length()) {
            throw error("Bad escape");
          }
          char e = s.charAt(i++);
          switch (e) {
            case '"':
              sb.append('"');
              break;
            case '\\':
              sb.append('\\');
              break;
            case '/':
              sb.append('/');
              break;
            case 'b':
              sb.append('\b');
              break;
            case 'f':
              sb.append('\f');
              break;
            case 'n':
              sb.append('\n');
              break;
            case 'r':
              sb.append('\r');
              break;
            case 't':
              sb.append('\t');
              break;
            case 'u':
              if (i + 4 > s.length()) {
                throw error("Bad unicode escape");
              }
              try {
                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
              } catch (NumberFormatException ex) {
                throw error("Bad unicode escape");
              }
              i += 4;
              break;
            default:
              throw error("Bad escape");
          }
        } else if (c < 0x20) {
          throw error("Control character in string");
        } else {
          sb.append(c);
        }
      }
    }

    Object number() {
      int start = i;
      if (i < s.length() && s.charAt(i) == '-') {
        i++;
      }
      while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) {
        i++;
      }
      String text = s.substring(start, i);
      if (text.isEmpty() || text.equals("-")) {
        throw error("Unexpected character");
      }
      try {
        if (text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0) {
          try {
            return Long.parseLong(text);
          } catch (NumberFormatException tooBig) {
            return Double.parseDouble(text);
          }
        }
        return Double.parseDouble(text);
      } catch (NumberFormatException ex) {
        i = start;
        throw error("Invalid number");
      }
    }
  }

  // ---------------------------------------------------------------- writing

  /**
   * Compact JSON. {@code <}, {@code >}, {@code &} and the JS line separators are escaped, so the output is safe to
   * embed inside an HTML {@code <script>} element.
   */
  static String write(Object value) {
    StringBuilder sb = new StringBuilder();
    write(sb, value);
    return sb.toString();
  }

  private static void write(StringBuilder sb, Object v) {
    if (v == null) {
      sb.append("null");
    } else if (v instanceof String) {
      writeString(sb, (String) v);
    } else if (v instanceof Boolean) {
      sb.append(v);
    } else if (v instanceof Number) {
      double d = ((Number) v).doubleValue();
      if (Double.isNaN(d) || Double.isInfinite(d)) {
        sb.append("null");
      } else {
        sb.append(v);
      }
    } else if (v instanceof Map) {
      sb.append('{');
      boolean first = true;
      for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
        if (!first) {
          sb.append(',');
        }
        first = false;
        writeString(sb, String.valueOf(e.getKey()));
        sb.append(':');
        write(sb, e.getValue());
      }
      sb.append('}');
    } else if (v instanceof Iterable) {
      sb.append('[');
      boolean first = true;
      for (Object item : (Iterable<?>) v) {
        if (!first) {
          sb.append(',');
        }
        first = false;
        write(sb, item);
      }
      sb.append(']');
    } else {
      throw new IllegalArgumentException("Cannot write JSON for " + v.getClass().getName());
    }
  }

  private static void writeString(StringBuilder sb, String s) {
    sb.append('"');
    for (int k = 0; k < s.length(); k++) {
      char c = s.charAt(k);
      switch (c) {
        case '"':
          sb.append("\\\"");
          break;
        case '\\':
          sb.append("\\\\");
          break;
        case '\b':
          sb.append("\\b");
          break;
        case '\f':
          sb.append("\\f");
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
        case '<':
        case '>':
        case '&':
        case ' ':
        case ' ':
          sb.append(String.format("\\u%04x", (int) c));
          break;
        default:
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
      }
    }
    sb.append('"');
  }
}
