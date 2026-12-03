package io.percy.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportCommandTest {
  private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};

  private HttpServer server;
  private boolean serverStarted;
  private final Map<String, String> env = new HashMap<>();
  private final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
  private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
  private final List<String> fetched = new CopyOnWriteArrayList<>();
  private final List<Long> sleeps = new ArrayList<>();
  private final AtomicInteger buildCalls = new AtomicInteger();
  @TempDir Path tmp;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    env.put("PERCY_TOKEN", "secret-test-token");
    env.put("PERCY_API_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1");
    serve("/api/v1/builds/55865707/snapshots", 200, fixture("snapshots-page.json"));
    serve("/api/v1/builds/55865707/removed-snapshots", 200, fixture("removed-snapshots.json"));
    serve("/api/v1/builds/55865707/failed-snapshots", 200, "{\"data\":[],\"included\":[]}");
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private void serve(String path, int status, String body) {
    server.createContext(path, ex -> {
      byte[] b = body.getBytes(StandardCharsets.UTF_8);
      ex.sendResponseHeaders(status, b.length);
      ex.getResponseBody().write(b);
      ex.close();
    });
  }

  private void serveBuild(int status) throws IOException {
    serve("/api/v1/builds/55865707", status, fixture("build.json"));
  }

  private static String fixture(String name) throws IOException {
    try (InputStream in = ReportCommandTest.class.getResourceAsStream("/fixtures/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private int run(ImageDownloader.Fetcher fetcher, String... args) {
    if (!serverStarted) {
      serverStarted = true;
      server.start();
    }
    return ReportCommand.run(args, env, new PrintStream(outBytes), new PrintStream(errBytes), sleeps::add, fetcher);
  }

  private int run(String... args) {
    return run(url -> {
      fetched.add(url);
      return PNG;
    }, args);
  }

  private String out() {
    return outBytes.toString(StandardCharsets.UTF_8);
  }

  private String err() {
    return errBytes.toString(StandardCharsets.UTF_8);
  }

  @Test
  void defaultIsAFolderWithHtmlAndJsonAndNoImageDownloads() throws Exception {
    serveBuild(200);
    Path dir = tmp.resolve("report");
    assertEquals(0, run("55865707", "--output", dir.toString()));

    String html = Files.readString(dir.resolve("index.html"));
    assertTrue(Files.exists(dir.resolve("report.json")));
    assertFalse(html.contains("__REPORT_DATA__"));
    assertFalse(html.contains("__TITLE__"));
    assertTrue(html.contains("Percy build report - build 85"));
    assertTrue(html.contains("https://images.percy.io/"), "images link to Percy by default");
    assertTrue(html.contains("https://dashboard.percy.io/web/projects/karthick-8333b3b7/builds/55865707?org=test"));
    assertTrue(fetched.isEmpty(), "nothing is downloaded without --zip or --bundle-images");
    assertFalse(Files.exists(dir.resolve("images")));
    assertTrue(out().contains("5 snapshots"));
  }

  @Test
  void zipHoldsHtmlJsonAndOnlyTheImagesTheReportShows() throws Exception {
    serveBuild(200);
    Path zip = tmp.resolve("out.zip");
    assertEquals(0, run("55865707", "--zip", "--output", tmp.resolve("out").toString()));

    List<String> names = new ArrayList<>();
    String html;
    try (ZipFile z = new ZipFile(zip.toFile())) {
      z.stream().map(ZipEntry::getName).forEach(names::add);
      html = new String(z.getInputStream(z.getEntry("index.html")).readAllBytes(), StandardCharsets.UTF_8);
    }
    assertTrue(names.contains("index.html"));
    assertTrue(names.contains("report.json"));
    long images = names.stream().filter(n -> n.startsWith("images/") && n.endsWith(".png")).count();
    assertTrue(images > 0);
    assertEquals(images, fetched.stream().distinct().count(), "one file per distinct image");
    assertFalse(html.contains("https://images.percy.io/"), "all image links point into the ZIP");
    assertTrue(html.contains("images/"));
    assertTrue(html.contains("\"imagesBundled\":true"));
    assertFalse(Files.exists(tmp.resolve("out")), "--zip writes the ZIP only, not a folder");
  }

  @Test
  void unchangedSnapshotsNeverCostAnImageDownload() throws Exception {
    serveBuild(200);
    run("55865707", "--zip", "--output", tmp.resolve("o").toString());

    // The fixture has 3 unchanged and 1 new snapshot (8 head images) and 1 changed snapshot (8 comparisons x 3).
    Map<String, Object> page = Json.obj(Json.parse(fixture("snapshots-page.json")));
    long totalImagesInPage = Json.list(page, "included").stream()
        .filter(o -> "images".equals(Json.str(o, "type"))).count();
    assertTrue(fetched.stream().distinct().count() < totalImagesInPage,
        "fetched " + fetched.stream().distinct().count() + " of " + totalImagesInPage + " images in the page");
  }

  @Test
  void bundleImagesWritesAnImagesFolderWithoutZip() throws Exception {
    serveBuild(200);
    Path dir = tmp.resolve("folder");
    assertEquals(0, run("55865707", "--bundle-images", "--output", dir.toString()));
    try (var files = Files.list(dir.resolve("images"))) {
      assertTrue(files.findAny().isPresent());
    }
    assertFalse(Files.exists(tmp.resolve("folder.zip")));
  }

  @Test
  void failedImageDownloadStillWritesTheReportAndSaysSo() throws Exception {
    serveBuild(200);
    AtomicInteger n = new AtomicInteger();
    int code = run(url -> {
      if (n.incrementAndGet() == 1) {
        throw new IOException("boom");
      }
      return PNG;
    }, "55865707", "--zip", "--output", tmp.resolve("x").toString());

    assertEquals(ReportCommand.IMAGES_INCOMPLETE, code);
    assertTrue(Files.exists(tmp.resolve("x.zip")));
    assertTrue(err().contains("could not be downloaded"));
  }

  @Test
  void waitsForAProcessingBuild() throws Exception {
    String finished = fixture("build.json");
    String processing = finished.replace("\"state\": \"finished\"", "\"state\": \"processing\"")
        .replace("\"state\":\"finished\"", "\"state\":\"processing\"");
    server.createContext("/api/v1/builds/55865707", ex -> {
      byte[] b = (buildCalls.incrementAndGet() < 3 ? processing : finished).getBytes(StandardCharsets.UTF_8);
      ex.sendResponseHeaders(200, b.length);
      ex.getResponseBody().write(b);
      ex.close();
    });
    assertEquals(0, run("55865707", "--output", tmp.resolve("w").toString()));
    assertEquals(3, buildCalls.get());
    assertEquals(List.of(10_000L, 10_000L), sleeps);
  }

  @Test
  void stillProcessingAfterTheWaitIsAnError() throws Exception {
    String processing = fixture("build.json").replace("\"state\": \"finished\"", "\"state\": \"processing\"")
        .replace("\"state\":\"finished\"", "\"state\":\"processing\"");
    serve("/api/v1/builds/55865707", 200, processing);
    assertEquals(ReportCommand.ERROR, run("55865707", "--wait", "0", "--output", tmp.resolve("p").toString()));
    assertTrue(err().contains("still processing"));
    assertFalse(Files.exists(tmp.resolve("p")));
  }

  @Test
  void tokenAndBuildIdCanBeGivenAsOptionsWithoutTheEnvironment() throws Exception {
    serveBuild(200);
    env.remove("PERCY_TOKEN");
    Path dir = tmp.resolve("opts");
    assertEquals(0, run("--token", "secret-test-token", "--build-id", "55865707", "--output", dir.toString()));
    assertTrue(Files.exists(dir.resolve("index.html")));
    assertFalse(out().contains("secret-test-token"), "the token is never printed");
  }

  @Test
  void anOutputLocationThatCannotBeWrittenFailsBeforeAnyWork() throws Exception {
    serveBuild(200);
    Path aFile = Files.writeString(tmp.resolve("not-a-folder"), "x");
    // the parent of the output is a file, so no report can ever be written there
    assertEquals(ReportCommand.ERROR, run("55865707", "--zip", "--output", aFile.resolve("sub").resolve("r").toString()));
    assertTrue(err().contains("Cannot write the report"), err());
    assertFalse(err().contains("Fetched"), "it stops before fetching snapshots");
  }

  @Test
  void missingTokenIsAUsageError() {
    env.remove("PERCY_TOKEN");
    assertEquals(ReportCommand.USAGE, run("55865707"));
    assertTrue(err().contains("--token") && err().contains("PERCY_TOKEN"));
  }

  @Test
  void apiErrorsAreReportedWithoutLeakingTheToken() {
    serve("/api/v1/builds/55865707", 403, "{\"errors\":[{\"status\":\"forbidden\"}]}");
    assertEquals(ReportCommand.ERROR, run("55865707", "--output", tmp.resolve("e").toString()));
    assertTrue(err().contains("403"));
    assertFalse(err().contains("secret-test-token"));
    assertFalse(out().contains("secret-test-token"));
  }

  @Test
  void helpAndBadUsage() {
    assertEquals(0, run("--help"));
    assertTrue(out().contains("--zip"));
    assertEquals(ReportCommand.USAGE, run("--nope"));
  }

  @Test
  void dataInTheReportCannotBreakOutOfItsScriptTag() throws Exception {
    serveBuild(200);
    ReportBuilder b = new ReportBuilder(Json.obj(Json.parse(fixture("build.json"))));
    Map<String, Object> page = Json.obj(Json.parse(fixture("snapshots-page.json")));
    ((Map<String, Object>) Json.obj(page, "data", 0, "attributes")).put("name", "</script><img src=x onerror=alert(1)>");
    b.addSnapshotPage(page);
    ReportModel model = b.build(Json.obj(Json.parse("{\"data\":[]}")), Json.obj(Json.parse("{\"data\":[]}")));

    String html = ReportWriter.html(ReportWriter.prepare(model, "now", "test", false));
    String template;
    try (InputStream in = ReportWriter.class.getResourceAsStream("/viewer.html")) {
      template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
    assertEquals(count(template, "</script>"), count(html, "</script>"));
    assertFalse(html.contains("<img src=x"));
  }

  private static int count(String s, String needle) {
    int n = 0;
    for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
      n++;
    }
    return n;
  }
}
