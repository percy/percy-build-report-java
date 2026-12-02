package io.percy.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MainTest {
  @Test
  void parsesFlagsAndBuildId() {
    ReportCommand.Options o = ReportCommand.parse(new String[] {"123", "--zip", "--output", "out", "--wait=3"});
    assertEquals("123", o.buildId());
    assertTrue(o.zip());
    assertFalse(o.bundleImages());
    assertEquals("out", o.output());
    assertEquals(3, o.waitMinutes());
  }

  @Test
  void defaultsAreFolderWithLinkedImages() {
    ReportCommand.Options o = ReportCommand.parse(new String[] {"55"});
    assertFalse(o.zip());
    assertFalse(o.bundleImages());
    assertEquals("percy-report", o.output());
    assertEquals(10, o.waitMinutes());
  }

  @Test
  void rejectsBadUsage() {
    for (String[] bad : new String[][] {{}, {"abc"}, {"1", "2"}, {"1", "--nope"}, {"1", "--output"},
        {"1", "--wait", "x"}, {"1", "--wait", "999"}}) {
      assertThrows(IllegalArgumentException.class, () -> ReportCommand.parse(bad), String.join(" ", bad));
    }
  }

  @Test
  void helpAndVersionNeedNoBuildId() {
    assertTrue(ReportCommand.parse(new String[] {"--help"}).help());
    assertTrue(ReportCommand.parse(new String[] {"--version"}).version());
  }
}
