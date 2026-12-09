package io.percy.report;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything the report needs, already reduced from Percy's API shape. {@link #toMap()} gives the plain
 * structure that is written as JSON into the HTML report (and into the ZIP).
 */
final class ReportModel {
  /** How a snapshot compares with its baseline. Matches the Percy dashboard's grouping. */
  static final String CHANGED = "changed";
  static final String NEW = "new";
  static final String UNCHANGED = "unchanged";
  static final String FAILED = "failed";

  /** Review outcome, independent of {@code status}. */
  static final String REVIEW_UNREVIEWED = "unreviewed";
  static final String REVIEW_APPROVED = "approved";
  static final String REVIEW_AUTO_APPROVED = "auto_approved";
  static final String REVIEW_CHANGES_REQUESTED = "changes_requested";
  /** Percy's "Rejected": the snapshot, or the whole build, was rejected rather than sent back for changes. */
  static final String REVIEW_REJECTED = "rejected";
  static final String REVIEW_NONE = "none";

  record Image(String url, Long width, Long height) {
    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("url", url);
      m.put("width", width);
      m.put("height", height);
      return m;
    }
  }

  /** One difference described by Percy's Visual Review Agent. */
  record Change(String type, String title, String description, String reason, String quality, Map<String, Object> box) {
    /** The agent flags likely defects as an "irregularity". */
    boolean isPotentialBug() {
      return "irregularity".equals(quality);
    }

    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("type", type);
      m.put("title", title);
      m.put("description", description);
      m.put("reason", reason);
      m.put("quality", quality);
      m.put("potentialBug", isPotentialBug());
      m.put("box", box);
      return m;
    }
  }

  /**
   * {@code osName}, {@code os} ("Windows 11") and {@code device} are only set for Percy on Automate builds.
   * {@code device} is the device name of a mobile configuration; desktop configurations have none.
   * {@code viewFilter} is the dashboard's filter code that selects exactly this screenshot (see ReportBuilder).
   */
  record ComparisonView(String id, String browser, String browserVersion, String osName, String os, String device,
      long width, String state, Double diffRatio, Image base, Image head, Image diff, List<Change> changes,
      String viewFilter) {
    boolean isDesktop() {
      return device == null;
    }

    /** The dashboard's wording: "Chrome [v131] · Windows 11 · 1200px" or "Safari · iPhone 16 · iOS 18". */
    String environment() {
      if (os == null) {
        return browser + " " + width;
      }
      if (device != null) {
        // App Percy (native app) comparisons have no browser, so the browser falls back to the device name.
        return browser.equals(device) ? device + " · " + os : browser + " · " + device + " · " + os;
      }
      String name = browserVersion == null ? browser : browser + " [v" + browserVersion + "]";
      return name + " · " + os + " · " + width + "px";
    }

    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("browser", browser);
      m.put("browserVersion", browserVersion);
      m.put("osName", osName);
      m.put("os", os);
      m.put("device", device);
      m.put("width", width);
      m.put("environment", environment());
      m.put("state", state);
      m.put("diffRatio", diffRatio);
      m.put("base", base == null ? null : base.toMap());
      m.put("head", head == null ? null : head.toMap());
      m.put("diff", diff == null ? null : diff.toMap());
      List<Object> list = new ArrayList<>();
      for (Change c : changes) {
        list.add(c.toMap());
      }
      m.put("changes", list);
      m.put("viewFilter", viewFilter);
      return m;
    }
  }

  /** {@code sourceUrl} is the address of the web page; only web builds have it. */
  record SnapshotView(String id, String name, String displayName, String sourceUrl, String status,
      String reviewState, String reviewReason, String review, Double diffRatio, List<ComparisonView> comparisons,
      List<String> missingIn) {
    SnapshotView withMissingIn(List<String> missing) {
      return new SnapshotView(id, name, displayName, sourceUrl, status, reviewState, reviewReason, review,
          diffRatio, comparisons, missing);
    }

    int changeCount() {
      int n = 0;
      for (ComparisonView c : comparisons) {
        n += c.changes().size();
      }
      return n;
    }

    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("name", name);
      m.put("displayName", displayName);
      m.put("sourceUrl", sourceUrl);
      m.put("status", status);
      m.put("reviewState", reviewState);
      m.put("reviewReason", reviewReason);
      m.put("review", review);
      m.put("diffRatio", diffRatio);
      m.put("missingIn", missingIn);
      List<Object> list = new ArrayList<>();
      for (ComparisonView c : comparisons) {
        list.add(c.toMap());
      }
      m.put("comparisons", list);
      return m;
    }
  }

  /** A snapshot that existed in the baseline but was not taken in this build, or one that failed to render. */
  record NamedSnapshot(String id, String name) {
    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("name", name);
      return m;
    }
  }

  record BuildInfo(String id, Long number, String branch, String type, String state, String reviewState,
      String reviewStateReason, String webUrl, String createdAt, String finishedAt, String approvedAt,
      String approvedBy, String startedAt, String commitSha, String commitMessage, Long baseNumber,
      String baseBranch, String baseWebUrl, boolean partial, String failureReason) {
    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", id);
      m.put("number", number);
      m.put("branch", branch);
      m.put("type", type);
      m.put("state", state);
      m.put("reviewState", reviewState);
      m.put("reviewStateReason", reviewStateReason);
      m.put("webUrl", webUrl);
      m.put("createdAt", createdAt);
      m.put("finishedAt", finishedAt);
      m.put("approvedAt", approvedAt);
      m.put("approvedBy", approvedBy);
      m.put("startedAt", startedAt);
      m.put("commitSha", commitSha);
      m.put("commitMessage", commitMessage);
      m.put("baseNumber", baseNumber);
      m.put("baseBranch", baseBranch);
      m.put("baseWebUrl", baseWebUrl);
      m.put("partial", partial);
      m.put("failureReason", failureReason);
      return m;
    }
  }

  /**
   * Headline counts, one per snapshot listed in the report. {@code changed}, {@code new}, {@code unchanged} and
   * {@code failed} never overlap, so with {@code missing} (not in this build) they describe every snapshot once.
   * {@code unreviewed}, {@code approved}, {@code changesRequested} and {@code rejected} cover both changed and new
   * snapshots, because Percy reviews both. {@code aiChanges} counts every difference the agent described, across all
   * browsers; {@code potentialBugs} counts snapshots with at least one difference flagged as a likely bug.
   */
  record Summary(long total, long changed, long unchanged, long newCount, long missing, long failed,
      long unreviewed, long approved, long changesRequested, long rejected, long aiChanges, long potentialBugs) {
    Map<String, Object> toMap() {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("total", total);
      m.put("changed", changed);
      m.put("unchanged", unchanged);
      m.put("new", newCount);
      m.put("missing", missing);
      m.put("failed", failed);
      m.put("unreviewed", unreviewed);
      m.put("approved", approved);
      m.put("changesRequested", changesRequested);
      m.put("rejected", rejected);
      m.put("aiChanges", aiChanges);
      m.put("potentialBugs", potentialBugs);
      return m;
    }
  }

  final BuildInfo build;
  final Summary summary;
  final List<SnapshotView> snapshots;
  final List<NamedSnapshot> missing;
  final List<NamedSnapshot> failed;
  /** Every browser and width seen in the build, e.g. "Chrome 1280". */
  final List<String> environments;

  ReportModel(BuildInfo build, Summary summary, List<SnapshotView> snapshots, List<NamedSnapshot> missing,
      List<NamedSnapshot> failed, List<String> environments) {
    this.build = build;
    this.summary = summary;
    this.snapshots = snapshots;
    this.missing = missing;
    this.failed = failed;
    this.environments = environments;
  }

  Map<String, Object> toMap() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("build", build.toMap());
    m.put("summary", summary.toMap());
    m.put("environments", environments);
    List<Object> snaps = new ArrayList<>();
    for (SnapshotView s : snapshots) {
      snaps.add(s.toMap());
    }
    m.put("snapshots", snaps);
    List<Object> miss = new ArrayList<>();
    for (NamedSnapshot s : missing) {
      miss.add(s.toMap());
    }
    m.put("missing", miss);
    List<Object> fail = new ArrayList<>();
    for (NamedSnapshot s : failed) {
      fail.add(s.toMap());
    }
    m.put("failed", fail);
    return m;
  }
}
