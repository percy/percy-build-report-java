package io.percy.report;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Prepares the report data, renders the HTML, and writes a folder or a ZIP. */
final class ReportWriter {
  private ReportWriter() {}

  private static final String DATA_PLACEHOLDER = "__REPORT_DATA__";
  private static final String TITLE_PLACEHOLDER = "__TITLE__";

  // ---------------------------------------------------------------- data

  /**
   * The model as plain data for the viewer. Unchanged snapshots and unchanged screenshots keep no images, so the
   * report stays small and only needed images are ever downloaded.
   */
  @SuppressWarnings("unchecked")
  static Map<String, Object> prepare(ReportModel model, String generatedAt, String version, boolean imagesBundled) {
    Map<String, Object> report = model.toMap();
    String webUrl = model.build.webUrl();

    Map<String, Object> build = (Map<String, Object>) report.get("build");
    build.put("dashboardUrl", DashboardLinks.build(webUrl));
    build.put("baseDashboardUrl", DashboardLinks.build(model.build.baseWebUrl()));

    for (Object s : (List<Object>) report.get("snapshots")) {
      Map<String, Object> snap = (Map<String, Object>) s;
      snap.put("dashboardUrl", DashboardLinks.snapshot(webUrl, String.valueOf(snap.get("id"))));
      String status = String.valueOf(snap.get("status"));
      for (Object c : (List<Object>) snap.get("comparisons")) {
        Map<String, Object> cmp = (Map<String, Object>) c;
        boolean hasDiff = cmp.get("diff") != null;
        // A screenshot with no baseline in a snapshot that has one elsewhere: a device or browser added to the run.
        boolean newOnDevice = ReportModel.CHANGED.equals(status) && cmp.get("head") != null && cmp.get("base") == null;
        boolean changed = ReportModel.NEW.equals(status) || (ReportModel.CHANGED.equals(status) && (hasDiff || newOnDevice));
        cmp.put("changed", changed);
        cmp.put("newOnDevice", newOnDevice);
        if (!changed) {
          cmp.put("base", null);
          cmp.put("head", null);
          cmp.put("diff", null);
          cmp.put("changes", new ArrayList<>());
        }
      }
    }

    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("generatedAt", generatedAt);
    meta.put("version", version);
    meta.put("imagesBundled", imagesBundled);
    report.put("meta", meta);
    return report;
  }

  /** Every distinct image URL the viewer will show. */
  @SuppressWarnings("unchecked")
  static List<String> imageUrls(Map<String, Object> report) {
    Set<String> urls = new LinkedHashSet<>();
    forEachImage(report, img -> urls.add((String) img.get("url")));
    return new ArrayList<>(urls);
  }

  /** Replaces image URLs using the given map (URLs without an entry are left as they are). */
  static void rewriteImages(Map<String, Object> report, Map<String, String> urlToLocal) {
    forEachImage(report, img -> {
      String local = urlToLocal.get((String) img.get("url"));
      if (local != null) {
        img.put("url", local);
      }
    });
  }

  @SuppressWarnings("unchecked")
  private static void forEachImage(Map<String, Object> report, java.util.function.Consumer<Map<String, Object>> fn) {
    for (Object s : (List<Object>) report.get("snapshots")) {
      for (Object c : (List<Object>) ((Map<String, Object>) s).get("comparisons")) {
        for (String key : new String[] {"base", "head", "diff"}) {
          Object img = ((Map<String, Object>) c).get(key);
          if (img instanceof Map && ((Map<String, Object>) img).get("url") instanceof String) {
            fn.accept((Map<String, Object>) img);
          }
        }
      }
    }
  }

  // ---------------------------------------------------------------- html

  static String html(Map<String, Object> report) throws IOException {
    String template;
    try (InputStream in = ReportWriter.class.getResourceAsStream("/viewer.html")) {
      if (in == null) {
        throw new IOException("viewer.html is missing from the JAR");
      }
      template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    String title = "Percy build report";
    Object number = Json.get(report, "build", "number");
    if (number != null) {
      title += " - build " + number;
    }
    String withTitle = template.replace(TITLE_PLACEHOLDER, escapeHtml(title));
    int at = withTitle.indexOf(DATA_PLACEHOLDER);
    if (at < 0) {
      throw new IOException("viewer.html has no data placeholder");
    }
    // The data goes in last, so nothing inside it can be mistaken for a placeholder.
    return withTitle.substring(0, at) + Json.write(report) + withTitle.substring(at + DATA_PLACEHOLDER.length());
  }

  static String escapeHtml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }

  // ---------------------------------------------------------------- sinks

  /** Where the report files go. Paths are relative, like {@code index.html} and {@code images/ab12.png}. */
  interface Sink extends AutoCloseable {
    /** @param compress false for images, which are already compressed */
    void write(String path, byte[] data, boolean compress) throws IOException;

    long bytesWritten();

    @Override
    void close() throws IOException;
  }

  static final class DirSink implements Sink {
    private final Path root;
    private long bytes;

    DirSink(Path root) throws IOException {
      this.root = root.toAbsolutePath().normalize();
      Files.createDirectories(this.root);
    }

    @Override
    public void write(String path, byte[] data, boolean compress) throws IOException {
      Path target = root.resolve(path).normalize();
      if (!target.startsWith(root)) {
        throw new IOException("Refusing to write outside the output folder: " + path);
      }
      Files.createDirectories(target.getParent());
      Files.write(target, data);
      bytes += data.length;
    }

    @Override
    public long bytesWritten() {
      return bytes;
    }

    @Override
    public void close() {}
  }

  static final class ZipSink implements Sink {
    private final ZipOutputStream zip;
    private long bytes;

    ZipSink(Path file) throws IOException {
      Path abs = file.toAbsolutePath().normalize();
      if (abs.getParent() != null) {
        Files.createDirectories(abs.getParent());
      }
      OutputStream out = Files.newOutputStream(abs);
      this.zip = new ZipOutputStream(out);
    }

    @Override
    public void write(String path, byte[] data, boolean compress) throws IOException {
      zip.setLevel(compress ? Deflater.DEFAULT_COMPRESSION : Deflater.NO_COMPRESSION);
      zip.putNextEntry(new ZipEntry(path));
      zip.write(data);
      zip.closeEntry();
      bytes += data.length;
    }

    @Override
    public long bytesWritten() {
      return bytes;
    }

    @Override
    public void close() throws IOException {
      zip.close();
    }
  }
}
