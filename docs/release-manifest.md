# Release manifest

Every release this repository publishes carries a machine-readable description
of itself: a `manifest.json` asset attached to the same GitHub Release as the
server JAR. It is the single source of truth for anything that consumes a
Veltis release — the website, scripts, or server owners verifying a download —
so no consumer has to infer facts from asset names or release titles.

- **Schema version:** `1`
- **Asset name:** `manifest.json`
- **Where:** on every GitHub Release, next to the JAR and the native archives
- **Stable endpoint:**
  `https://github.com/VeltisMC/Veltis/releases/latest/download/manifest.json`

## Stable endpoint semantics

`releases/latest` resolves to the newest release GitHub does **not** consider a
prerelease. This workflow only publishes the canonical `release` channel without
`--prerelease`; every other channel (`pre-alpha`, `alpha`, `beta`) is published
as a prerelease. Consequently:

- The stable endpoint only ever serves a `release`-channel manifest.
- Nightly/pre-release builds can never appear behind it.
- The endpoint returns `404` until the first `release`-channel build exists.
  Consumers must treat that as "no stable release yet", not as an error.

The `publish` job verifies this contract on every run: for a `release`-channel
build it retries until the endpoint serves that release's manifest, and for any
other channel it fails the run if the endpoint serves anything that is not a
stable manifest.

## Schema reference (`schema_version: 1`)

```jsonc
{
  "schema_version": 1,
  "project": "Veltis",
  "release": {
    "version": "1.0.0-SNAPSHOT",      // Gradle project version
    "channel": "pre-alpha",            // pre-alpha | alpha | beta | release
    "tag": "veltis-pre-alpha-26.4.1-70bcb7d",
    "name": "Veltis 26.4.1 pre-alpha 70bcb7d.jar",  // release title
    "published_at": "2026-12-18T20:15:00Z",          // ISO-8601 UTC, from the release API
    "prerelease": true,               // true for every channel except release
    "commit": {
      "sha": "70bcb7d86a1f3930dec492127f2eb81924ff2f94",
      "short_sha": "70bcb7d"          // always the first 7 chars of sha
    }
  },
  "minecraft": { "version": "26.4.1" },
  "runtime": {
    "java": {
      "minimum_version": 25,          // class-file release the build targets
      "maximum_version": null,        // always null: no upper bound is verified
      "recommended_version": 26,      // toolchain the build and tests run on
      "vendor": "Any compatible Java implementation"
    }
  },
  "build": {
    "gradle_version": "9.5.1",
    "build_jdk": "26.0.1+8",          // JDK that executed the build (not a runtime requirement)
    "platform": "universal",
    "build_number": "42",             // GitHub Actions run number
    "workflow_run_id": 1234567890,
    "workflow_run_attempt": 1
  },
  "artifacts": [
    {
      "name": "Veltis Server",
      "filename": "Veltis.26.4.1.pre-alpha.70bcb7d.jar",
      "type": "server",               // server | native-runtime | metadata
      "platform": "universal",        // os for native archives
      "architecture": "any",          // cpu for native archives
      "url": "https://github.com/VeltisMC/Veltis/releases/download/<tag>/<filename>",
      "size": 858293,                 // bytes, as reported by the release API
      "sha256": "…"                   // hex, computed from the final artifact bytes
    }
  ],
  "source": {
    "repository": "https://github.com/VeltisMC/Veltis",
    "release_url": "https://github.com/VeltisMC/Veltis/releases/tag/<tag>"
  }
}
```

### Field rules enforced before publication

- `schema_version` must be exactly `1`; consumers must reject other versions
  rather than guessing.
- `release.tag` must be `veltis-<channel>-<minecraft>-<sha7>`; `short_sha` must
  be the prefix of `sha`; `prerelease` must agree with `channel`.
- `published_at` is ISO-8601 UTC and comes from the GitHub release itself.
- Every `artifacts[].url` must be HTTPS and must equal
  `https://github.com/OWNER/REPO/releases/download/<tag>/<filename>` — no other
  host or path shape is accepted.
- `size` must equal what the release API reports for that asset, and `sha256`
  is computed from the final bytes of the file that gets uploaded.
- Artifact filenames must be unique and exactly one artifact must be
  `type: "server"`; a `release`-channel manifest must have `prerelease: false`.

### Java version fields

Three different things, kept apart on purpose:

| Field | Meaning |
| --- | --- |
| `runtime.java.minimum_version` | The class-file release every module and patched Minecraft class is written as. The floor the packaged server loads on (25 for Minecraft 26.4.x, enforced by `JavaVersionGuard`). |
| `runtime.java.recommended_version` | The toolchain the project compiles and runs its test suite with — the newest runtime the build is actually verified against. |
| `runtime.java.maximum_version` | Always `null`. No upper bound has been verified, so none is claimed. |
| `build.build_jdk` | The JDK that executed the build. Build fact only; never a runtime requirement. |

Consumers should display `minimum_version` as the requirement ("Java 25+") and
may mention `recommended_version` as the tested version. They must not invent a
maximum.

## How it is produced

`.github/scripts/generate-release-manifest.sh` has two subcommands:

- `generate` — writes the manifest from `build-metadata.json`
  (`./gradlew buildVeltisMC`), hashes the local artifact bytes, and, once the
  release exists, takes every URL, size and the publication time from the
  release's own REST API document, failing if it disagrees with local facts.
  Before the release exists it predicts GitHub's documented
  `/releases/download/<tag>/<asset>` URL shape; the post-upload generation
  replaces predictions with published truth.
- `validate` — fails (exit 1) unless every schema rule above holds. It writes
  nothing.

Pipeline order in `.github/workflows/gradle.yml`:

1. **build** — runs `generateBuildMetadata`, verifies the metadata against the
   distribution, and runs `.github/scripts/release-manifest-selftest.sh`
   (38 assertions, no network, no publishing) on every push and pull request.
2. **publish** — creates the release, uploads the JAR, then generates the
   manifest against the live release API, validates it, uploads it with
   `--clobber`, verifies the asset is really on the release, checks the stable
   endpoint contract, and hands the manifest to the native job as an Actions
   artifact (so the JAR's SHA-256 does not have to be recomputed).
3. **native-release** — after the platform archives and `native-manifest.json`
   are on the release, re-generates the full manifest (server facts carried
   forward, native facts from the verified native manifest, URLs/sizes from the
   release API), validates it, and replaces `manifest.json` with `--clobber`.
   The final asset check now also requires `manifest.json` to be present.

The script reads files and flags only — no token, no environment variable
beyond `GITHUB_RUN_*` defaults — so a manifest can never carry a secret.

## Backward compatibility

Releases created before this system existed have no `manifest.json`. Consumers
must keep working there: fall back to the release's own assets and metadata,
and never fabricate fields a manifest would have carried (checksums, Java
requirements) that the release does not actually provide.

## Testing

```bash
./gradlew buildVeltisMC                 # produces build/metadata + the JAR
.github/scripts/release-manifest-selftest.sh
```

The self-test runs the generator in pre-release form, post-upload form and with
native archives, then proves that malformed manifests (wrong schema version,
missing blocks, non-HTTPS or foreign URLs, bad checksums, negative sizes,
duplicate filenames, unknown channels, mismatched repository, …) and malformed
inputs (bad metadata, missing JAR, size/tag disagreements with the release API)
are all rejected. CI runs it on every push and pull request; it publishes
nothing.
