# Intake, formats, and limits

## Intake boundary

Every intake path produces the same immutable record before any inspection:

- SHA-256 identity and SHA-1 for the Minecraft packet,
- byte length,
- source enum (`ADMIN_UPLOAD`, `LOCAL_FILE`, `CONFIG_PROPERTY`, `URL_DOWNLOAD`,
  `PLUGIN`, `EXTENSION`, `CACHE`, `DIRECTORY`, `DISTRIBUTION`, `REPLACEMENT`),
- source identifier,
- intake timestamp,
- scanner version,
- initial status `STAGED`.

The original file/URL is never re-read during scanning or distribution. All later
stages read `security/vrg/staged/<sha256>/content.zip`. A replacement file is a
new intake with a new hash; changing bytes after approval cannot reuse the old
approval.

## URL intake and SSRF

URL sources are accepted only over `http`/`https`, with no userinfo and an
explicit host. Every redirect re-runs the full validation, with at most three
redirects. DNS results are checked before connecting: loopback, link-local,
site-local/private, wildcard, and multicast addresses are rejected unless
`vrg.allow-private-urls=true`. IPv4-mapped IPv6 private addresses are covered.
Connections use short connect/read timeouts, disable caches and automatic
redirect following, and request identity encoding. `Content-Length` is only an
early hint; the response body itself is bounded and counted.

Operators who deliberately host packs on the same machine should enable private
URLs explicitly and bind/announce the VRG distribution endpoint appropriately.

## ZIP/archive inspection

The archive parser is a bounded central-directory reader. It never extracts
files. It rejects or reports:

- path traversal, absolute paths, Windows drive prefixes, backslashes, and
  excessive depth/length,
- duplicate normalized entry names and conflicting directory/file names,
- symlink entries and unsupported external attributes,
- encrypted entries and unsupported compression methods,
- malformed local headers, central records, and end-of-central-directory data,
- CRC mismatches and declared/uncompressed size disagreements,
- per-entry and aggregate decompression ratios (zip bombs),
- too many entries, too many bytes, and nested archives beyond the allowed depth.

Only a bounded prefix of entry bytes is retained for content inspection. The
retained budget is independent of the archive's total size, so a large but
legitimate pack cannot force unbounded memory use.

## Resource-pack content

Inspectors cover:

- `pack.mcmeta` structure, required `pack` object, numeric `pack_format`, and
  description,
- bounded JSON validation with depth, token, string-size, duplicate-key, and
  trailing-content checks,
- texture dimensions/header sanity and suspicious trailing data,
- executable signatures and unexpected executable-looking archive entries,
- metadata and path conventions used by resource packs.

Findings are structured: rule ID, severity, confidence, file path, byte offset,
explanation, and threat category.

## Fonts

Font files are parsed independently with a bounded SFNT/TrueType/OpenType table
reader. Instructions are decoded, never executed. The analyzer checks table
bounds, required tables, glyph/loca consistency, and suspicious instruction
patterns such as excessive call depth, loop/call abuse, and implausible control
flow. CFF/OpenType fonts that cannot be fully validated are marked
`UNSUPPORTED` rather than silently trusted.

## Configurable limits

All archive, font, worker, queue, timeout, and URL limits are validated at
startup. Configurations that would make scanning effectively unbounded are
rejected with a startup failure, not downgraded to a warning. See
[operations.md](operations.md) for the key reference.
