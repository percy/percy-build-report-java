package io.percy.report;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Downloads screenshots. Images are public on Percy's CDN, so this client deliberately has no access to the
 * Percy token: it can never send it to another host.
 */
final class ImageDownloader {
  /** Lets tests supply images without a network. */
  interface Fetcher {
    byte[] fetch(String url) throws IOException;
  }

  private static final int ATTEMPTS = 3;

  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(10))
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build();

  byte[] fetch(String url) throws IOException {
    URI uri = URI.create(url);
    if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) {
      throw new IOException("Refusing to download non-HTTP image URL");
    }
    HttpRequest request = HttpRequest.newBuilder(uri)
        .timeout(Duration.ofSeconds(60))
        .header("User-Agent", PercyClient.USER_AGENT)
        .GET()
        .build();
    IOException last = null;
    for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
      try {
        HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() == 200) {
          return response.body();
        }
        last = new IOException("HTTP " + response.statusCode());
        if (response.statusCode() < 500 && response.statusCode() != 429) {
          break;
        }
      } catch (IOException e) {
        last = e;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IOException("Interrupted while downloading an image");
      }
      if (attempt < ATTEMPTS) {
        try {
          Thread.sleep(500L * attempt);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("Interrupted while downloading an image");
        }
      }
    }
    throw last == null ? new IOException("download failed") : last;
  }

  /** File name for a downloaded image: Percy serves them by content hash with no extension. */
  static String localName(String url, byte[] data) {
    String path = URI.create(url).getPath();
    String last = path == null ? "" : path.substring(path.lastIndexOf('/') + 1);
    String base = last.replaceAll("[^A-Za-z0-9._-]", "");
    if (base.isEmpty()) {
      base = Integer.toHexString(url.hashCode());
    }
    return "images/" + base + extension(data);
  }

  private static String extension(byte[] d) {
    if (d.length > 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') {
      return ".png";
    }
    if (d.length > 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8) {
      return ".jpg";
    }
    if (d.length > 3 && d[0] == 'G' && d[1] == 'I' && d[2] == 'F') {
      return ".gif";
    }
    if (d.length > 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F' && d[8] == 'W' && d[9] == 'E'
        && d[10] == 'B' && d[11] == 'P') {
      return ".webp";
    }
    return "";
  }
}
