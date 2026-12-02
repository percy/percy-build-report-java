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
  void appPercyBuildsGoToTheNewAppDashboard() {
    String app = "https://percy.io/test/app/karthick-app-4acbcdd9/builds/55930298";
    assertEquals("https://dashboard.percy.io/app/projects/karthick-app-4acbcdd9/builds/55930298?org=test",
        DashboardLinks.build(app));
    assertEquals("https://dashboard.percy.io/app/projects/karthick-app-4acbcdd9/builds/55930298?snapshotId=7&org=test",
        DashboardLinks.snapshot(app, "7"));
  }

  @Test
  void unexpectedShapesPassThrough() {
    String other = "https://percy.io/org/other/proj/builds/9";
    assertEquals(other, DashboardLinks.build(other));
    assertNull(DashboardLinks.build(null));
    assertEquals("not a url", DashboardLinks.build("not a url"));
  }
}
