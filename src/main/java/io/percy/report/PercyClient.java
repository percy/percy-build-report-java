package io.percy.report;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Read-only client for the Percy REST API, built on {@code java.net.http}. */
final class PercyClient {
  static final String DEFAULT_BASE_URL = "https://percy.io/api/v1";
  static final String USER_AGENT = "percy-build-report-java/0.1.0";
  /** The API caps snapshot pages at 30. */
  static final int PAGE_LIMIT = 30;
  /** Snapshot pages requested at once. Kept small so a large build does not hammer the API. */
  static final int SNAPSHOT_PARALLELISM = 4;

  static final int MAX_ATTEMPTS = 5;
  private static final long MAX_BACKOFF_MS = 30_000;
  private static final long MAX_RETRY_AFTER_MS = 60_000;

  /** Lets tests skip real waiting. */
  interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  static final class ApiException extends RuntimeException {
    final int status;

    ApiException(int status, String message) {
      super(message);
      this.status = status;
    }
  }

  private final HttpClient http;
  private final String baseUrl;
  private final String token;
  private final Sleeper sleeper;

  PercyClient(String baseUrl, String token) {
    this(baseUrl, token, Thread::sleep);
  }

  PercyClient(String baseUrl, String token, Sleeper sleeper) {
    if (token == null || token.isBlank()) {
      throw new IllegalArgumentException("A Percy token is required");
    }
    this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    this.token = token.trim();
    this.sleeper = sleeper;
    this.http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
  }

  // ------------------------------------------------------------------ endpoints

  /** Build attributes, relationships and the {@code meta.build_item_counts} summary. */
  Map<String, Object> getBuild(String buildId) {
    return get("/builds/" + requireId(buildId) + "?include-metadata=1&include=approved-by,commit,base-build");
  }

  /**
   * Walks every page of a build's snapshots, in snapshot-id order. Each page response already carries the related
   * comparisons, screenshots, images and browsers in {@code included}, so no per-snapshot call is needed.
   * Pages are handed over one at a time, on the calling thread, so a large build is never held in memory at once.
   *
   * <p>The API returns the first 30 snapshots whose id is greater than {@code page[cursor]}, ordered by id, and caps
   * a page at 30. The cursor may be any number, so several pages can be requested at once from cursors spaced about
   * one page apart. A page from cursor {@code c} whose last id is {@code L} holds every snapshot with an id in
   * {@code (c, L]}. It is used only when {@code c} is at or below the highest id already handed over, so nothing can
   * be skipped; ids already handed over are dropped. If a page starts past that point there may be a gap, so the
   * later pages are discarded and the next round starts from the last id handed over.
   */
  void forEachSnapshotPage(String buildId, Consumer<Map<String, Object>> consumer) {
    forEachSnapshotPage(buildId, consumer, SNAPSHOT_PARALLELISM);
  }

  void forEachSnapshotPage(String buildId, Consumer<Map<String, Object>> consumer, int parallelism) {
    String id = requireId(buildId);
    Map<String, Object> first = fetchSnapshotPage(id, null);
    List<Object> data = Json.list(first, "data");
    if (data.isEmpty()) {
      return;
    }
    consumer.accept(first);
    if (data.size() < PAGE_LIMIT) {
      return;
    }
    long frontier;
    try {
      frontier = Long.parseLong(Json.str(data.get(data.size() - 1), "id"));
    } catch (NumberFormatException e) {
      // Ids that are not numbers cannot be spaced out; walk the pages one by one.
      forEachSnapshotPageSequentially(id, Json.str(data.get(data.size() - 1), "id"), consumer);
      return;
    }
    long step = Math.max(1, (long) (0.9 * (frontier - Long.parseLong(Json.str(data.get(0), "id")))));
    int width = Math.max(1, parallelism);
    ExecutorService pool = Executors.newFixedThreadPool(width);
    try {
      while (true) {
        long[] cursors = new long[width];
        List<Future<Map<String, Object>>> futures = new ArrayList<>();
        for (int i = 0; i < width; i++) {
          String cursor = Long.toString(frontier + i * step);
          cursors[i] = frontier + i * step;
          futures.add(pool.submit(() -> fetchSnapshotPage(id, cursor)));
        }
        boolean gap = false;
        long smallestSpan = Long.MAX_VALUE;
        for (int i = 0; i < width; i++) {
          Map<String, Object> page = await(futures.get(i));
          if (cursors[i] > frontier) {
            gap = true;
            for (int j = i + 1; j < width; j++) {
              futures.get(j).cancel(true);
            }
            break;
          }
          List<Object> items = Json.list(page, "data");
          List<Object> fresh = new ArrayList<>();
          for (Object item : items) {
            if (Long.parseLong(Json.str(item, "id")) > frontier) {
              fresh.add(item);
            }
          }
          if (!fresh.isEmpty()) {
            if (fresh.size() == items.size()) {
              consumer.accept(page);
            } else {
              Map<String, Object> trimmed = new LinkedHashMap<>(page);
              trimmed.put("data", fresh);
              consumer.accept(trimmed);
            }
          }
          if (items.size() < PAGE_LIMIT) {
            // Fewer than a full page above this cursor means there is nothing after it.
            for (int j = i + 1; j < width; j++) {
              futures.get(j).cancel(true);
            }
            return;
          }
          long last = Long.parseLong(Json.str(items.get(items.size() - 1), "id"));
          smallestSpan = Math.min(smallestSpan, last - Long.parseLong(Json.str(items.get(0), "id")));
          frontier = Math.max(frontier, last);
        }
        step = gap ? Math.max(1, step / 2) : Math.max(1, (long) (0.9 * smallestSpan));
      }
    } finally {
      pool.shutdownNow();
    }
  }

  private void forEachSnapshotPageSequentially(String id, String cursor, Consumer<Map<String, Object>> consumer) {
    while (true) {
      Map<String, Object> page = fetchSnapshotPage(id, cursor);
      List<Object> data = Json.list(page, "data");
      if (data.isEmpty()) {
        return;
      }
      consumer.accept(page);
      if (data.size() < PAGE_LIMIT) {
        return;
      }
      cursor = Json.str(data.get(data.size() - 1), "id");
      if (cursor == null) {
        throw new ApiException(0, "Percy returned a snapshot without an id; cannot continue paging.");
      }
    }
  }

  private Map<String, Object> fetchSnapshotPage(String id, String cursor) {
    return get("/builds/" + id + "/snapshots?page%5Blimit%5D=" + PAGE_LIMIT
        + (cursor == null ? "" : "&page%5Bcursor%5D=" + cursor));
  }

  private static Map<String, Object> await(Future<Map<String, Object>> future) {
    try {
      return future.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ApiException(0, "Interrupted while waiting for Percy");
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException re) {
        throw re;
      }
      throw new ApiException(0, "Could not fetch snapshots: " + e.getCause());
    }
  }

  /** Snapshots that were in the base build but are missing from this one. */
  Map<String, Object> getRemovedSnapshots(String buildId) {
    return get("/builds/" + requireId(buildId) + "/removed-snapshots");
  }

  Map<String, Object> getFailedSnapshots(String buildId) {
    return get("/builds/" + requireId(buildId) + "/failed-snapshots");
  }

  // ------------------------------------------------------------------ transport

  Map<String, Object> get(String path) {
    HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
        .timeout(Duration.ofSeconds(60))
        .header("Authorization", "Token token=" + token)
        .header("Accept", "application/json")
        .header("User-Agent", USER_AGENT)
        .GET()
        .build();

    for (int attempt = 1;; attempt++) {
      HttpResponse<String> response;
      try {
        response = http.send(request, HttpResponse.BodyHandlers.ofString());
      } catch (IOException e) {
        if (attempt >= MAX_ATTEMPTS) {
          throw new ApiException(0, "Could not reach Percy after " + attempt + " attempts ("
              + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
        }
        pause(attempt, null);
        continue;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new ApiException(0, "Interrupted while waiting for Percy");
      }

      int status = response.statusCode();
      if (status >= 200 && status < 300) {
        return parseObject(response.body());
      }
      if (isRetryable(status) && attempt < MAX_ATTEMPTS) {
        pause(attempt, response.headers().firstValue("Retry-After").orElse(null));
        continue;
      }
      throw toException(status, path, response.body());
    }
  }

  private static boolean isRetryable(int status) {
    return status == 429 || status == 502 || status == 503 || status == 504 || status == 500;
  }

  private void pause(int attempt, String retryAfter) {
    long delay = Math.min(1000L << (attempt - 1), MAX_BACKOFF_MS);
    if (retryAfter != null) {
      try {
        delay = Math.max(delay, Math.min(Long.parseLong(retryAfter.trim()) * 1000, MAX_RETRY_AFTER_MS));
      } catch (NumberFormatException ignored) {
        // Retry-After can also be an HTTP date; fall back to our own backoff.
      }
    }
    try {
      sleeper.sleep(delay);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ApiException(0, "Interrupted while waiting for Percy");
    }
  }

  private static Map<String, Object> parseObject(String body) {
    Object parsed;
    try {
      parsed = Json.parse(body);
    } catch (Json.JsonException e) {
      throw new ApiException(0, "Percy returned a response that is not valid JSON (" + e.getMessage() + ")");
    }
    Map<String, Object> map = Json.obj(parsed);
    if (map == null) {
      throw new ApiException(0, "Percy returned an unexpected response (expected a JSON object).");
    }
    return map;
  }

  private static ApiException toException(int status, String path, String body) {
    String detail = null;
    try {
      detail = Json.str(Json.parse(body), "errors", 0, "detail");
    } catch (RuntimeException ignored) {
      // body is not JSON; ignore
    }
    String message;
    switch (status) {
      case 401:
        message = "Percy rejected the token (401). Check that the token (--token or PERCY_TOKEN) is a valid project token.";
        break;
      case 403:
        message = "Percy refused access (403). Either this build is not in the token's project, or the token is "
            + "write-only. Use a read-only or full-access token for the build's project; write-only tokens cannot "
            + "read builds.";
        break;
      case 404:
        message = "Not found (404). Check the build ID, and that the token belongs to the build's project.";
        break;
      default:
        message = "Percy API error (HTTP " + status + ")";
    }
    return new ApiException(status, detail == null || status == 401 || status == 403 || status == 404
        ? message : message + ": " + detail);
  }

  static String requireId(String id) {
    if (id == null || !id.matches("[0-9]{1,18}")) {
      throw new IllegalArgumentException("Build ID must be numeric (got: " + id + ")");
    }
    return id;
  }
}
