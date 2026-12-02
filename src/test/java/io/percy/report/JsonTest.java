package io.percy.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class JsonTest {
  @Test
  void parsesAllValueTypes() {
    Object v = Json.parse("{\"a\":1,\"b\":-2.5,\"c\":[true,false,null],\"d\":\"x\",\"e\":{},\"f\":[],\"g\":1e3}");
    assertEquals(1L, Json.get(v, "a"));
    assertEquals(-2.5, Json.get(v, "b"));
    assertEquals(Boolean.TRUE, Json.get(v, "c", 0));
    assertEquals(Boolean.FALSE, Json.get(v, "c", 1));
    assertNull(Json.get(v, "c", 2));
    assertEquals("x", Json.get(v, "d"));
    assertTrue(Json.obj(v, "e").isEmpty());
    assertTrue(Json.list(v, "f").isEmpty());
    assertEquals(1000.0, Json.get(v, "g"));
  }

  @Test
  void parsesEscapesAndUnicode() {
    Object v = Json.parse("\"a\\n\\t\\\"q\\\" \\u201cquoted\\u201d \\ud83d\\ude00 \\/\"");
    assertEquals("a\n\t\"q\" “quoted” 😀 /", v);
  }

  @Test
  void navigationIsNullSafe() {
    Object v = Json.parse("{\"a\":{\"b\":[1]}}");
    assertNull(Json.get(v, "a", "x", "y"));
    assertNull(Json.get(v, "a", "b", 5));
    assertNull(Json.str(v, "nope"));
    assertEquals("1", Json.str(v, "a", "b", 0));
    assertTrue(Json.list(v, "missing").isEmpty());
  }

  @Test
  void rejectsBrokenInput() {
    for (String bad : new String[] {"", "{", "[1,", "{\"a\" 1}", "[1 2]", "\"abc", "{\"a\":1} x", "tru", "-", "{1:2}"}) {
      assertThrows(Json.JsonException.class, () -> Json.parse(bad), "should reject: " + bad);
    }
  }

  @Test
  void roundTripKeepsData() {
    String src = "{\"name\":\"/about.html\",\"n\":3,\"ratio\":0.02,\"tags\":[\"a\",\"b\"],\"ok\":true,\"none\":null}";
    assertEquals(src, Json.write(Json.parse(src)));
  }

  @Test
  void writerEscapesForSafeHtmlEmbedding() {
    String out = Json.write(Map.of("t", "</script><b>& "));
    assertFalse(out.contains("<"));
    assertFalse(out.contains(">"));
    assertFalse(out.contains("&"));
    assertFalse(out.contains(" "));
    // and it still reads back to the original text
    assertEquals("</script><b>& ", Json.get(Json.parse(out), "t"));
  }

  @Test
  void writerHandlesListsAndSpecialNumbers() {
    assertEquals("[1,\"a\",null]", Json.write(java.util.Arrays.asList(1, "a", null)));
    assertEquals("null", Json.write(Double.NaN));
    assertThrows(IllegalArgumentException.class, () -> Json.write(new Object()));
  }
}
