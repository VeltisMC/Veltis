#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# generate-release-manifest.sh — build and verify the Veltis release manifest.
#
# The manifest (schema_version 1) is the authoritative, machine-readable
# description of one published release: version, channel, commit, Minecraft
# version, runtime Java requirements, build facts, and every downloadable
# artifact with its real URL, size and SHA-256. It is uploaded as
# `manifest.json` next to the server JAR on the same GitHub Release, and it is
# what https://github.com/VeltisMC/Veltis/releases/latest/download/manifest.json
# serves for the newest stable release.
#
# Two subcommands:
#
#   generate   Writes the manifest from the build metadata, the local artifact
#              bytes (hashed here, from the final files) and — when the release
#              already exists — the release's own API document, so every URL
#              and size is the published truth. Before the release exists, the
#              asset URLs are GitHub's documented
#              /releases/download/<tag>/<asset> form; the post-upload
#              generation re-derives them from the API and the upload step
#              verifies them against the release's asset list.
#
#   validate   Fails (exit 1) unless the manifest satisfies every schema rule:
#              types, mandatory fields, version/commit/checksum formats,
#              non-negative sizes, unique artifact filenames, HTTPS URLs
#              restricted to the expected repository, and a single server
#              artifact. Nothing is written by validate.
#
# Inputs are files and flags only — no secret and no environment variable other
# than GITHUB_REPOSITORY / GITHUB_RUN_* defaults is read, so the manifest can
# never carry a token or a private value.
# ---------------------------------------------------------------------------
set -euo pipefail

SCHEMA_VERSION=1
PROJECT=Veltis
SUPPORTED_CHANNELS="pre-alpha|alpha|beta|release"
ARTIFACT_TYPES="server|native-runtime|metadata"

usage() {
  cat <<'EOF'
Usage:
  generate-release-manifest.sh generate --metadata FILE --out FILE --repo OWNER/NAME
      [--jar FILE] [--partial FILE] [--native-manifest FILE] [--release-api FILE]
      [--run-id ID] [--run-number N] [--run-attempt N] [--published-at ISO8601]

  generate-release-manifest.sh validate --manifest FILE --repo OWNER/NAME
      [--server-filename NAME]

Required for generate:
  --metadata          build-metadata.json written by ./gradlew buildVeltisMC
  --out               manifest path to write
  --repo              OWNER/NAME the release belongs to

Optional for generate:
  --jar               the staged server JAR; its bytes are hashed for size/sha256
  --partial           a previously generated manifest whose server-artifact
                      facts are reused when no local JAR is available
  --native-manifest   native-manifest.json (schemaVersion 2) carrying the
                      verified native archive checksums
  --release-api       the release document from the GitHub REST API; when
                      present, every artifact URL/size and the publication
                      time come from it and must match the local facts
  --run-id/--run-number/--run-attempt   workflow identifiers (default: env)
  --published-at      fallback publication time when no release API is given
                      (default: current UTC time)
EOF
}

die() {
  echo "::error::$*" >&2
  exit 1
}

is_uint() { [[ "${1:-}" =~ ^[0-9]+$ ]]; }

# Portable byte size and SHA-256: CI is Linux (stat/sha256sum) but the script
# must also run on a contributor's macOS (shasum) for local verification.
file_size() { wc -c <"$1" | tr -d '[:space:]'; }
file_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -d' ' -f1
  else
    shasum -a 256 "$1" | cut -d' ' -f1
  fi
}

# ---------------------------------------------------------------------------
# Argument parsing
# ---------------------------------------------------------------------------
MODE="${1:-}"
[ -n "$MODE" ] || { usage >&2; exit 2; }
shift || true

METADATA="" OUT="" REPO="" JAR="" PARTIAL="" NATIVE_MANIFEST="" RELEASE_API=""
SERVER_FILENAME=""
RUN_ID="${GITHUB_RUN_ID:-}"
RUN_NUMBER="${GITHUB_RUN_NUMBER:-}"
RUN_ATTEMPT="${GITHUB_RUN_ATTEMPT:-}"
PUBLISHED_AT=""
MANIFEST_IN=""

while [ $# -gt 0 ]; do
  case "$1" in
    --metadata) METADATA="${2:-}"; shift 2 ;;
    --out) OUT="${2:-}"; shift 2 ;;
    --repo) REPO="${2:-}"; shift 2 ;;
    --jar) JAR="${2:-}"; shift 2 ;;
    --partial) PARTIAL="${2:-}"; shift 2 ;;
    --native-manifest) NATIVE_MANIFEST="${2:-}"; shift 2 ;;
    --release-api) RELEASE_API="${2:-}"; shift 2 ;;
    --run-id) RUN_ID="${2:-}"; shift 2 ;;
    --run-number) RUN_NUMBER="${2:-}"; shift 2 ;;
    --run-attempt) RUN_ATTEMPT="${2:-}"; shift 2 ;;
    --published-at) PUBLISHED_AT="${2:-}"; shift 2 ;;
    --manifest) MANIFEST_IN="${2:-}"; shift 2 ;;
    --server-filename) SERVER_FILENAME="${2:-}"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) die "unknown argument: $1" ;;
  esac
done

[ -n "$REPO" ] || die "--repo OWNER/NAME is required"
[[ "$REPO" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ ]] || die "--repo must be OWNER/NAME, got '$REPO'"

REPO_URL="https://github.com/$REPO"

# ---------------------------------------------------------------------------
# generate
# ---------------------------------------------------------------------------
generate() {
  [ -n "$METADATA" ] || die "generate: --metadata is required"
  [ -n "$OUT" ] || die "generate: --out is required"
  [ -f "$METADATA" ] || die "generate: metadata file not found: $METADATA"
  jq empty "$METADATA" 2>/dev/null || die "generate: $METADATA is not valid JSON"

  # Every fact the manifest repeats is re-checked here so a malformed or
  # partially-written metadata file can never be laundered into a manifest.
  jq -e --arg channels "$SUPPORTED_CHANNELS" '
    (.channel | type == "string") and (.channel | test("^(" + $channels + ")$"))
    and (.version | type == "string" and length > 0)
    and (.minecraftVersion | type == "string" and length > 0)
    and (.commit | type == "string" and test("^[0-9a-f]{40}$"))
    and (.shortCommit | type == "string" and test("^[0-9a-f]{7}$"))
    and (.shortCommit == (.commit[0:7]))
    and (.releaseTag | type == "string"
         and test("^veltis-(" + $channels + ")-.+-[0-9a-f]{7}$"))
    and (.artifact | type == "string" and length > 0)
    and (.assetName | type == "string" and test("^[A-Za-z0-9_+@.-]+$"))
    and (.distributionArtifact == "veltis.jar")
    and (.minimumJavaVersion | type == "number" and . == floor and . >= 8 and . <= 99)
    and (.recommendedJavaVersion | type == "number" and . == floor and . >= 8 and . <= 99)
    and (.recommendedJavaVersion >= .minimumJavaVersion)
    and (.buildJdk | type == "string" and length > 0)
    and (.gradleVersion | type == "string" and test("^[0-9]+\\.[0-9]+"))
  ' "$METADATA" >/dev/null || die "generate: $METADATA does not describe a valid Veltis build"

  local channel version mc commit short tag artifact asset_name
  local min_java rec_java build_jdk gradle_version
  channel=$(jq -r .channel "$METADATA")
  version=$(jq -r .version "$METADATA")
  mc=$(jq -r .minecraftVersion "$METADATA")
  commit=$(jq -r .commit "$METADATA")
  short=$(jq -r .shortCommit "$METADATA")
  tag=$(jq -r .releaseTag "$METADATA")
  artifact=$(jq -r .artifact "$METADATA")
  asset_name=$(jq -r .assetName "$METADATA")
  min_java=$(jq -r .minimumJavaVersion "$METADATA")
  rec_java=$(jq -r .recommendedJavaVersion "$METADATA")
  build_jdk=$(jq -r .buildJdk "$METADATA")
  gradle_version=$(jq -r .gradleVersion "$METADATA")

  [ -n "$RUN_ID" ] || RUN_ID="0"
  [ -n "$RUN_NUMBER" ] || RUN_NUMBER="0"
  [ -n "$RUN_ATTEMPT" ] || RUN_ATTEMPT="1"
  is_uint "$RUN_ID" || die "generate: --run-id must be an integer, got '$RUN_ID'"
  is_uint "$RUN_NUMBER" || die "generate: --run-number must be an integer, got '$RUN_NUMBER'"
  is_uint "$RUN_ATTEMPT" || die "generate: --run-attempt must be an integer, got '$RUN_ATTEMPT'"
  [ -n "$PUBLISHED_AT" ] || PUBLISHED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  jq -en --arg t "$PUBLISHED_AT" '$t | fromdateiso8601 | type == "number"' >/dev/null 2>&1 \
    || die "generate: --published-at must be ISO-8601 UTC (YYYY-MM-DDThh:mm:ssZ), got '$PUBLISHED_AT'"

  # --- Server JAR facts: hashed from the final bytes, or carried forward ----
  local server_size="null" server_sha="null"
  if [ -n "$JAR" ]; then
    [ -s "$JAR" ] || die "generate: server JAR missing or empty: $JAR"
    server_size=$(file_size "$JAR")
    server_sha=$(file_sha256 "$JAR")
    [ "$server_size" -gt 0 ] || die "generate: server JAR is empty: $JAR"
  elif [ -n "$PARTIAL" ]; then
    [ -f "$PARTIAL" ] || die "generate: partial manifest not found: $PARTIAL"
    jq empty "$PARTIAL" 2>/dev/null || die "generate: $PARTIAL is not valid JSON"
    server_size=$(jq -r --arg f "$asset_name" \
      '[.artifacts[]? | select(.type == "server" and .filename == $f) | .size] | first // empty' "$PARTIAL")
    server_sha=$(jq -r --arg f "$asset_name" \
      '[.artifacts[]? | select(.type == "server" and .filename == $f) | .sha256] | first // empty' "$PARTIAL")
    [ -n "$server_size" ] || die "generate: $PARTIAL carries no server artifact named $asset_name"
    [ -n "$server_sha" ] || die "generate: $PARTIAL carries no SHA-256 for $asset_name"
  else
    die "generate: one of --jar or --partial is required to hash the server artifact"
  fi
  is_uint "$server_size" || die "generate: server artifact size is not an integer: '$server_size'"
  [[ "$server_sha" =~ ^[0-9a-f]{64}$ ]] || die "generate: server artifact SHA-256 is malformed: '$server_sha'"

  # --- Release API document (present only after the release exists) ---------
  local release_api="$RELEASE_API"
  local has_api="false"
  if [ -n "$release_api" ]; then
    [ -f "$release_api" ] || die "generate: release API document not found: $release_api"
    jq empty "$release_api" 2>/dev/null || die "generate: $release_api is not valid JSON"
    jq -e --arg tag "$tag" '.tag_name == $tag' "$release_api" >/dev/null \
      || die "generate: release API document is for a different tag than $tag"
    has_api="true"
    PUBLISHED_AT=$(jq -r '.published_at // empty' "$release_api")
    [ -n "$PUBLISHED_AT" ] || die "generate: release API document has no published_at"
    jq -en --arg t "$PUBLISHED_AT" '$t | fromdateiso8601 | type == "number"' >/dev/null 2>&1 \
      || die "generate: release published_at is not ISO-8601: '$PUBLISHED_AT'"
  fi

  # URL and size for one artifact. With the API present the published values
  # win and must match the local facts; without it the documented
  # /releases/download/<tag>/<asset> form is predicted (verified after upload).
  resolve_artifact() {
    # $1 = filename, $2 = local size, $3 = local sha256, $4 = type,
    # $5 = platform, $6 = architecture, $7 = display name
    local filename="$1" size="$2" sha="$3" type="$4" platform="$5" arch="$6" name="$7"
    local url
    if [ "$has_api" = "true" ]; then
      local api_size api_url
      api_size=$(jq -r --arg f "$filename" \
        '[.assets[]? | select(.name == $f) | .size] | first // empty' "$release_api")
      api_url=$(jq -r --arg f "$filename" \
        '[.assets[]? | select(.name == $f) | .browser_download_url] | first // empty' "$release_api")
      [ -n "$api_url" ] || die "generate: release $tag has no asset named '$filename'"
      [ "$api_size" = "$size" ] || \
        die "generate: size of $filename differs: local $size bytes, release API $api_size bytes"
      case "$api_url" in
        "https://github.com/$REPO/releases/download/$tag/"*) ;;
        *) die "generate: asset URL for $filename is outside $REPO_URL: $api_url" ;;
      esac
      url="$api_url"
    else
      url="$REPO_URL/releases/download/$tag/$filename"
    fi
    jq -nc \
      --arg name "$name" --arg filename "$filename" --arg type "$type" \
      --arg platform "$platform" --arg architecture "$arch" \
      --arg url "$url" --argjson size "$size" --arg sha256 "$sha" \
      '{name: $name, filename: $filename, type: $type, platform: $platform,
        architecture: $architecture, url: $url, size: $size, sha256: $sha256}'
  }

  # --- Artifacts: server JAR, then every verified native archive ------------
  local artifacts="[]"
  local server_entry
  server_entry=$(resolve_artifact "$asset_name" "$server_size" "$server_sha" \
    "server" "universal" "any" "Veltis Server")
  artifacts=$(jq -c --argjson e "$server_entry" '. + [$e]' <<<"$artifacts")

  if [ -n "$NATIVE_MANIFEST" ]; then
    [ -f "$NATIVE_MANIFEST" ] || die "generate: native manifest not found: $NATIVE_MANIFEST"
    jq empty "$NATIVE_MANIFEST" 2>/dev/null || die "generate: $NATIVE_MANIFEST is not valid JSON"
    jq -e '.kind == "veltis-native-commit-distribution"' "$NATIVE_MANIFEST" >/dev/null \
      || die "generate: $NATIVE_MANIFEST is not a Veltis native commit manifest"
    jq -e --arg tag "$tag" '.releaseTag == $tag' "$NATIVE_MANIFEST" >/dev/null \
      || die "generate: native manifest is for a different tag than $tag"

  local count i filename size sha os arch
  count=$(jq '.platforms | length' "$NATIVE_MANIFEST")
  i=0
  while IFS=$'\t' read -r filename size sha os arch; do
    [ -n "$filename" ] || continue
    is_uint "$size" || die "generate: native archive $filename has a non-integer size"
    [[ "$sha" =~ ^[0-9a-f]{64}$ ]] || die "generate: native archive $filename has a bad SHA-256"
    [[ "$filename" =~ ^[A-Za-z0-9_+@.-]+$ ]] || die "generate: native archive name is not asset-safe: '$filename'"
    local entry
    entry=$(resolve_artifact "$filename" "$size" "$sha" "native-runtime" "$os" "$arch" \
      "Veltis Native Runtime ($os-$arch)")
    artifacts=$(jq -c --argjson e "$entry" '. + [$e]' <<<"$artifacts")
    i=$((i + 1))
  done < <(jq -r '.platforms[] | [.asset, (.sizeBytes | tostring), .sha256,
                                  (.os // .platform // "unknown"),
                                  (.architecture // "unknown")] | @tsv' "$NATIVE_MANIFEST")
  [ "$i" -eq "$count" ] || die "generate: read $i of $count native platform records"
  fi

  local release_url
  release_url="$REPO_URL/releases/tag/$tag"

  local prerelease="false"
  [ "$channel" = "release" ] || prerelease="true"

  jq -n \
    --argjson schema_version "$SCHEMA_VERSION" \
    --arg project "$PROJECT" \
    --arg version "$version" \
    --arg channel "$channel" \
    --arg tag "$tag" \
    --arg name "$artifact" \
    --arg published_at "$PUBLISHED_AT" \
    --argjson prerelease "$prerelease" \
    --arg commit "$commit" \
    --arg short_commit "$short" \
    --arg mc "$mc" \
    --argjson min_java "$min_java" \
    --argjson rec_java "$rec_java" \
    --arg build_jdk "$build_jdk" \
    --arg gradle_version "$gradle_version" \
    --arg build_number "$RUN_NUMBER" \
    --argjson run_id "$RUN_ID" \
    --argjson run_attempt "$RUN_ATTEMPT" \
    --arg repo_url "$REPO_URL" \
    --arg release_url "$release_url" \
    --argjson artifacts "$artifacts" \
    '{
       schema_version: $schema_version,
       project: $project,
       release: {
         version: $version,
         channel: $channel,
         tag: $tag,
         name: $name,
         published_at: $published_at,
         prerelease: $prerelease,
         commit: { sha: $commit, short_sha: $short_commit }
       },
       minecraft: { version: $mc },
       runtime: {
         java: {
           minimum_version: $min_java,
           maximum_version: null,
           recommended_version: $rec_java,
           vendor: "Any compatible Java implementation"
         }
       },
       build: {
         gradle_version: $gradle_version,
         build_jdk: $build_jdk,
         platform: "universal",
         build_number: $build_number,
         workflow_run_id: $run_id,
         workflow_run_attempt: $run_attempt
       },
       artifacts: $artifacts,
       source: { repository: $repo_url, release_url: $release_url }
     }' > "$OUT"

  [ -s "$OUT" ] || die "generate: wrote an empty manifest"
  jq empty "$OUT" || die "generate: the generated manifest is not valid JSON"
  echo "Wrote release manifest: $OUT ($(jq '.artifacts | length' "$OUT") artifacts, published_at $PUBLISHED_AT)"
}

# ---------------------------------------------------------------------------
# validate — schema rules for schema_version 1. Prints every violation.
# ---------------------------------------------------------------------------
validate() {
  [ -n "$MANIFEST_IN" ] || die "validate: --manifest is required"
  [ -f "$MANIFEST_IN" ] || die "validate: manifest not found: $MANIFEST_IN"
  jq empty "$MANIFEST_IN" 2>/dev/null || die "validate: $MANIFEST_IN is not valid JSON"

  local errors
  errors=$(jq -r --arg repo "$REPO" --arg repo_url "$REPO_URL" \
               --arg channels "$SUPPORTED_CHANNELS" \
               --arg types "$ARTIFACT_TYPES" \
               --arg server_filename "$SERVER_FILENAME" '
    def bad($cond; $msg): if $cond then [] else [$msg] end;
    def int8_99: type == "number" and . == floor and . >= 8 and . <= 99;

    . as $m
    | (if ($m | type) != "object" then
         ["top level must be a JSON object"]
       else
         (($m.release.tag? // "") as $tag
         | ($m.release.name? // "") as $release_name
         | (try ([
        bad(($m | type) == "object"; "top level must be a JSON object"),
        bad((try (($m.schema_version | type) == "number"
                  and $m.schema_version == ($m.schema_version | floor)
                  and $m.schema_version == 1) catch false);
            "schema_version must be the integer 1"),
        bad(($m.project | type) == "string" and $m.project == "Veltis";
            "project must be \"Veltis\""),

        bad(($m.release | type) == "object"; "release must be an object"),
        bad(($m.release.channel // "" | type) == "string"
            and ($m.release.channel | test("^(" + $channels + ")$"));
            "release.channel must be one of " + $channels),
        bad(($m.release.version // "" | type) == "string"
            and ($m.release.version | length) > 0;
            "release.version must be a non-empty string"),
        bad(($tag | type) == "string"
            and ($tag | test("^veltis-(" + $channels + ")-.+-[0-9a-f]{7}$"));
            "release.tag must be veltis-<channel>-<minecraft>-<sha7>"),
        bad(($release_name | type) == "string" and ($release_name | length) > 0;
            "release.name must be a non-empty string"),
        bad(($m.release.published_at // "" | type) == "string"
            and (try ($m.release.published_at | fromdateiso8601 | type == "number") catch false);
            "release.published_at must be an ISO-8601 UTC timestamp"),
        bad(($m.release.prerelease | type) == "boolean"
            and $m.release.prerelease == (($m.release.channel // "") != "release");
            "release.prerelease must be true for every channel except release"),
        bad(($m.release.commit.sha // "" | type) == "string"
            and ($m.release.commit.sha | test("^[0-9a-f]{40}$"));
            "release.commit.sha must be a full 40-character lowercase SHA"),
        bad(($m.release.commit.short_sha // "" | type) == "string"
            and ($m.release.commit.short_sha | test("^[0-9a-f]{7}$"))
            and ($m.release.commit.short_sha == ($m.release.commit.sha // "x")[0:7]);
            "release.commit.short_sha must be the first 7 characters of release.commit.sha"),

        bad(($m.minecraft.version // "" | type) == "string"
            and ($m.minecraft.version | test("^[0-9]+(\\.[0-9]+)*$"));
            "minecraft.version must be a dotted numeric version"),

        bad(($m.runtime.java.minimum_version // null) | int8_99;
            "runtime.java.minimum_version must be an integer in 8..99"),
        bad(($m.runtime.java.recommended_version // null) | int8_99;
            "runtime.java.recommended_version must be an integer in 8..99"),
        bad(($m.runtime.java.recommended_version // 0) >= ($m.runtime.java.minimum_version // 999);
            "runtime.java.recommended_version must be >= minimum_version"),
        bad(($m.runtime.java.maximum_version // null) == null
            or (($m.runtime.java.maximum_version | int8_99)
                and ($m.runtime.java.maximum_version >= ($m.runtime.java.minimum_version // 999)));
            "runtime.java.maximum_version must be null or an integer >= minimum_version"),
        bad(($m.runtime.java.vendor // "" | type) == "string"
            and ($m.runtime.java.vendor | length) > 0;
            "runtime.java.vendor must be a non-empty string"),

        bad(($m.build.gradle_version // "" | type) == "string"
            and ($m.build.gradle_version | test("^[0-9]+\\.[0-9]+"));
            "build.gradle_version must look like 9.5.1"),
        bad(($m.build.build_jdk // "" | type) == "string"
            and ($m.build.build_jdk | length) > 0;
            "build.build_jdk must be a non-empty string"),
        bad(($m.build.platform // "" | type) == "string"
            and ($m.build.platform | length) > 0;
            "build.platform must be a non-empty string"),
        bad((($m.build.build_number // null) | type) == "string"
            or (($m.build.build_number // null) | type) == "number";
            "build.build_number must be a string or a number"),

        bad(($m.artifacts | type) == "array" and ($m.artifacts | length) >= 1;
            "artifacts must be a non-empty array"),
        bad([$m.artifacts[]? | select(.type == "server")] | length == 1;
            "artifacts must contain exactly one entry of type \"server\""),
        bad([$m.artifacts[]? | .filename] | length == (unique | length);
            "artifact filenames must be unique"),
        bad(all($m.artifacts[]?;
            (.name | type == "string" and length > 0)
            and (.filename | type == "string" and test("^[A-Za-z0-9_+@.-]+$"))
            and (.type | type == "string" and test("^(" + $types + ")$"))
            and (.platform | type == "string" and length > 0)
            and (.architecture | type == "string" and length > 0)
            and (.url | type == "string")
            and (.size | type == "number" and . == floor and . >= 0)
            and (.sha256 | type == "string" and test("^[0-9a-f]{64}$")));
            "every artifact needs name, filename, type (" + $types +
            "), platform, architecture, https URL, non-negative integer size and a SHA-256"),
        bad(all($m.artifacts[]?; (.url | startswith("https://")));
            "every artifact URL must use HTTPS"),
        bad(all($m.artifacts[]?;
            .url == ($repo_url + "/releases/download/" + $tag + "/" + .filename));
            "every artifact URL must be " + $repo_url + "/releases/download/<tag>/<filename>"),
        bad(all($m.artifacts[]?; select(.type == "server") | .size > 0);
            "the server artifact must be non-empty"),
        bad(($server_filename == "")
            or ([$m.artifacts[]? | select(.filename == $server_filename)] | length == 1);
            "artifacts must include the server asset " + $server_filename),

        bad(($m.source.repository | type) == "string" and $m.source.repository == $repo_url;
            "source.repository must be " + $repo_url),
        bad(($m.source.release_url | type) == "string"
            and $m.source.release_url == ($repo_url + "/releases/tag/" + $tag);
            "source.release_url must be " + $repo_url + "/releases/tag/<tag>")
      ] | add) catch ["manifest contains a value of an unexpected type"]))
      end)
    | if length == 0 then empty else .[] end
  ' "$MANIFEST_IN" 2>/dev/null) || die "validate: failed to evaluate the manifest schema rules"

  if [ -n "$errors" ]; then
    echo "::error::$MANIFEST_IN does not satisfy the Veltis release manifest schema:" >&2
    printf '%s\n' "$errors" | sed 's/^/  - /' >&2
    exit 1
  fi
  echo "Validated release manifest: $MANIFEST_IN (schema_version 1)"
}

case "$MODE" in
  generate) generate ;;
  validate) validate ;;
  *) usage >&2; exit 2 ;;
esac
