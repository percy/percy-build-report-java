package io.percy.report;

import java.net.URI;
import java.net.URISyntaxException;

/** Builds links into the new Percy dashboard from the {@code web-url} the API returns. */
final class DashboardLinks {
  private DashboardLinks() {}

  /**
   * {@code https://percy.io/<org>/web/<project>/builds/<id>} becomes
   * {@code https://dashboard.percy.io/web/projects/<project>/builds/<id>?org=<org>}. App Percy builds
   * ({@code .../app/...}) get the same treatment under {@code /app/projects/}. Anything that does not match
   * those shapes (unexpected hosts) is returned unchanged so the link still works.
   */
  static String build(String webUrl) {
    return compose(webUrl, null);
  }

  static String snapshot(String webUrl, String snapshotId) {
    return compose(webUrl, snapshotId);
  }

  private static String compose(String webUrl, String snapshotId) {
    if (webUrl == null || webUrl.isBlank()) {
      return null;
    }
    try {
      URI uri = new URI(webUrl);
      String[] seg = uri.getPath() == null ? new String[0] : uri.getPath().replaceFirst("^/", "").split("/");
      boolean shapeOk = seg.length >= 4 && ("web".equals(seg[1]) || "app".equals(seg[1])) && "builds".equals(seg[3])
          && "https".equals(uri.getScheme());
      if (!shapeOk) {
        return webUrl;
      }
      String host = "percy.io".equals(uri.getHost()) ? "dashboard.percy.io" : uri.getHost();
      String buildId = seg.length > 4 ? seg[4] : "";
      String url = "https://" + host + "/" + seg[1] + "/projects/" + seg[2] + "/builds/" + buildId;
      String query = (snapshotId == null ? "" : "snapshotId=" + snapshotId + "&") + "org=" + seg[0];
      return url + "?" + query;
    } catch (URISyntaxException e) {
      return webUrl;
    }
  }
}
