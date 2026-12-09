package io.percy.report;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns Percy API responses into a {@link ReportModel}. Feed it the snapshot pages one at a time, then call
 * {@link #build}. Only the reduced snapshot views are kept, not the raw pages.
 */
final class ReportBuilder {
  private static final Set<String> UNCHANGED_REASONS = Set.of("no_diffs", "skipped_via_smartsnap");
  private static final Set<String> APPROVED_REASONS =
      Set.of("user_approved", "user_approved_previously", "user_merged");
  private static final Set<String> AUTO_APPROVED_REASONS = Set.of("auto_approved_branch", "ignore_diff_setting");
  private static final Set<String> CHANGES_REQUESTED_REASONS =
      Set.of("user_requested_changes", "user_requested_changes_previously");
  private static final String REJECTED_REASON = "user_rejected";

  private final Map<String, Object> buildResponse;
  private final List<ReportModel.SnapshotView> snapshots = new ArrayList<>();

  ReportBuilder(Map<String, Object> buildResponse) {
    this.buildResponse = buildResponse;
  }

  /** One page of {@code GET /builds/:id/snapshots}; its {@code included} section holds the related objects. */
  void addSnapshotPage(Map<String, Object> page) {
    Map<String, Map<String, Object>> included = new HashMap<>();
    for (Object o : Json.list(page, "included")) {
      Map<String, Object> item = Json.obj(o);
      if (item != null) {
        included.put(Json.str(item, "type") + ":" + Json.str(item, "id"), item);
      }
    }
    for (Object o : Json.list(page, "data")) {
      Map<String, Object> snap = Json.obj(o);
      if (snap != null) {
        snapshots.add(toSnapshot(snap, included));
      }
    }
  }

  ReportModel build(Map<String, Object> removedResponse, Map<String, Object> failedResponse) {
    List<ReportModel.NamedSnapshot> missing = named(removedResponse);
    List<ReportModel.NamedSnapshot> failed = named(failedResponse);

    // Every browser and width seen anywhere in the build is "expected" for every snapshot.
    Set<String> environments = new LinkedHashSet<>();
    snapshots.stream().flatMap(s -> s.comparisons().stream())
        .sorted(Comparator.comparing(ReportModel.ComparisonView::browser)
            .thenComparingLong(ReportModel.ComparisonView::width)
            .thenComparing(ReportModel.ComparisonView::environment))
        .forEach(c -> environments.add(c.environment()));

    Set<String> failedIds = new HashSet<>();
    for (ReportModel.NamedSnapshot f : failed) {
      failedIds.add(f.id());
    }

    List<ReportModel.SnapshotView> finalSnapshots = new ArrayList<>();
    for (ReportModel.SnapshotView s : snapshots) {
      Set<String> present = new HashSet<>();
      for (ReportModel.ComparisonView c : s.comparisons()) {
        present.add(c.environment());
      }
      List<String> missingIn = new ArrayList<>();
      for (String env : environments) {
        if (!present.contains(env)) {
          missingIn.add(env);
        }
      }
      ReportModel.SnapshotView withMissing = s.withMissingIn(missingIn);
      if (failedIds.contains(s.id()) && !ReportModel.FAILED.equals(s.status())) {
        withMissing = new ReportModel.SnapshotView(s.id(), s.name(), s.displayName(), s.sourceUrl(),
            ReportModel.FAILED, s.reviewState(), s.reviewReason(), s.review(), s.diffRatio(), s.comparisons(),
            missingIn);
      }
      finalSnapshots.add(withMissing);
    }

    return new ReportModel(buildInfo(), summary(finalSnapshots, missing, failed), finalSnapshots, missing, failed,
        new ArrayList<>(environments));
  }

  // ---------------------------------------------------------------- build + summary

  /** An attribute of an included resource, such as the commit or the baseline build; null when not included. */
  private String includedAttr(String relationship, String type, String attribute) {
    String id = Json.str(buildResponse, "data", "relationships", relationship, "data", "id");
    if (id == null) {
      return null;
    }
    for (Object o : Json.list(buildResponse, "included")) {
      if (type.equals(Json.str(o, "type")) && id.equals(Json.str(o, "id"))) {
        return Json.str(o, "attributes", attribute);
      }
    }
    return null;
  }

  private String commitAttr(String attribute) {
    return includedAttr("commit", "commits", attribute);
  }

  private String baseAttr(String attribute) {
    return includedAttr("base-build", "builds", attribute);
  }

  private Long baseAttrLong(String attribute) {
    String v = baseAttr(attribute);
    try {
      return v == null ? null : Long.valueOf(v);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** The name of whoever approved the build (the API gives it for the whole build only, never per snapshot). */
  private String approverName() {
    String id = Json.str(buildResponse, "data", "relationships", "approved-by", "data", "id");
    if (id == null) {
      return null;
    }
    for (Object o : Json.list(buildResponse, "included")) {
      if ("users".equals(Json.str(o, "type")) && id.equals(Json.str(o, "id"))) {
        return Json.str(o, "attributes", "name");
      }
    }
    return null;
  }

  private ReportModel.BuildInfo buildInfo() {
    Map<String, Object> a = Json.obj(buildResponse, "data", "attributes");
    return new ReportModel.BuildInfo(
        Json.str(buildResponse, "data", "id"),
        asLong(Json.get(a, "build-number")),
        Json.str(a, "branch"),
        Json.str(a, "type"),
        Json.str(a, "state"),
        Json.str(a, "review-state"),
        Json.str(a, "review-state-reason"),
        Json.str(a, "web-url"),
        Json.str(a, "created-at"),
        Json.str(a, "finished-at"),
        Json.str(a, "approved-at"),
        approverName(),
        firstNonNull(Json.str(a, "cli-start-time"), Json.str(a, "created-at")),
        commitAttr("sha"),
        commitAttr("message"),
        baseAttrLong("build-number"),
        baseAttr("branch"),
        baseAttr("web-url"),
        Boolean.TRUE.equals(Json.get(a, "partial")),
        Json.str(a, "failure-reason"));
  }

  private ReportModel.Summary summary(List<ReportModel.SnapshotView> views, List<ReportModel.NamedSnapshot> missing,
      List<ReportModel.NamedSnapshot> failed) {
    long derivedUnreviewed = 0;
    long derivedApproved = 0;
    long derivedChangesRequested = 0;
    long derivedRejected = 0;
    long derivedUnchanged = 0;
    long changedCount = 0;
    long newCount = 0;
    long aiChanges = 0;
    long potentialBugs = 0;
    for (ReportModel.SnapshotView s : views) {
      switch (s.status()) {
        case ReportModel.UNCHANGED:
          derivedUnchanged++;
          break;
        case ReportModel.FAILED:
          break;
        default:
          if (ReportModel.NEW.equals(s.status())) {
            newCount++;
          } else {
            changedCount++;
          }
          switch (s.review()) {
            case ReportModel.REVIEW_APPROVED:
            case ReportModel.REVIEW_AUTO_APPROVED:
              derivedApproved++;
              break;
            case ReportModel.REVIEW_CHANGES_REQUESTED:
              derivedChangesRequested++;
              break;
            case ReportModel.REVIEW_REJECTED:
              derivedRejected++;
              break;
            default:
              derivedUnreviewed++;
          }
      }
      // aiChanges counts every difference the agent described. potentialBugs counts snapshots, once each, even when
      // the same bug is flagged in several browsers, so it matches the "flagged as potential bugs" line in the report.
      boolean flagged = false;
      for (ReportModel.ComparisonView c : s.comparisons()) {
        for (ReportModel.Change ch : c.changes()) {
          aiChanges++;
          flagged |= ch.isPotentialBug();
        }
      }
      if (flagged) {
        potentialBugs++;
      }
    }

    // The counts come from the snapshots listed in the report, so a number on a card always matches its list. Percy's own
    // counts can include snapshots the dashboard cannot open: rejecting a build marks even snapshots with no difference.
    long unreviewed = derivedUnreviewed;
    long approved = derivedApproved;
    long changesRequested = derivedChangesRequested;
    long rejected = derivedRejected;
    long unchanged = derivedUnchanged;
    long failedCount = Math.max(failed.size(), asLongOr(Json.get(buildResponse, "meta", "failed_snapshots_count"), 0));

    return new ReportModel.Summary(views.size(), changedCount, unchanged, newCount,
        missing.size(), failedCount, unreviewed, approved, changesRequested, rejected, aiChanges, potentialBugs);
  }

  // ---------------------------------------------------------------- snapshots

  private ReportModel.SnapshotView toSnapshot(Map<String, Object> snap, Map<String, Map<String, Object>> included) {
    Map<String, Object> a = Json.obj(snap, "attributes");
    List<ReportModel.ComparisonView> comparisons = new ArrayList<>();
    for (Object ref : Json.list(snap, "relationships", "comparisons", "data")) {
      Map<String, Object> cmp = included.get("comparisons:" + Json.str(ref, "id"));
      if (cmp != null) {
        comparisons.add(toComparison(cmp, included));
      }
    }
    comparisons.sort(Comparator.comparing(ReportModel.ComparisonView::browser)
        .thenComparingLong(ReportModel.ComparisonView::width));

    String reviewState = Json.str(a, "review-state");
    String reason = Json.str(a, "review-state-reason");

    return new ReportModel.SnapshotView(
        Json.str(snap, "id"),
        Json.str(a, "name"),
        Json.str(a, "display-name"),
        Json.str(a, "source-url"),
        statusOf(reviewState, reason, comparisons),
        reviewState,
        reason,
        reviewOf(reviewState, reason),
        asDouble(Json.get(a, "diff-ratio")),
        comparisons,
        new ArrayList<>());
  }

  static String statusOf(String reviewState, String reason, List<ReportModel.ComparisonView> comparisons) {
    if ("failed".equals(reviewState)) {
      return ReportModel.FAILED;
    }
    if (reason != null && UNCHANGED_REASONS.contains(reason)) {
      return ReportModel.UNCHANGED;
    }
    boolean hasHead = false;
    boolean hasBase = false;
    for (ReportModel.ComparisonView c : comparisons) {
      hasHead |= c.head() != null;
      hasBase |= c.base() != null;
    }
    if (hasHead && !hasBase) {
      return ReportModel.NEW;
    }
    // A snapshot whose screenshots all match the baseline is unchanged, whatever its review state: rejecting a build in
    // Percy marks every snapshot in it as rejected, including the ones that never had a difference.
    boolean anyDifference = false;
    for (ReportModel.ComparisonView c : comparisons) {
      boolean differs = c.diff() != null || (c.diffRatio() != null && c.diffRatio() > 0);
      boolean addedScreenshot = c.head() != null && c.base() == null;
      anyDifference |= differs || addedScreenshot;
    }
    return anyDifference ? ReportModel.CHANGED : ReportModel.UNCHANGED;
  }

  static String reviewOf(String reviewState, String reason) {
    if (reason != null) {
      if (APPROVED_REASONS.contains(reason)) {
        return ReportModel.REVIEW_APPROVED;
      }
      if (AUTO_APPROVED_REASONS.contains(reason)) {
        return ReportModel.REVIEW_AUTO_APPROVED;
      }
      if (CHANGES_REQUESTED_REASONS.contains(reason)) {
        return ReportModel.REVIEW_CHANGES_REQUESTED;
      }
      if (REJECTED_REASON.equals(reason)) {
        return ReportModel.REVIEW_REJECTED;
      }
      if (UNCHANGED_REASONS.contains(reason)) {
        return ReportModel.REVIEW_NONE;
      }
    }
    if ("approved".equals(reviewState)) {
      return ReportModel.REVIEW_APPROVED;
    }
    if ("changes_requested".equals(reviewState)) {
      return ReportModel.REVIEW_CHANGES_REQUESTED;
    }
    if ("rejected".equals(reviewState)) {
      return ReportModel.REVIEW_REJECTED;
    }
    return ReportModel.REVIEW_UNREVIEWED;
  }

  private ReportModel.ComparisonView toComparison(Map<String, Object> cmp,
      Map<String, Map<String, Object>> included) {
    Map<String, Object> a = Json.obj(cmp, "attributes");
    Map<String, Object> browser = included.get("browsers:" + Json.str(cmp, "relationships", "browser", "data", "id"));
    String family = null;
    if (browser != null) {
      Map<String, Object> fam =
          included.get("browser-families:" + Json.str(browser, "relationships", "browser-family", "data", "id"));
      family = Json.str(fam, "attributes", "name");
    }

    // Percy on Automate comparisons have no browser object; the browser, OS and device sit on the comparison tag.
    String version = Json.str(browser, "attributes", "version");
    String os = null;
    String osName = null;
    String device = null;
    Map<String, Object> tag = included.get("comparison-tags:" + Json.str(cmp, "relationships", "comparison-tag", "data", "id"));
    if (browser == null && tag != null) {
      String browserName = Json.str(tag, "attributes", "browser-name");
      family = browserName != null ? capitalize(browserName) : Json.str(tag, "attributes", "name");
      version = Json.str(tag, "attributes", "browser-version");
      osName = Json.str(tag, "attributes", "os-name");
      String osVersion = Json.str(tag, "attributes", "os-version");
      os = osName == null ? null : (osVersion == null ? osName : osName + " " + osVersion);
      // Desktop configurations are named by their OS and browser; anything else is a device, named by the tag.
      if (osName != null && !isDesktopOs(osName)) {
        String name = Json.str(tag, "attributes", "name");
        device = name == null ? null : name.replace('_', ' ').trim();
        version = null; // on devices Percy puts the device name in the browser-version field
      }
    }

    List<ReportModel.Change> changes = new ArrayList<>();
    for (Object region : Json.list(a, "applied-regions")) {
      if ("ai".equals(Json.str(region, "type")) && !Boolean.TRUE.equals(Json.get(region, "ignored"))) {
        changes.add(toChange(region));
      }
    }

    return new ReportModel.ComparisonView(
        Json.str(cmp, "id"),
        family == null ? "Unknown browser" : family,
        version,
        osName,
        os,
        device,
        asLongOr(Json.get(a, "width"), 0),
        Json.str(a, "state"),
        asDouble(Json.get(a, "diff-ratio")),
        screenshotImage(cmp, "base-screenshot", included),
        screenshotImage(cmp, "head-screenshot", included),
        image(included.get("images:" + Json.str(cmp, "relationships", "diff-image", "data", "id"))),
        changes,
        viewFilter(Json.str(cmp, "relationships", "browser", "data", "id"), asLongOr(Json.get(a, "width"), 0), tag,
            Json.str(cmp, "relationships", "comparison-tag", "data", "id")));
  }

  /**
   * The new dashboard opens a snapshot from a link only when the link also carries its filter code ("f"); without it
   * the dashboard falls back to the first snapshot. This builds the code that opens the snapshot on exactly this
   * screenshot, in the shape the dashboard writes itself. Web builds pick the tab with the browser id and width
   * ("b", "w"); the snapshot list stays unfiltered. Percy on Automate builds list by OS, device, browser, orientation,
   * resolution and comparison tag, and pick the device with its slug, width and resolution ("cts", "w", "vr"). App
   * Percy builds list by comparison tag and pick the device by slug. The result is already URL-encoded.
   */
  static String viewFilter(String browserId, long width, Map<String, Object> tag, String tagId) {
    String b = "";
    String w = width > 0 ? String.valueOf(width) : "";
    String os = "";
    String dn = "";
    String ab = "";
    String or = "";
    String rs = "";
    String ct = "";
    String cts = "";
    String vr = "";
    if (tag != null && tagId != null) {
      ct = tagId;
      cts = nullToEmpty(Json.str(tag, "attributes", "slug"));
      String browserName = Json.str(tag, "attributes", "browser-name");
      if (browserName == null) {
        w = ""; // App Percy: the device alone selects the screenshot
      } else {
        String osName = Json.str(tag, "attributes", "os-name");
        String osVersion = Json.str(tag, "attributes", "os-version");
        os = osName == null ? "" : osName + (osVersion == null ? "" : ":" + osVersion);
        dn = nullToEmpty(Json.str(tag, "attributes", "name"));
        String browserVersion = Json.str(tag, "attributes", "browser-version");
        ab = browserName + (browserVersion == null ? "" : ":" + browserVersion);
        or = nullToEmpty(Json.str(tag, "attributes", "orientation"));
        rs = nullToEmpty(Json.str(tag, "attributes", "resolution"));
        vr = rs;
        Object tagWidth = Json.get(tag, "attributes", "width");
        if (tagWidth != null) {
          w = String.valueOf(asLongOr(tagWidth, width));
        }
      }
    } else {
      b = nullToEmpty(browserId);
    }
    String f = "c:ch|sc:ur,cr,ap|bi:|ws:|g:sd|os:" + os + "|dn:" + dn + "|ab:" + ab + "|or:" + or + "|rs:" + rs
        + "|tcc:|tci:0|dt:default|ct:" + ct
        + (b.isEmpty() ? "" : "|b:" + b) + (w.isEmpty() ? "" : "|w:" + w)
        + (cts.isEmpty() ? "" : "|cts:" + cts) + (vr.isEmpty() ? "" : "|vr:" + vr) + "|v:oh|ai:true";
    return java.net.URLEncoder.encode(f, java.nio.charset.StandardCharsets.UTF_8);
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }

  private static boolean isDesktopOs(String osName) {
    String n = osName.toLowerCase(java.util.Locale.ROOT);
    return n.startsWith("windows") || n.startsWith("os x") || n.startsWith("macos") || n.startsWith("mac os")
        || n.startsWith("linux");
  }

  private static String capitalize(String s) {
    return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /** The description fields sit at the top of the region; older shapes keep them under all_region_info[0]. */
  private static ReportModel.Change toChange(Object region) {
    Object info = Json.get(region, "all_region_info", 0);
    return new ReportModel.Change(
        firstNonNull(Json.str(region, "change_type"), Json.str(info, "change_type")),
        firstNonNull(Json.str(region, "change_title"), Json.str(info, "change_title")),
        firstNonNull(Json.str(region, "change_description"), Json.str(info, "change_description")),
        firstNonNull(Json.str(region, "change_reason"), Json.str(info, "change_reason")),
        firstNonNull(Json.str(region, "visual_quality"), Json.str(info, "visual_quality")),
        Json.obj(region, "coordinates"));
  }

  private static ReportModel.Image screenshotImage(Map<String, Object> cmp, String rel,
      Map<String, Map<String, Object>> included) {
    String screenshotId = Json.str(cmp, "relationships", rel, "data", "id");
    if (screenshotId == null) {
      return null;
    }
    Map<String, Object> screenshot = included.get("screenshots:" + screenshotId);
    return image(included.get("images:" + Json.str(screenshot, "relationships", "image", "data", "id")));
  }

  private static ReportModel.Image image(Map<String, Object> img) {
    if (img == null) {
      return null;
    }
    String url = Json.str(img, "attributes", "url");
    return url == null ? null
        : new ReportModel.Image(url, asLong(Json.get(img, "attributes", "width")),
            asLong(Json.get(img, "attributes", "height")));
  }

  private static List<ReportModel.NamedSnapshot> named(Map<String, Object> response) {
    List<ReportModel.NamedSnapshot> out = new ArrayList<>();
    for (Object o : Json.list(response, "data")) {
      out.add(new ReportModel.NamedSnapshot(Json.str(o, "id"), Json.str(o, "attributes", "name")));
    }
    return out;
  }

  // ---------------------------------------------------------------- small helpers

  private static Long asLong(Object v) {
    return v instanceof Number ? ((Number) v).longValue() : null;
  }

  private static long asLongOr(Object v, long fallback) {
    return v instanceof Number ? ((Number) v).longValue() : fallback;
  }

  private static Double asDouble(Object v) {
    return v instanceof Number ? ((Number) v).doubleValue() : null;
  }

  private static String firstNonNull(String a, String b) {
    return a != null ? a : b;
  }
}
