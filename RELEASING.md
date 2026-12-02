# Releasing

A release is a **published GitHub Release**. Publishing it runs `.github/workflows/release.yml`, which does two things:

1. **`attach-jar`** builds and tests the project and attaches `percy-build-report-java-<version>.jar` to the release,
   so the JAR can be downloaded straight from GitHub.
2. **`publish`** signs and publishes to Maven Central (`io.percy:percy-build-report-java`).

Both jobs first check that the release tag equals the pom version (`v0.1.0` for `0.1.0`) and fail otherwise.

## Steps

1. Set the version in `pom.xml` (drop `-SNAPSHOT`), commit with the message `:bookmark: v<version>`.
2. On GitHub: Releases > Draft a new release, tag `v<version>`, publish.
3. Check the Actions run. Then bump `pom.xml` to the next `-SNAPSHOT`.

## Repository secrets (Settings > Secrets and variables > Actions)

| Secret | What |
| --- | --- |
| `OSSRH_USERNAME` | Maven Central (Sonatype) publishing user token name |
| `OSSRH_TOKEN` | the matching token |
| `MAVEN_GPG_PRIVATE_KEY` | ASCII-armored private key: `gpg --export-secret-keys -a <key-id>` |
| `MAVEN_GPG_PASSPHRASE` | the key's passphrase |

These are the same secrets and the same pipeline shape as `percy-selenium-java`; if the repository is created inside
the same organization they may already be available as organization secrets.

## Notes

- **Maven Central needs a public repository** (the pom's SCM and license links must resolve). While the repo is
  private, only the `attach-jar` job is useful; the `publish` job will fail without the secrets, which is harmless.
- Source, Javadoc and GPG signing live in the `release` profile (`mvn deploy -Prelease`), so normal builds and CI do
  not need a GPG key.
- Maven is pinned to 3.9.16 in the publish job: the runner's default (3.10.0) produces a bundle Central rejects.
- The JAR has no dependencies, so there is nothing to shade. If a dependency is ever added, shade it into the JAR
  (customers run it with `java -jar`).
