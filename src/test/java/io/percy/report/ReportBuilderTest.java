package io.percy.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportBuilderTest {
  static Map<String, Object> fixture(String name) {
    try (InputStream in = ReportBuilderTest.class.getResourceAsStream("/fixtures/" + name)) {
      return Json.obj(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  static ReportModel model() {
    ReportBuilder b = new ReportBuilder(fixture("build.json"));
    b.addSnapshotPage(fixture("snapshots-page.json"));
    return b.build(fixture("removed-snapshots.json"), Json.obj(Json.parse("{\"data\":[]}")));
  }

  private static ReportModel.SnapshotView snap(ReportModel m, String name) {
    return m.snapshots.stream().filter(s -> name.equals(s.name())).findFirst().orElseThrow();
  }

  @Test
  void automateBuildsTakeBrowserOsAndWidthFromTheComparisonTag() {
    ReportBuilder b = new ReportBuilder(fixture("automate-build.json"));
    b.addSnapshotPage(fixture("automate-snapshots-page.json"));
    ReportModel m = b.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    assertEquals(4, m.snapshots.size());
    assertEquals(List.of("Chrome [v155] · Windows 11 · 945px"), m.environments);
    ReportModel.ComparisonView c = m.snapshots.get(0).comparisons().get(0);
    assertEquals("Chrome", c.browser());
    assertEquals("155", c.browserVersion());
    assertEquals("Windows 11", c.os());
    assertEquals("Windows", c.osName());
    assertNull(c.device(), "a desktop configuration has no device name");
    assertEquals(945, c.width());
  }

  @Test
  void realDesktopAndMobileDevicesGetTheDashboardLabels() {
    ReportBuilder b = new ReportBuilder(fixture("automate-devices-build.json"));
    b.addSnapshotPage(fixture("automate-devices-snapshots-page.json"));
    ReportModel m = b.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    assertEquals(List.of("Chrome [v158] \u00b7 Windows 11 \u00b7 945px", "Chrome \u00b7 Google Pixel 8 \u00b7 Android 14",
        "Safari \u00b7 iPhone 15 \u00b7 iOS 17"), m.environments);
    for (ReportModel.ComparisonView c : m.snapshots.get(0).comparisons()) {
      if (c.device() != null) {
        assertNull(c.browserVersion(), "Percy puts the device name in browser-version; it is not a browser version");
      }
    }
  }

  @Test
  void appPercyDevicesHaveNoBrowserSoTheLabelIsDeviceAndOs() {
    ReportBuilder b = new ReportBuilder(fixture("app-percy-build.json"));
    b.addSnapshotPage(fixture("app-percy-snapshots-page.json"));
    ReportModel m = b.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    assertEquals(6, m.snapshots.size());
    assertEquals(List.of("Google Pixel 6 \u00b7 Android 12", "Samsung Galaxy S22 \u00b7 Android 12",
        "iPhone 13 \u00b7 iOS 15", "iPhone 14 \u00b7 iOS 16"), m.environments);
  }

  @Test
  @SuppressWarnings("unchecked")
  void aDeviceAddedToTheRunIsFlaggedNewOnThatDevice() {
    ReportBuilder b = new ReportBuilder(fixture("app-percy-build.json"));
    b.addSnapshotPage(fixture("app-percy-snapshots-page.json"));
    ReportModel m = b.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    Map<String, Object> report = ReportWriter.prepare(m, "now", "test", false);
    int newOnDevice = 0;
    int changedComparisons = 0;
    for (Object s : (List<Object>) report.get("snapshots")) {
      for (Object c : (List<Object>) ((Map<String, Object>) s).get("comparisons")) {
        Map<String, Object> cmp = (Map<String, Object>) c;
        if (Boolean.TRUE.equals(cmp.get("newOnDevice"))) {
          newOnDevice++;
          assertTrue(Boolean.TRUE.equals(cmp.get("changed")), "a new-on-device screenshot is listed as changed");
          assertNotNull(cmp.get("head"), "and keeps its current screenshot");
        }
        if (Boolean.TRUE.equals(cmp.get("changed"))) {
          changedComparisons++;
        }
      }
    }
    assertEquals(5, newOnDevice, "one device with no baseline in each of the five unreviewed snapshots");
    assertTrue(changedComparisons >= 7, "five new-on-device plus the two real diffs on Home screen");
  }

  @Test
  void dashboardFilterCodesSelectTheScreenshotForWebAutomateAndAppBuilds() {
    // web: the viewer tab is the browser id and width; the list filter stays empty
    String web = model().snapshots.get(0).comparisons().get(0).viewFilter();
    assertTrue(web.startsWith("c%3Ach%7Csc%3Aur%2Ccr%2Cap%7Cbi%3A%7Cws%3A%7C"), web);
    assertTrue(web.matches(".*%7Cb%3A\\d+%7Cw%3A\\d+%7C.*"), web);

    // Percy on Automate: the device slug, width and resolution
    ReportBuilder auto = new ReportBuilder(fixture("automate-devices-build.json"));
    auto.addSnapshotPage(fixture("automate-devices-snapshots-page.json"));
    ReportModel am = auto.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    String iphone = am.snapshots.get(0).comparisons().stream().filter(c -> "iPhone 15".equals(c.device()))
        .findFirst().orElseThrow().viewFilter();
    assertTrue(iphone.contains("%7Cos%3AiOS%3A17%7Cdn%3AiPhone+15%7Cab%3Asafari%3AiPhone+15%7Cor%3Aportrait"), iphone);
    assertTrue(iphone.matches(".*%7Cct%3A\\d+%7C.*"), iphone);
    assertTrue(iphone.contains("%7Ccts%3A"), iphone);
    assertTrue(iphone.contains("%7Cw%3A"), iphone);
    assertFalse(iphone.contains("%7Cb%3A"), iphone);

    // App Percy: the comparison tag alone
    ReportBuilder app = new ReportBuilder(fixture("app-percy-build.json"));
    app.addSnapshotPage(fixture("app-percy-snapshots-page.json"));
    ReportModel pm = app.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    String appFilter = pm.snapshots.get(0).comparisons().get(0).viewFilter();
    assertTrue(appFilter.matches(".*%7Cct%3A\\d+%7C.*"), appFilter);
    assertTrue(appFilter.contains("%7Ccts%3A"), appFilter);
    assertFalse(appFilter.contains("%7Cw%3A"), appFilter);
  }

  @Test
  void theBuildApproversNameComesFromTheIncludedUser() {
    ReportBuilder b = new ReportBuilder(fixture("approved-build.json"));
    b.addSnapshotPage(fixture("snapshots-page.json"));
    ReportModel m = b.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    assertEquals("Ada Reviewer", m.build.approvedBy());
    assertNotNull(m.build.approvedAt());
    // a build nobody has approved has no approver
    assertNull(model().build.approvedBy());
  }

  @Test
  void theBuildCarriesItsCommitBaselineBuildAndStartTime() {
    String json = "{\"data\":{\"id\":\"9\",\"attributes\":{\"build-number\":5,\"branch\":\"feature\",\"type\":\"automate\","
        + "\"state\":\"finished\",\"cli-start-time\":\"2026-12-01T10:00:00.000Z\",\"created-at\":\"2026-12-01T10:00:05.000Z\","
        + "\"finished-at\":\"2026-12-01T10:05:00.000Z\",\"web-url\":\"https://percy.io/o/web/p/builds/9\"},"
        + "\"relationships\":{\"commit\":{\"data\":{\"type\":\"commits\",\"id\":\"c1\"}},"
        + "\"base-build\":{\"data\":{\"type\":\"builds\",\"id\":\"4\"}}}},"
        + "\"included\":[{\"type\":\"commits\",\"id\":\"c1\",\"attributes\":{\"sha\":\"a3f9c1e\",\"message\":\"Add banner\"}},"
        + "{\"type\":\"builds\",\"id\":\"4\",\"attributes\":{\"build-number\":4,\"branch\":\"main\","
        + "\"web-url\":\"https://percy.io/o/web/p/builds/4\"}}]}";
    ReportModel m = new ReportBuilder(Json.obj(Json.parse(json)))
        .build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));
    assertEquals("a3f9c1e", m.build.commitSha());
    assertEquals("Add banner", m.build.commitMessage());
    assertEquals(4L, m.build.baseNumber());
    assertEquals("main", m.build.baseBranch());
    assertEquals("https://percy.io/o/web/p/builds/4", m.build.baseWebUrl());
    assertEquals("2026-12-01T10:00:00.000Z", m.build.startedAt(), "the CLI start time wins over the created time");
    // the real web build in the fixtures has a baseline build but no commit, and the report copes with the gap
    assertNull(model().build.commitSha());
    assertEquals(77L, model().build.baseNumber());
  }

  @Test
  void onlyWebBuildsHaveAPageAddress() {
    assertTrue(model().snapshots.stream().anyMatch(s -> s.sourceUrl() != null), "web build");
    ReportBuilder auto = new ReportBuilder(fixture("automate-devices-build.json"));
    auto.addSnapshotPage(fixture("automate-devices-snapshots-page.json"));
    assertTrue(auto.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")))
        .snapshots.stream().allMatch(s -> s.sourceUrl() == null), "Percy on Automate has none");
    ReportBuilder app = new ReportBuilder(fixture("app-percy-build.json"));
    app.addSnapshotPage(fixture("app-percy-snapshots-page.json"));
    assertTrue(app.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")))
        .snapshots.stream().allMatch(s -> s.sourceUrl() == null), "App Percy has none");
  }

  @Test
  void mobileConfigurationsAreLabelledByDeviceNotWidth() {
    ReportModel.ComparisonView c = new ReportModel.ComparisonView("1", "Safari", "18", "iOS", "iOS 18", "iPhone 16",
        393, "finished", 0.1, null, null, null, List.of(), null);
    assertEquals("Safari · iPhone 16 · iOS 18", c.environment());
    assertEquals(false, c.isDesktop());
  }

  @Test
  void webBuildsKeepTheirBrowserAndWidthLabel() {
    for (ReportModel.SnapshotView s : model().snapshots) {
      s.comparisons().forEach(c -> assertNull(c.os()));
    }
    assertTrue(model().environments.get(0).matches("[A-Za-z ]+ \\d+"), model().environments.get(0));
  }

  @Test
  void classifiesSnapshotsLikeTheDashboard() {
    ReportModel m = model();
    assertEquals(5, m.snapshots.size());
    assertEquals(ReportModel.CHANGED, snap(m, "/about.html").status());
    assertEquals(ReportModel.UNCHANGED, snap(m, "/index.html").status());
    assertEquals(ReportModel.UNCHANGED, snap(m, "/pricing.html").status());
    assertEquals(ReportModel.NEW, snap(m, "/failing.html").status(), "head image but no baseline image");
  }

  @Test
  void summaryComesFromPercysCountsAndMatchesOurOwn() {
    ReportModel.Summary s = model().summary;
    assertEquals(5, s.total());
    assertEquals(3, s.unchanged());
    assertEquals(2, s.unreviewed());
    assertEquals(0, s.approved());
    assertEquals(1, s.changed(), "changed counts only status changed; the new snapshot is counted in new");
    assertEquals(2, s.unreviewed() + s.approved() + s.changesRequested() + s.rejected(),
        "review counts cover changed and new snapshots");
    assertEquals(s.total(), s.changed() + s.newCount() + s.unchanged() + s.failed(), "the groups do not overlap");
    assertEquals(1, s.newCount());
    assertEquals(2, s.missing(), "removed-snapshots has two entries");
    assertEquals(0, s.failed());
  }

  @Test
  void derivedCountsAgreeWithServerCounts() {
    // Drop the server counts: the numbers we derive ourselves must come out the same.
    Map<String, Object> build = fixture("build.json");
    build.remove("meta");
    ReportBuilder b = new ReportBuilder(build);
    b.addSnapshotPage(fixture("snapshots-page.json"));
    ReportModel.Summary derived = b.build(fixture("removed-snapshots.json"), Json.obj(Json.parse("{\"data\":[]}"))).summary;
    ReportModel.Summary server = model().summary;
    assertEquals(server.unchanged(), derived.unchanged());
    assertEquals(server.unreviewed(), derived.unreviewed());
    assertEquals(server.changed(), derived.changed());
  }

  @Test
  void comparisonsCarryBrowsersWidthsAndImages() {
    ReportModel m = model();
    assertEquals(List.of("Chrome 375", "Chrome 1280", "Edge 375", "Edge 1280", "Firefox 375", "Firefox 1280",
        "Safari 375", "Safari 1280"), m.environments);
    ReportModel.ComparisonView c = snap(m, "/about.html").comparisons().get(0);
    assertEquals("Chrome", c.browser());
    assertNotNull(c.base());
    assertNotNull(c.head());
    assertNotNull(c.diff());
    assertTrue(c.head().url().startsWith("https://images.percy.io/"));
    assertNull(snap(m, "/index.html").comparisons().get(0).diff(), "no diff image when nothing changed");
    assertNull(snap(m, "/failing.html").comparisons().get(0).base());
  }

  @Test
  void aiDescriptionsAreCarriedOver() {
    ReportModel.SnapshotView about = snap(model(), "/about.html");
    assertTrue(about.changeCount() > 0);
    ReportModel.Change change = about.comparisons().stream().flatMap(c -> c.changes().stream()).findFirst().get();
    assertNotNull(change.title());
    assertNotNull(change.description());
    assertNotNull(change.type());
    assertEquals(10, model().summary.aiChanges());
    assertEquals(0, model().summary.potentialBugs());
  }

  @Test
  void potentialBugsCountSnapshotsNotPerBrowserFindings() throws IOException {
    // Flag every described difference as a likely bug, in every browser. The count must be one per snapshot.
    String raw;
    try (InputStream in = ReportBuilderTest.class.getResourceAsStream("/fixtures/snapshots-page.json")) {
      raw = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\"visual_quality\":\"valid\"",
          "\"visual_quality\":\"irregularity\"");
    }
    ReportBuilder b = new ReportBuilder(fixture("build.json"));
    b.addSnapshotPage(Json.obj(Json.parse(raw)));
    ReportModel m = b.build(fixture("removed-snapshots.json"), Json.obj(Json.parse("{\"data\":[]}")));

    long snapshotsWithChanges = m.snapshots.stream().filter(sv -> sv.changeCount() > 0).count();
    assertTrue(snapshotsWithChanges > 0);
    assertEquals(snapshotsWithChanges, m.summary.potentialBugs(), "one per flagged snapshot");
    assertTrue(m.summary.aiChanges() > m.summary.potentialBugs(), "aiChanges still counts every difference");
  }

  @Test
  void missingNamesComeFromRemovedSnapshots() {
    ReportModel m = model();
    assertEquals(List.of("/contact.html", "/faq.html"),
        m.missing.stream().map(ReportModel.NamedSnapshot::name).toList());
  }

  @Test
  void findsSnapshotsMissingFromOneBrowserOrWidth() {
    Map<String, Object> page = fixture("snapshots-page.json");
    // Remove one comparison from the second snapshot, as if that browser never reported it.
    List<Object> refs = Json.list(page, "data", 1, "relationships", "comparisons", "data");
    String removedId = Json.str(refs.remove(0), "id");

    ReportBuilder b = new ReportBuilder(fixture("build.json"));
    b.addSnapshotPage(page);
    ReportModel m = b.build(fixture("removed-snapshots.json"), Json.obj(Json.parse("{\"data\":[]}")));

    ReportModel.SnapshotView s = m.snapshots.get(1);
    assertEquals(1, s.missingIn().size());
    String label = Json.str(Json.list(page, "included").stream()
        .filter(o -> "comparisons".equals(Json.str(o, "type")) && removedId.equals(Json.str(o, "id")))
        .findFirst().get(), "id");
    assertEquals(removedId, label);
    assertTrue(m.environments.contains(s.missingIn().get(0)));
    assertTrue(m.snapshots.get(0).missingIn().isEmpty());
  }

  @Test
  void reviewMapping() {
    assertEquals(ReportModel.REVIEW_APPROVED, ReportBuilder.reviewOf("approved", "user_approved"));
    assertEquals(ReportModel.REVIEW_AUTO_APPROVED, ReportBuilder.reviewOf("approved", "auto_approved_branch"));
    assertEquals(ReportModel.REVIEW_CHANGES_REQUESTED,
        ReportBuilder.reviewOf("changes_requested", "user_requested_changes"));
    // "Rejected" is its own state: Percy words it differently from "Changes requested"
    assertEquals(ReportModel.REVIEW_REJECTED, ReportBuilder.reviewOf("rejected", "user_rejected"));
    assertEquals(ReportModel.REVIEW_REJECTED, ReportBuilder.reviewOf("rejected", null));
    assertEquals(ReportModel.REVIEW_CHANGES_REQUESTED, ReportBuilder.reviewOf("changes_requested", null));
    assertEquals(ReportModel.REVIEW_NONE, ReportBuilder.reviewOf("approved", "no_diffs"));
    assertEquals(ReportModel.REVIEW_UNREVIEWED, ReportBuilder.reviewOf("unreviewed", "unreviewed_comparisons"));
  }

  @Test
  void modelSerialisesToJsonAndBack() {
    String json = Json.write(model().toMap());
    assertEquals("55865707", Json.str(Json.parse(json), "build", "id"));
    assertEquals(5, Json.list(Json.parse(json), "snapshots").size());
  }
}
