package io.percy.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PercyClientTest {
  private HttpServer server;
  private String baseUrl;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final List<String> authHeaders = new CopyOnWriteArrayList<>();
  private final List<Long> sleeps = new ArrayList<>();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1";
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private PercyClient client() {
    return new PercyClient(baseUrl, "test-token", sleeps::add);
  }

  private void serve(String path, int status, String body, String... headers) {
    server.createContext(path, exchange -> {
      requests.add(exchange.getRequestURI().toString());
      authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      for (int i = 0; i + 1 < headers.length; i += 2) {
        exchange.getResponseHeaders().add(headers[i], headers[i + 1]);
      }
      exchange.sendResponseHeaders(status, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();
  }

  private static String fixture(String name) throws IOException {
    try (InputStream in = PercyClientTest.class.getResourceAsStream("/fixtures/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void getBuildSendsTokenAndParsesRealResponse() throws Exception {
    serve("/api/v1/builds/55865707", 200, fixture("build.json"));
    Map<String, Object> build = client().getBuild("55865707");

    assertEquals("Token token=test-token", authHeaders.get(0));
    assertTrue(requests.get(0).contains("include-metadata=1"));
    assertEquals("finished", Json.str(build, "data", "attributes", "state"));
    assertEquals("unreviewed", Json.str(build, "data", "attributes", "review-state"));
    assertEquals("5", Json.str(build, "data", "attributes", "total-snapshots"));
    assertEquals("3", Json.str(build, "meta", "build_item_counts", "unchanged"));
  }

  @Test
  void realSnapshotPageCarriesComparisonsAndImages() throws Exception {
    serve("/api/v1/builds/55865707/snapshots", 200, fixture("snapshots-page.json"));
    List<Map<String, Object>> pages = new ArrayList<>();
    client().forEachSnapshotPage("55865707", pages::add);

    assertEquals(1, pages.size(), "5 snapshots is a short page, so there must be no second request");
    assertEquals(5, Json.list(pages.get(0), "data").size());
    long comparisons = Json.list(pages.get(0), "included").stream()
        .filter(o -> "comparisons".equals(Json.str(o, "type"))).count();
    assertEquals(40, comparisons);
  }

  /** Serves snapshots like Percy does: the first 30 ids above page[cursor], in id order. */
  private void serveIds(String buildId, List<Long> ids) {
    server.createContext("/api/v1/builds/" + buildId + "/snapshots", exchange -> {
      String q = exchange.getRequestURI().getRawQuery();
      requests.add(q);
      long cursor = 0;
      int at = q.indexOf("page%5Bcursor%5D=");
      if (at >= 0) {
        cursor = Long.parseLong(q.substring(at + "page%5Bcursor%5D=".length()));
      }
      StringBuilder body = new StringBuilder("{\"data\":[");
      int count = 0;
      for (long id : ids) {
        if (id > cursor && count < 30) {
          body.append(count++ == 0 ? "" : ",").append("{\"type\":\"snapshots\",\"id\":\"").append(id).append("\"}");
        }
      }
      body.append("],\"included\":[]}");
      byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
  }

  private List<Long> collect(String buildId, int parallelism) {
    List<Long> seen = new ArrayList<>();
    client().forEachSnapshotPage(buildId, page -> {
      for (Object o : Json.list(page, "data")) {
        seen.add(Long.parseLong(Json.str(o, "id")));
      }
    }, parallelism);
    return seen;
  }

  @Test
  void pagesUsingLastIdAsCursorAndStopsOnShortPage() {
    List<Long> ids = new ArrayList<>();
    for (long i = 0; i < 34; i++) {
      ids.add(100 + i);
    }
    serveIds("7", ids);
    server.start();

    assertEquals(ids, collect("7", 1));
    assertEquals("page%5Blimit%5D=30", requests.get(0));
    assertEquals("page%5Blimit%5D=30&page%5Bcursor%5D=129", requests.get(1));
  }

  @Test
  void parallelPagingReturnsEverySnapshotOnceInOrderWhateverTheIdSpacing() {
    // Dense, then a long hole, then sparse, then dense again: the spacing guess is wrong at every change.
    List<Long> ids = new ArrayList<>();
    long id = 1000;
    java.util.Random random = new java.util.Random(42);
    for (int i = 0; i < 1500; i++) {
      id += i < 400 ? 1 : i < 700 ? 1 + random.nextInt(200) : i < 705 ? 50_000 : i < 1200 ? 1 + random.nextInt(7) : 3;
      ids.add(id);
    }
    serveIds("9", ids);
    server.start();

    for (int parallelism : new int[] {1, 2, 4, 8, 16}) {
      requests.clear();
      assertEquals(ids, collect("9", parallelism), "parallelism " + parallelism);
    }
  }

  @Test
  void parallelPagingHandlesBuildsEndingExactlyOnAPageBoundary() {
    int[] totals = {30, 31, 60, 61, 90, 120, 121};
    List<List<Long>> all = new ArrayList<>();
    for (int total : totals) {
      List<Long> ids = new ArrayList<>();
      for (long i = 0; i < total; i++) {
        ids.add(500 + i * 3);
      }
      all.add(ids);
      serveIds("1" + total, ids);
    }
    server.start();
    for (int i = 0; i < totals.length; i++) {
      assertEquals(all.get(i), collect("1" + totals[i], 4), "total " + totals[i]);
    }
  }

  @Test
  void emptyBuildNeverCallsTheConsumer() {
    serve("/api/v1/builds/8/snapshots", 200, "{\"data\":[],\"included\":[]}");
    AtomicInteger calls = new AtomicInteger();
    client().forEachSnapshotPage("8", p -> calls.incrementAndGet());
    assertEquals(0, calls.get());
  }

  @Test
  void removedSnapshotsAreParsed() throws Exception {
    serve("/api/v1/builds/55865707/removed-snapshots", 200, fixture("removed-snapshots.json"));
    Map<String, Object> removed = client().getRemovedSnapshots("55865707");
    assertEquals(2, Json.list(removed, "data").size());
    assertEquals("/contact.html", Json.str(removed, "data", 0, "attributes", "name"));
  }

  @Test
  void retriesRateLimitThenSucceeds() {
    AtomicInteger calls = new AtomicInteger();
    server.createContext("/api/v1/builds/9", exchange -> {
      int n = calls.incrementAndGet();
      byte[] bytes = (n < 3 ? "{}" : "{\"data\":{}}").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(n < 3 ? 429 : 200, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();

    client().getBuild("9");

    assertEquals(3, calls.get());
    assertEquals(List.of(1000L, 2000L), sleeps, "waits grow: 1s then 2s");
  }

  @Test
  void honoursRetryAfterOn503() {
    AtomicInteger calls = new AtomicInteger();
    server.createContext("/api/v1/builds/10", exchange -> {
      int n = calls.incrementAndGet();
      byte[] bytes = "{\"data\":{}}".getBytes(StandardCharsets.UTF_8);
      if (n == 1) {
        exchange.getResponseHeaders().add("Retry-After", "60");
      }
      exchange.sendResponseHeaders(n == 1 ? 503 : 200, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    });
    server.start();

    client().getBuild("10");

    assertEquals(List.of(60_000L), sleeps);
  }

  @Test
  void givesUpAfterMaxAttempts() {
    serve("/api/v1/builds/11", 503, "{}");
    PercyClient.ApiException e = assertThrows(PercyClient.ApiException.class, () -> client().getBuild("11"));
    assertEquals(503, e.status);
    assertEquals(PercyClient.MAX_ATTEMPTS, requests.size());
    assertEquals(PercyClient.MAX_ATTEMPTS - 1, sleeps.size());
  }

  @Test
  void forbiddenExplainsTokenTypeAndDoesNotRetry() {
    serve("/api/v1/builds/12", 403, "{\"errors\":[{\"status\":\"forbidden\"}]}");
    PercyClient.ApiException e = assertThrows(PercyClient.ApiException.class, () -> client().getBuild("12"));
    assertEquals(403, e.status);
    assertTrue(e.getMessage().contains("write-only"));
    assertEquals(1, requests.size());
    assertFalse(e.getMessage().contains("test-token"), "the token must never appear in messages");
  }

  @Test
  void notFoundIsClear() {
    serve("/api/v1/builds/13", 404, "{\"errors\":[{\"status\":\"not_found\"}]}");
    PercyClient.ApiException e = assertThrows(PercyClient.ApiException.class, () -> client().getBuild("13"));
    assertEquals(404, e.status);
    assertTrue(e.getMessage().contains("build ID"));
  }

  @Test
  void rejectsBadInput() {
    assertThrows(IllegalArgumentException.class, () -> new PercyClient(baseUrl, " "));
    assertThrows(IllegalArgumentException.class, () -> client().getBuild("../etc"));
    assertThrows(IllegalArgumentException.class, () -> client().getBuild("12a"));
  }

  @Test
  void invalidJsonBecomesApiException() {
    serve("/api/v1/builds/14", 200, "<html>not json</html>");
    assertThrows(PercyClient.ApiException.class, () -> client().getBuild("14"));
  }
}
