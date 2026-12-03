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
  void parsesTokenAndBuildIdAsNamedOptions() {
    ReportCommand.Options o = ReportCommand.parse(new String[] {"--token", "tok123", "--build-id", "987", "--zip"});
    assertEquals("987", o.buildId());
    assertEquals("tok123", o.token());
    assertTrue(o.zip());
    ReportCommand.Options inline = ReportCommand.parse(new String[] {"--token=abc", "--build-id=42"});
    assertEquals("abc", inline.token());
    assertEquals("42", inline.buildId());
    // the positional form still works, and naming the same ID twice is harmless
    assertEquals("42", ReportCommand.parse(new String[] {"42", "--build-id", "42"}).buildId());
    assertEquals(null, ReportCommand.parse(new String[] {"42"}).token());
  }

  @Test
  void theTokenNeverAppearsInTheOptionsText() {
    ReportCommand.Options o = ReportCommand.parse(new String[] {"--token", "super-secret", "--build-id", "7"});
    assertFalse(o.toString().contains("super-secret"));
  }

  @Test
  void rejectsBadTokenAndBuildIdOptions() {
    for (String[] bad : new String[][] {{"--token"}, {"--token", " ", "--build-id", "1"}, {"--build-id"},
        {"--build-id", "abc"}, {"1", "--build-id", "2"}, {"--build-id", "1", "--build-id", "2"}}) {
      assertThrows(IllegalArgumentException.class, () -> ReportCommand.parse(bad), String.join(" ", bad));
    }
  }

  @Test
  void selfContainedAndTheOlderBundleImagesNameDoTheSame() {
    assertTrue(ReportCommand.parse(new String[] {"1", "--self-contained"}).bundleImages());
    assertTrue(ReportCommand.parse(new String[] {"1", "--bundle-images"}).bundleImages());
    assertFalse(ReportCommand.parse(new String[] {"1"}).bundleImages());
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
