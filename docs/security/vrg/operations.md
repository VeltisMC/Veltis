# Configuration and commands

## Configuration file

VRG reads `resource-guard.properties` from the server directory. `vrg.*` keys in
`server.properties` override the same keys at launch, which is useful for
container environments. A malformed or unsafe value is a startup failure.

### Master and scan toggles

| Key | Default | Description |
| --- | --- | --- |
| `vrg.enabled` | `true` | Master enable. When false, VRG does not scan and resource packs are denied. |
| `vrg.scan-on-intake` | `true` | Scan as soon as bytes are staged. |
| `vrg.scan-on-registration` | `true` | Scan when a pack is registered by an integration. |
| `vrg.scan-on-download` | `true` | Scan URL downloads before use. |
| `vrg.scan-on-distribution` | `true` | Re-check the decision before sending a packet. |
| `vrg.rescan-on-rule-update` | `true` | Rescan approved packs after a rule reload. |

### Actions

| Key | Default | Allowed |
| --- | --- | --- |
| `vrg.suspicious-action` | `QUARANTINE` | `QUARANTINE`, `BLOCK` |
| `vrg.malicious-action` | `BLOCK` | only `BLOCK` |
| `vrg.unsupported-action` | `QUARANTINE` | `QUARANTINE`, `BLOCK` |
| `vrg.scan-failure-action` | `QUARANTINE` | `QUARANTINE`, `BLOCK` |

### Archive limits

| Key | Default |
| --- | --- |
| `vrg.archive.max-pack-bytes` | `67108864` |
| `vrg.archive.max-archive-bytes` | `67108864` |
| `vrg.archive.max-entries` | `20000` |
| `vrg.archive.max-uncompressed-bytes` | `536870912` |
| `vrg.archive.max-entry-bytes` | `33554432` |
| `vrg.archive.max-compression-ratio` | `200` |
| `vrg.archive.max-path-depth` | `64` |
| `vrg.archive.max-path-length` | `512` |
| `vrg.archive.max-inspection-bytes` | `33554432` |

### Fonts, workers, cache, quarantine

| Key | Default |
| --- | --- |
| `vrg.max-font-tables` | `512` |
| `vrg.max-font-instructions` | `200000` |
| `vrg.worker-threads` | `2` (1–16) |
| `vrg.queue-capacity` | `128` (1–4096) |
| `vrg.scan-timeout-seconds` | `30` (1–600) |
| `vrg.cache-enabled` | `true` |
| `vrg.quarantine-retention-days` | `90` (`-1` keeps forever) |
| `vrg.native-acceleration` | `false` (reserved; no native scanner ships) |

### Distribution and URL policy

| Key | Default | Description |
| --- | --- | --- |
| `vrg.allow-private-urls` | `false` | Permit URL intake from loopback/private/link-local destinations. |
| `vrg.distribution.bind-address` | `127.0.0.1` | Address VRG serves approved bytes from. |
| `vrg.distribution.port` | `0` | `0` selects an ephemeral port. |
| `vrg.distribution.public-base-url` | empty | Externally reachable base URL advertised to clients. Must point at the VRG endpoint. |

Clients must be able to reach the advertised endpoint. A private bind address is
safe for localhost testing but will not work for remote players; set a reachable
base URL or terminate TLS in front of the endpoint. If the endpoint cannot start,
VRG denies all pack distribution.

## Commands

| Command | Permission node | Vanilla level fallback |
| --- | --- | --- |
| `/vrg status` | `veltis.vrg.status` | everyone |
| `/vrg scan <sha256>` | `veltis.vrg.scan` | gamemaster |
| `/vrg inspect <sha256>` | `veltis.vrg.inspect` | gamemaster |
| `/vrg quarantine list` | `veltis.vrg.quarantine.view` | gamemaster |
| `/vrg quarantine inspect <id>` | `veltis.vrg.quarantine.view` | gamemaster |
| `/vrg quarantine approve <id> <reason>` | `veltis.vrg.quarantine.approve` | admin |
| `/vrg quarantine reject <id> <reason>` | `veltis.vrg.quarantine.reject` | admin |
| `/vrg rules reload` | `veltis.vrg.rules.reload` | owner |
| `/vrg report <sha256>` | `veltis.vrg.inspect` | gamemaster |

A named permission node or the equivalent vanilla command level grants access,
so existing operator setups keep working while permission providers can grant
fine-grained nodes.

## Lifecycle

VRG initializes after level load, registers the configured pack as a URL intake,
and withholds the vanilla `ServerResourcePackConfigurationTask` until approval.
`ServerPackCommand push` is routed through VRG rather than broadcasting
directly. The final gate is in `Connection.sendPacket`, so even a plugin that
constructs a packet directly cannot bypass it. Shutdown clears approvals, denies
pending requests, stops the endpoint, and drains the worker pool.
