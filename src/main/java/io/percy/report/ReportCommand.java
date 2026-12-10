package io.percy.report;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** The command behind `java -jar percy-build-report-java.jar`: fetch, build the model, write the report. */
final class ReportCommand {
  static final int OK = 0;
  static final int ERROR = 1;
  static final int USAGE = 2;
  /** The report was written, but some images could not be downloaded and still point at Percy. */
  static final int IMAGES_INCOMPLETE = 3;

  static final String USAGE_TEXT = String.join("\n",
      "Usage: java -jar percy-build-report-java.jar --token <token> --build-id <build-id> [options]",
      "       java -jar percy-build-report-java.jar <build-id> [options]      (token from PERCY_TOKEN)",
      "",
      "Writes a standalone HTML report for a Percy build.",
      "",
      "Required:",
      "  --build-id <id>   The Percy build ID (the number at the end of the build's URL). May also be given as the",
      "                    first argument.",
      "  --token <token>   Percy project token with read access (read-only or full-access). If omitted, the",
      "                    PERCY_TOKEN environment variable is used. In CI prefer PERCY_TOKEN from a secret variable:",
      "                    a token on the command line can be seen in process lists.",
      "",
      "Environment:",
      "  PERCY_TOKEN      Percy project token, used when --token is not given.",
      "  PERCY_API_URL    Percy API base URL (default: " + PercyClient.DEFAULT_BASE_URL + ")",
      "",
      "Options:",
      "  --output <path>   Where to write the report (default: ./percy-report)",
      "  --zip             Download the images and write one ZIP (<path>.zip) holding the HTML and images,",
      "                    for use offline. Without this flag the report is a folder whose images load from Percy.",
      "  --self-contained  Download the images into <path>/images so the folder works offline (no ZIP).",
      "                    (--bundle-images is the older name for the same option.) --zip turns this on.",
      "  --wait <minutes>  How long to wait for a build that is still processing (default: 10, 0 = don't wait)",
      "  --version         Print the version",
      "  --help            Show this help",
      "",
      "Exit codes: 0 done, 1 error, 2 bad usage, 3 report written but some images could not be downloaded.");

  record Options(String buildId, String token, String output, boolean zip, boolean bundleImages, int waitMinutes,
      boolean help, boolean version) {
    /** The token must never end up in a log line, so it is left out. */
    @Override
    public String toString() {
      return "Options[buildId=" + buildId + ", output=" + output + ", zip=" + zip + ", bundleImages=" + bundleImages
          + ", waitMinutes=" + waitMinutes + "]";
    }
  }

  private ReportCommand() {}

  // ---------------------------------------------------------------- arguments

  static Options parse(String[] args) {
    String buildId = null;
    String token = null;
    String output = "percy-report";
    boolean zip = false;
    boolean bundle = false;
    boolean help = false;
    boolean version = false;
    int wait = 10;
    for (int i = 0; i < args.length; i++) {
      String a = args[i];
      String inlineValue = null;
      if (a.startsWith("--") && a.contains("=")) {
        inlineValue = a.substring(a.indexOf('=') + 1);
        a = a.substring(0, a.indexOf('='));
      }
      switch (a) {
        case "--help":
        case "-h":
          help = true;
          break;
        case "--version":
          version = true;
          break;
        case "--zip":
          zip = true;
          break;
        case "--self-contained":
        case "--bundle-images": // the older name for --self-contained
          bundle = true;
          break;
        case "--token":
        case "-t":
          token = inlineValue != null ? inlineValue : i + 1 < args.length ? args[++i] : null;
          if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("--token needs a value");
          }
          token = token.trim();
          break;
        case "--build-id":
        case "-b":
          String id = inlineValue != null ? inlineValue : i + 1 < args.length ? args[++i] : null;
          if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("--build-id needs a build ID");
          }
          if (buildId != null && !buildId.equals(id.trim())) {
            throw new IllegalArgumentException("Only one build ID can be given");
          }
          buildId = id.trim();
          break;
        case "--output":
        case "-o":
          if (inlineValue != null) {
            output = inlineValue;
          } else if (i + 1 < args.length) {
            output = args[++i];
          } else {
            throw new IllegalArgumentException("--output needs a path");
          }
          if (output.isBlank()) {
            throw new IllegalArgumentException("--output needs a path");
          }
          break;
        case "--wait":
          String v = inlineValue != null ? inlineValue : i + 1 < args.length ? args[++i] : null;
          try {
            wait = Integer.parseInt(v == null ? "" : v.trim());
          } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--wait needs a number of minutes");
          }
          if (wait < 0 || wait > 240) {
            throw new IllegalArgumentException("--wait must be between 0 and 240 minutes");
          }
          break;
        default:
          if (a.startsWith("-")) {
            throw new IllegalArgumentException("Unknown option: " + a);
          }
          if (buildId != null && !buildId.equals(a)) {
            throw new IllegalArgumentException("Only one build ID can be given");
          }
          buildId = a;
      }
    }
    if (!help && !version) {
      if (buildId == null) {
        throw new IllegalArgumentException("A build ID is required");
      }
      PercyClient.requireId(buildId);
    }
    return new Options(buildId, token, output, zip, bundle, wait, help, version);
  }

  // ---------------------------------------------------------------- run

  static int run(String[] args, Map<String, String> env, PrintStream out, PrintStream err,
      PercyClient.Sleeper sleeper, ImageDownloader.Fetcher fetcher) {
    Options opts;
    try {
      opts = parse(args);
    } catch (IllegalArgumentException e) {
      err.println("Error: " + e.getMessage());
      err.println();
      err.println(USAGE_TEXT);
      return USAGE;
    }
    if (opts.help()) {
      out.println(USAGE_TEXT);
      return OK;
    }
    if (opts.version()) {
      out.println(Main.version());
      return OK;
    }

    String token = opts.token() != null ? opts.token() : env.get("PERCY_TOKEN");
    if (token == null || token.isBlank()) {
      err.println("Error: a Percy token is required. Pass --token <token> or set PERCY_TOKEN "
          + "(a read-only or full-access project token).");
      return USAGE;
    }

    try {
      PercyClient client = new PercyClient(
          env.getOrDefault("PERCY_API_URL", PercyClient.DEFAULT_BASE_URL), token, sleeper);
      return generate(opts, client, err, out, sleeper, fetcher);
    } catch (PercyClient.ApiException e) {
      err.println("Error: " + e.getMessage());
      return ERROR;
    } catch (IOException e) {
      err.println("Error: " + e.getMessage());
      return ERROR;
    } catch (IllegalArgumentException e) {
      err.println("Error: " + e.getMessage());
      return USAGE;
    }
  }

  private static int generate(Options opts, PercyClient client, PrintStream err, PrintStream out,
      PercyClient.Sleeper sleeper, ImageDownloader.Fetcher fetcher) throws IOException {
    checkOutputIsWritable(opts);
    Map<String, Object> buildResponse = waitForBuild(opts, client, err, sleeper);
    boolean partial = Boolean.TRUE.equals(Json.get(buildResponse, "data", "attributes", "partial"));
    Object total = Json.get(buildResponse, "data", "attributes", "total-snapshots");

    ReportBuilder builder = new ReportBuilder(buildResponse);
    int[] fetched = {0};
    client.forEachSnapshotPage(opts.buildId(), page -> {
      builder.addSnapshotPage(page);
      fetched[0] += Json.list(page, "data").size();
      err.println("Fetched " + fetched[0] + (total == null ? "" : " of " + total) + " snapshots");
    });

    // A partial build has no complete baseline, so "removed from the baseline" is meaningless; skip it.
    Map<String, Object> removed = partial ? new LinkedHashMap<>() : client.getRemovedSnapshots(opts.buildId());
    Map<String, Object> failed = client.getFailedSnapshots(opts.buildId());
    ReportModel model = builder.build(removed, failed);

    boolean bundle = opts.zip() || opts.bundleImages();
    Map<String, Object> report =
        ReportWriter.prepare(model, Instant.now().toString(), Main.version(), bundle);

    List<String> failedImages = new ArrayList<>();
    Map<String, byte[]> imageBytes = new LinkedHashMap<>();
    Map<String, String> urlToLocal = new LinkedHashMap<>();
    if (bundle) {
      downloadImages(ReportWriter.imageUrls(report), fetcher, err, imageBytes, urlToLocal, failedImages);
      ReportWriter.rewriteImages(report, urlToLocal);
      // Images that failed keep their Percy URL, so the report still shows them when online.
      @SuppressWarnings("unchecked") Map<String, Object> meta = (Map<String, Object>) report.get("meta");
      meta.put("imagesBundled", failedImages.isEmpty());
    }

    String html = ReportWriter.html(report);
    String json = Json.write(report);

    Path target;
    ReportWriter.Sink sink;
    if (opts.zip()) {
      String name = opts.output().endsWith(".zip") ? opts.output() : opts.output() + ".zip";
      target = Path.of(name);
      sink = new ReportWriter.ZipSink(target);
    } else {
      target = Path.of(opts.output());
      sink = new ReportWriter.DirSink(target);
    }
    try (ReportWriter.Sink s = sink) {
      s.write("index.html", html.getBytes(StandardCharsets.UTF_8), true);
      s.write("report.json", json.getBytes(StandardCharsets.UTF_8), true);
      for (Map.Entry<String, byte[]> e : imageBytes.entrySet()) {
        s.write(e.getKey(), e.getValue(), false);
      }
    }

    ReportModel.Summary sum = model.summary;
    out.println("Report written: " + target.toAbsolutePath().normalize()
        + (opts.zip() ? "" : java.io.File.separator + "index.html"));
    out.println("  Build " + model.build.number() + ": " + sum.total() + " snapshots, " + sum.changed()
        + " changed, " + sum.newCount() + " new, " + sum.missing() + " missing, " + sum.unchanged() + " unchanged ("
        + sum.unreviewed() + " unreviewed, " + sum.approved() + " approved)");
    out.println("  Size: " + humanSize(sink.bytesWritten()) + (bundle ? " (" + imageBytes.size() + " images)" : ""));

    if (!failedImages.isEmpty()) {
      err.println("Warning: " + failedImages.size() + " image(s) could not be downloaded and still load from "
          + "Percy, so this report is not fully offline.");
      return IMAGES_INCOMPLETE;
    }
    return OK;
  }

  /**
   * Fails in seconds, not after minutes of downloading, if the report cannot be written. It also loads the writer
   * classes now: a JAR replaced while a long run is going would otherwise fail only at the very end.
   */
  private static void checkOutputIsWritable(Options opts) throws IOException {
    String name = opts.zip() && !opts.output().endsWith(".zip") ? opts.output() + ".zip" : opts.output();
    Path parent = Path.of(name).toAbsolutePath().getParent();
    try {
      Files.createDirectories(parent);
    } catch (IOException e) {
      throw new IOException("Cannot write the report to " + parent + ": " + e.getMessage());
    }
    if (!Files.isWritable(parent)) {
      throw new IOException("Cannot write the report to " + parent + ": the folder is not writable");
    }
    ReportWriter.DirSink.class.getName();
    ReportWriter.ZipSink.class.getName();
  }

  // ---------------------------------------------------------------- waiting

  private static Map<String, Object> waitForBuild(Options opts, PercyClient client, PrintStream err,
      PercyClient.Sleeper sleeper) throws IOException {
    long deadline = System.nanoTime() + opts.waitMinutes() * 60_000_000_000L;
    while (true) {
      Map<String, Object> build = client.getBuild(opts.buildId());
      String state = Json.str(build, "data", "attributes", "state");
      if ("finished".equals(state) || "failed".equals(state)) {
        return build;
      }
      if ("expired".equals(state)) {
        throw new IOException("Build " + opts.buildId() + " has expired, so its screenshots are no longer available.");
      }
      if (System.nanoTime() >= deadline) {
        throw new IOException("Build " + opts.buildId() + " is still " + state
            + ". Run again once it has finished, or raise --wait.");
      }
      err.println("Build is " + state + "; waiting...");
      try {
        sleeper.sleep(10_000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while waiting for the build");
      }
    }
  }

  // ---------------------------------------------------------------- images

  /** Images are fetched in groups of this many at once, with a short pause between groups. */
  private static final int DOWNLOAD_GROUP = 32;
  private static final long DOWNLOAD_GAP_MS = 500;

  private static void downloadImages(List<String> urls, ImageDownloader.Fetcher fetcher, PrintStream err,
      Map<String, byte[]> bytesByLocalName, Map<String, String> urlToLocal, List<String> failed) {
    // A build can have thousands of images and each request mostly waits on the network, so a group is fetched
    // at once. The pause between groups keeps the load on Percy's image servers steady and well below a rate limit.
    ExecutorService pool = Executors.newFixedThreadPool(DOWNLOAD_GROUP);
    try {
      int done = 0;
      for (int from = 0; from < urls.size(); from += DOWNLOAD_GROUP) {
        if (from > 0) {
          try {
            Thread.sleep(DOWNLOAD_GAP_MS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failed.addAll(urls.subList(from, urls.size()));
            return;
          }
        }
        List<String> batch = urls.subList(from, Math.min(urls.size(), from + DOWNLOAD_GROUP));
        List<Future<byte[]>> futures = new ArrayList<>();
        for (String url : batch) {
          futures.add(pool.submit(() -> fetcher.fetch(url)));
        }
        for (int i = 0; i < batch.size(); i++) {
          String url = batch.get(i);
          try {
            byte[] data = futures.get(i).get();
            String local = ImageDownloader.localName(url, data);
            bytesByLocalName.put(local, data);
            urlToLocal.put(url, local);
          } catch (ExecutionException e) {
            failed.add(url);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failed.add(url);
          }
        }
        int before = done;
        done += batch.size();
        if (done / 100 > before / 100 || done == urls.size()) {
          err.println("Downloaded " + done + " of " + urls.size() + " images");
        }
      }
    } finally {
      pool.shutdownNow();
    }
  }

  static String humanSize(long bytes) {
    if (bytes < 1024) {
      return bytes + " B";
    }
    double kb = bytes / 1024.0;
    if (kb < 1024) {
      return String.format("%.1f KB", kb);
    }
    double mb = kb / 1024.0;
    return mb < 1024 ? String.format("%.1f MB", mb) : String.format("%.2f GB", mb / 1024.0);
  }
}
