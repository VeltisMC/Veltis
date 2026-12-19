#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# release-manifest-selftest.sh — exercises generate-release-manifest.sh
# against real build output plus a simulated GitHub release, and proves that
# every malformed manifest is rejected.
#
# Run from the repository root (any OS with bash, jq and sha256/shasum):
#
#   .github/scripts/release-manifest-selftest.sh
#
# No network, no token, no release is published. Exits non-zero on the first
# unexpected result; every expected failure prints PASS.
# ---------------------------------------------------------------------------
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$ROOT/.github/scripts/generate-release-manifest.sh"
REPO="${GITHUB_REPOSITORY:-VeltisMC/Veltis}"

WORK="$(mktemp -d "${TMPDIR:-/tmp}/veltis-manifest-selftest.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

PASS=0
FAIL=0
ok()   { PASS=$((PASS + 1)); echo "  PASS: $1"; }
bad()  { FAIL=$((FAIL + 1)); echo "  FAIL: $1" >&2; }

expect_ok() { # description, then command...
  local desc="$1"; shift
  if "$@" >"$WORK/last.out" 2>&1; then ok "$desc"; else
    bad "$desc"; sed 's/^/    /' "$WORK/last.out" >&2
  fi
}
expect_fail() { # description, then command...
  local desc="$1"; shift
  if "$@" >"$WORK/last.out" 2>&1; then
    bad "$desc (command unexpectedly succeeded)"; sed 's/^/    /' "$WORK/last.out" >&2
  else ok "$desc"; fi
}

# --- Fixtures -------------------------------------------------------------
META="$ROOT/build/metadata/build-metadata.json"
JAR="$ROOT/build/distributions/veltis.jar"
if [ ! -f "$META" ] || [ ! -f "$JAR" ]; then
  echo "Build output missing; run ./gradlew buildVeltisMC first." >&2
  exit 2
fi

# Derived from this build's own metadata, so the test exercises whatever
# commit and channel the checkout is at instead of a hardcoded release.
TAG=$(jq -r .releaseTag "$META")
SERVER_ASSET=$(jq -r .assetName "$META")
SHORT=$(jq -r .shortCommit "$META")

# A simulated GitHub release document for this build, shaped exactly like the
# REST API's release object (the fields the generator reads).
ASSET_URL="https://github.com/$REPO/releases/download/$TAG/$SERVER_ASSET"
SIZE=$(wc -c <"$JAR" | tr -d '[:space:]')
cat >"$WORK/release-api.json" <<EOF
{
  "tag_name": "$TAG",
  "published_at": "2026-12-18T14:27:00Z",
  "assets": [
    { "name": "$SERVER_ASSET", "size": $SIZE, "browser_download_url": "$ASSET_URL" }
  ]
}
EOF

# A simulated native commit manifest (schemaVersion 2) with two platforms.
# The payload bytes, their sizes and their checksums are all computed here so
# the fixture can never claim a size the bytes do not have.
NATIVE_BYTES1="native linux bytes"
NATIVE_BYTES2="native macos bytes"
file_sha() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum | cut -d' ' -f1
  else shasum -a 256 | cut -d' ' -f1; fi
}
NATIVE_SHA1=$(printf '%s' "$NATIVE_BYTES1" | file_sha)
NATIVE_SHA2=$(printf '%s' "$NATIVE_BYTES2" | file_sha)
NATIVE_SIZE1=$(printf '%s' "$NATIVE_BYTES1" | wc -c | tr -d '[:space:]')
NATIVE_SIZE2=$(printf '%s' "$NATIVE_BYTES2" | wc -c | tr -d '[:space:]')
NATIVE_A1="linux-x86_64-$SHORT.zip"
NATIVE_A2="macos-aarch64-$SHORT.zip"
cat >"$WORK/native-manifest.json" <<EOF
{
  "schemaVersion": 2,
  "kind": "veltis-native-commit-distribution",
  "releaseTag": "$TAG",
  "commit": "$(jq -r .commit "$META")",
  "shortCommit": "$SHORT",
  "platforms": {
    "linux-x86_64": {
      "platform": "linux-x86_64", "os": "linux", "architecture": "x86_64",
      "asset": "$NATIVE_A1", "sha256": "$NATIVE_SHA1", "sizeBytes": $NATIVE_SIZE1
    },
    "macos-aarch64": {
      "platform": "macos-aarch64", "os": "macos", "architecture": "aarch64",
      "asset": "$NATIVE_A2", "sha256": "$NATIVE_SHA2", "sizeBytes": $NATIVE_SIZE2
    }
  }
}
EOF
# The simulated API also carries the native assets.
jq --arg u1 "https://github.com/$REPO/releases/download/$TAG/$NATIVE_A1" \
   --arg u2 "https://github.com/$REPO/releases/download/$TAG/$NATIVE_A2" \
   --arg a1 "$NATIVE_A1" --arg a2 "$NATIVE_A2" \
   --argjson s1 "$NATIVE_SIZE1" --argjson s2 "$NATIVE_SIZE2" \
   '.assets += [
      {name: $a1, size: $s1, browser_download_url: $u1},
      {name: $a2, size: $s2, browser_download_url: $u2},
      {name: "native-manifest.json", size: 3, browser_download_url: "https://example.invalid/x"}
    ]' "$WORK/release-api.json" >"$WORK/release-api-native.json"
# Note: the extra example.invalid entry must be ignored by the generator — it
# only reads assets it is asked to describe.

echo "== generate: pre-release form (predicted URLs, local bytes) =="
expect_ok "generate without a release" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/pre.json" --repo "$REPO" \
  --jar "$JAR" --run-id 100 --run-number 7 --run-attempt 1 \
  --published-at 2026-12-18T15:30:00Z
expect_ok "validate pre-release manifest" \
  "$SCRIPT" validate --manifest "$WORK/pre.json" --repo "$REPO" --server-filename "$SERVER_ASSET"

echo "== generate: post-upload form (release API is the source of truth) =="
expect_ok "generate against the release API" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/post.json" --repo "$REPO" \
  --jar "$JAR" --release-api "$WORK/release-api.json" \
  --run-id 100 --run-number 7 --run-attempt 2
expect_ok "validate post-upload manifest" \
  "$SCRIPT" validate --manifest "$WORK/post.json" --repo "$REPO" --server-filename "$SERVER_ASSET"
if [ "$(jq -r .release.published_at "$WORK/post.json")" = "2026-12-18T14:27:00Z" ]; then
  ok "published_at comes from the release API"
else
  bad "published_at did not come from the release API ($(jq -r .release.published_at "$WORK/post.json"))"
fi

echo "== generate: native artifacts join the manifest =="
expect_ok "generate with the native manifest" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/native.json" --repo "$REPO" \
  --jar "$JAR" --partial "$WORK/post.json" \
  --native-manifest "$WORK/native-manifest.json" \
  --release-api "$WORK/release-api-native.json" \
  --run-id 100 --run-number 7 --run-attempt 3
expect_ok "validate manifest with natives" \
  "$SCRIPT" validate --manifest "$WORK/native.json" --repo "$REPO" --server-filename "$SERVER_ASSET"
N=$(jq '.artifacts | length' "$WORK/native.json")
if [ "$N" = "3" ]; then ok "manifest describes server + 2 native archives"; else bad "expected 3 artifacts, got $N"; fi
if jq -e --arg a "$NATIVE_A1" '.artifacts[] | select(.filename == $a and .platform == "linux" and .architecture == "x86_64" and .type == "native-runtime")' "$WORK/native.json" >/dev/null; then
  ok "native artifact carries platform, architecture and type"
else
  bad "native artifact fields missing"
fi
# The unrelated example.invalid asset must NOT appear.
if jq -e '.artifacts[] | select(.url | startswith("https://example.invalid"))' "$WORK/native.json" >/dev/null; then
  bad "an asset outside the repository leaked into the manifest"
else
  ok "only repository assets are described"
fi

echo "== rejection: malformed manifests =="
reject() { # description, jq program mutating a copy, extra validate args
  local desc="$1" program="$2"; shift 2
  jq "$program" "$WORK/post.json" >"$WORK/bad.json"
  expect_fail "$desc" "$SCRIPT" validate --manifest "$WORK/bad.json" --repo "$REPO" "$@"
}
printf 'this is not json' >"$WORK/notjson.json"
expect_fail "invalid JSON is rejected" \
  "$SCRIPT" validate --manifest "$WORK/notjson.json" --repo "$REPO"
reject "unsupported schema_version is rejected" '.schema_version = 2'
reject "missing release block is rejected" 'del(.release)'
reject "missing artifacts is rejected" '.artifacts = []'
reject "non-numeric minecraft version is rejected" '.minecraft.version = "abc"'
reject "http:// artifact URL is rejected" '.artifacts[0].url = "http://github.com/x/y"'
reject "artifact URL outside the repository is rejected" \
  '.artifacts[0].url = "https://github.com/evil/Veltis/releases/download/'"$TAG"'/'"$SERVER_ASSET"'"'
reject "malformed SHA-256 is rejected" '.artifacts[0].sha256 = "abc123"'
reject "negative artifact size is rejected" '.artifacts[0].size = -5'
reject "duplicate artifact filenames are rejected" '.artifacts += [.artifacts[0]]'
reject "unknown artifact type is rejected" '.artifacts[0].type = "installer"'
reject "missing server artifact is rejected" '.artifacts[0].type = "metadata"' --server-filename "$SERVER_ASSET"
reject "wrong project name is rejected" '.project = "Other"'
reject "channel not produced by the build is rejected" '.release.channel = "nightly"'
# The flag must disagree with whatever channel this build actually has, so the
# test inverts the truth rather than assuming every build is a prerelease.
if [ "$(jq -r .release.channel "$WORK/post.json")" = "release" ]; then
  WRONG_PRERELEASE=true
else
  WRONG_PRERELEASE=false
fi
reject "prerelease flag disagreeing with the channel is rejected" ".release.prerelease = $WRONG_PRERELEASE"
reject "short commit not derived from the full commit is rejected" '.release.commit.short_sha = "0000000"'
reject "non-ISO published_at is rejected" '.release.published_at = "yesterday"'
reject "repository URL mismatch is rejected" '.source.repository = "https://github.com/someone/else"'
reject "release URL mismatch is rejected" '.source.release_url = "https://github.com/'"$REPO"'/releases/tag/other"'
reject "artifact as a string is rejected" '.artifacts = ["veltis.jar"]'
reject "null java minimum is rejected" '.runtime.java.minimum_version = null'
reject "recommended below minimum is rejected" '.runtime.java.recommended_version = 20'

echo "== rejection: bad inputs to generate =="
jq '.commit = "not-a-sha"' "$META" >"$WORK/badmeta.json"
expect_fail "malformed build metadata is rejected" \
  "$SCRIPT" generate --metadata "$WORK/badmeta.json" --out "$WORK/x.json" --repo "$REPO" --jar "$JAR"
expect_fail "missing jar and partial is rejected" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/x.json" --repo "$REPO"
jq '.assets[0].size = 1' "$WORK/release-api.json" >"$WORK/wrongsize.json"
expect_fail "release API size disagreeing with local bytes is rejected" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/x.json" --repo "$REPO" --jar "$JAR" --release-api "$WORK/wrongsize.json"
jq '.tag_name = "veltis-release-26.4-aaaaaaaa"' "$WORK/release-api.json" >"$WORK/wrongtag.json"
expect_fail "release API document for another tag is rejected" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/x.json" --repo "$REPO" --jar "$JAR" --release-api "$WORK/wrongtag.json"
jq '.assets = []' "$WORK/release-api.json" >"$WORK/noassets.json"
expect_fail "release API missing the server asset is rejected" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/x.json" --repo "$REPO" --jar "$JAR" --release-api "$WORK/noassets.json"
expect_fail "an asset URL outside the repository is rejected" \
  "$SCRIPT" generate --metadata "$META" --out "$WORK/x.json" --repo "evil/Veltis" --jar "$JAR" --release-api "$WORK/release-api.json"

echo
echo "release-manifest selftest: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
