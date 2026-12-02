package io.percy.report;

/** Entry point for {@code java -jar percy-build-report-java.jar}. */
public final class Main {
  private Main() {}

  public static void main(String[] args) {
    ImageDownloader downloader = new ImageDownloader();
    System.exit(ReportCommand.run(args, System.getenv(), System.out, System.err, Thread::sleep, downloader::fetch));
  }

  /** The version from the JAR manifest, or "dev" when running from classes. */
  static String version() {
    String v = Main.class.getPackage() == null ? null : Main.class.getPackage().getImplementationVersion();
    return v == null ? "dev" : v;
  }
}
