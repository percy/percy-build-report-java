# percy-build-report-java

[![Maven Central](https://img.shields.io/maven-central/v/io.percy/percy-build-report-java)](https://central.sonatype.com/artifact/io.percy/percy-build-report-java)
![Test](https://github.com/percy/percy-build-report-java/workflows/Test/badge.svg)

Generates a standalone **HTML report** for a [Percy](https://percy.io) build: what changed, what is new, what is
missing, and what was approved. It calls the Percy API directly, so it needs **only Java 17+**. No Node.js, no
Percy CLI, no other downloads.

- One runnable JAR with **no runtime dependencies** (nothing to shade or scan beyond the JAR itself).
- Output is HTML plus a `report.json` with the same data for CI gates. There is no PDF.
- Run it after the build has been reviewed in Percy to capture the approvals as sign-off evidence.

## Quick start

Download the JAR once. It is published on Maven Central (replace `0.1.0` with the version you want):

```sh
curl -fL -o percy-build-report-java.jar \
  https://repo1.maven.org/maven2/io/percy/percy-build-report-java/0.1.0/percy-build-report-java-0.1.0.jar
java -jar percy-build-report-java.jar --version
```

Then run it with a token and a build ID:

```sh
java -jar percy-build-report-java.jar --token <read-only or full-access project token> --build-id <build-id>
java -jar percy-build-report-java.jar --token <token> --build-id <build-id> --zip     # one offline ZIP with the images
```

Find the build ID in the build's URL in Percy (`.../builds/<build-id>`).

The token can also come from the `PERCY_TOKEN` environment variable, and the build ID can be the first argument.
These are equivalent:

```sh
PERCY_TOKEN=<token> java -jar percy-build-report-java.jar <build-id>
```

In a pipeline, prefer `PERCY_TOKEN` from a secret variable: a token given with `--token` can be seen in the machine's
process list. `--token` wins over `PERCY_TOKEN` when both are set.

### Which token

Use the project's **read-only** token (Project settings > Token > Read-only), or the full-access token. A
**write-only** token, the one used to create builds, cannot read them and the command will say so.

## Options

| Option | What it does |
| --- | --- |
| `--token <token>` | The Percy project token (read-only or full-access). Default: the `PERCY_TOKEN` environment variable. |
| `--build-id <id>` | The build ID. Default: the first argument. |
| `--output <path>` | Where to write the report. Default `./percy-report`. With `--zip`, the ZIP is `<path>.zip`. |
| `--zip` | Downloads the screenshots and writes **one ZIP** with the HTML, the JSON and the images. Works fully offline. |
| `--self-contained` | Downloads the screenshots into `<path>/images` and writes a folder instead of a ZIP. `--bundle-images` is the older name and does the same. |
| `--wait <minutes>` | How long to wait for a build that is still processing. Default 10. `0` means do not wait. |
| `--version`, `--help` | |

Environment: `PERCY_TOKEN` (when `--token` is not given), `PERCY_API_URL` (optional, defaults to `https://percy.io/api/v1`).

**Images.** Without `--zip` or `--bundle-images` the report is a single HTML file whose screenshots load from
Percy's CDN, so opening it needs internet access and the images stop loading when the build is deleted or ages out.
For a self-contained, offline report (what you would attach to a change request), use `--zip`. Only the images the
report actually shows are downloaded; unchanged snapshots have none.

### Exit codes

| Code | Meaning |
| --- | --- |
| 0 | Report written. |
| 1 | Error (bad token, build not found, build still processing, network failure). |
| 2 | Bad usage (missing build ID or token, unknown option). |
| 3 | Report written, but some images could not be downloaded and still load from Percy. |

## In a pipeline

The pipeline needs Java 17+ and the JAR (see [Quick start](#quick-start)). Run the report after the Percy build has
finished.

Azure DevOps:

```yaml
- task: JavaToolInstaller@0
  inputs:
    versionSpec: '17'
    jdkArchitectureOption: x64
    jdkSourceOption: PreInstalled
- script: |
    curl -fL -o percy-build-report-java.jar https://repo1.maven.org/maven2/io/percy/percy-build-report-java/0.1.0/percy-build-report-java-0.1.0.jar
    java -jar percy-build-report-java.jar $(PERCY_BUILD_ID) --zip --output $(Build.ArtifactStagingDirectory)/percy-report
  displayName: Percy build report
  env:
    PERCY_TOKEN: $(PERCY_READ_TOKEN)   # a secret variable
- publish: $(Build.ArtifactStagingDirectory)/percy-report.zip
  artifact: percy-build-report
```

GitHub Actions:

```yaml
- uses: actions/setup-java@v4
  with:
    distribution: temurin
    java-version: 17
- run: |
    curl -fL -o percy-build-report-java.jar https://repo1.maven.org/maven2/io/percy/percy-build-report-java/0.1.0/percy-build-report-java-0.1.0.jar
    java -jar percy-build-report-java.jar "$BUILD_ID" --zip --output percy-report
  env:
    PERCY_TOKEN: ${{ secrets.PERCY_READ_TOKEN }}
    BUILD_ID: ${{ steps.percy.outputs.build-id }}
- uses: actions/upload-artifact@v4
  with:
    name: percy-build-report
    path: percy-report.zip
```

`PERCY_BUILD_ID` and `steps.percy.outputs.build-id` stand for wherever your pipeline keeps the ID of the Percy build it
just ran (the build ID is in the build's URL in Percy).

## What the report shows

The layout follows the new Percy dashboard's build page: a snapshot list on the left and the selected snapshot or the
build summary on the right.

- **Summary:** a banner from Percy's review state (to review, partly reviewed, changes requested, rejected, approved), build
  details, and cards for Changed, New, Missing and Unchanged that open their group.
- **Snapshot list:** search, a browser filter, a "Potential bugs" filter, and review filters once part of the build is
  reviewed. It only draws the rows on screen, so thousands of snapshots stay fast.
- **Snapshot view:** a tab per browser and width, baseline and current side by side (or one at a time), a diff overlay,
  and Percy's Visual Review Agent descriptions of each change.
- **Percy on Automate and App Percy builds:** the viewer shows devices instead of browsers and widths: a device filter
  grouped by OS, a searchable device switcher in the snapshot view, and a per-device table in the Missing view.
- **Missing:** snapshots that were in the baseline but not in this build, and snapshots captured in some browsers or
  widths but not others. "View in Percy" on a snapshot missing from the build opens the dashboard's
  Missing view of this build; a screenshot missing on one device of a Percy on Automate build has no link.
- **Links** go to the new Percy dashboard. Each snapshot is counted once, so `changed`, `new`, `unchanged` and
  `missing` never overlap. `unreviewed`, `approved`, `changesRequested` and `rejected` cover both changed and new
  snapshots, because Percy reviews both. The dashboard header counts groups of similar diffs, so its numbers can be
  lower on builds with repeated changes. In `report.json`, `potentialBugs` counts snapshots (one per snapshot, even
  when several browsers flag it) and `aiChanges` counts every difference the Visual Review Agent described.
- Keyboard: `↑ ↓` list, `d` diff overlay, `← →` baseline/current, `[ ]` browser/width, `/` search, `f` hide list, `?` help.

The report does not approve or reject anything; it links to Percy for that.
