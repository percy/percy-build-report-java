package io.percy.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class DashboardLinksTest {
  private static final String WEB = "https://percy.io/test/web/karthick-8333b3b7/builds/55865707";

  @Test
  void buildLinkGoesToTheNewDashboard() {
    assertEquals("https://dashboard.percy.io/web/projects/karthick-8333b3b7/builds/55865707?org=test",
        DashboardLinks.build(WEB));
  }

  @Test
  void snapshotLinkAddsTheSnapshotId() {
    assertEquals("https://dashboard.percy.io/web/projects/karthick-8333b3b7/builds/55865707?snapshotId=42&org=test",
        DashboardLinks.snapshot(WEB, "42"));
  }

  @Test
  void unexpectedShapesPassThrough() {
    String app = "https://percy.io/org/app/proj/builds/9";
    assertEquals(app, DashboardLinks.build(app));
    assertNull(DashboardLinks.build(null));
    assertEquals("not a url", DashboardLinks.build("not a url"));
  }
}
