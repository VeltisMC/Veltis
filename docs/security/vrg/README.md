# Veltis Resource Guard (VRG)

VRG is the server-side gate for every resource pack Veltis distributes. It inspects
bytes at a single immutable intake boundary, records a deterministic verdict, and
only then allows a packet to reach a client. No pack content is ever extracted,
executed, or parsed on the server's main thread.

## Guarantee

A `ClientboundResourcePackPushPacket` can leave Veltis only when:

1. the exact bytes were staged under their SHA-256 address,
2. a bounded scan completed for those bytes under the current scanner, font
   analyzer, rule database, and policy versions, and
3. the resulting decision is distributable.

The packet URL is rewritten to VRG's own content-addressed endpoint and its hash
is the SHA-1 of the staged bytes, which closes the gap between "the pack we
scanned" and "the pack the client downloads". If the endpoint is unavailable or
the scan is incomplete, distribution is denied.

## Architecture

```
upload/local/config/URL/plugin/cache/directory
                    |
                    v
        StagedContent (SHA-256 + SHA-1 + size + source)
                    |
                    v
       bounded worker -> archive/JSON/texture/font inspectors
                    |
                    v
        ThreatDetector -> RiskEngine -> PolicyEngine
                    |
                    v
      report + audit + quarantine or approval registry
                    |
                    v
       VRG HTTP endpoint + final Connection.send gate
```

All parsing runs on a bounded daemon pool with a separate watchdog. The queue
rejects or fails closed when saturated; it never bypasses the scanner. Duplicate
content hashes coalesce into one scan.

## Files and directories

VRG writes under the server directory:

| Path | Purpose |
| --- | --- |
| `resource-guard.properties` | VRG configuration |
| `security/vrg/staged/<sha256>/content.zip` | immutable staged bytes |
| `security/vrg/reports/<sha256>.json` | structured scan report |
| `security/vrg/quarantine/<sha256>/` | quarantined bytes and review metadata |
| `security/vrg/rules/` | optional versioned rule overrides |
| `logs/vrg/security-audit.log` | append-only security audit trail |

## Operational rules

- Confirmed malicious content is `BLOCK`ed and can never be approved by
  configuration. It is never automatically deleted.
- Manual approval is available only for non-confirmed findings, requires an
  actor and reason, preserves the original report, and is audited permanently.
- A cached verdict is reused only when SHA-256, scanner version, font analyzer
  version, threat-database version, and policy version all match.
- Shutdown clears approvals and denies pending distribution requests.

## Further reading

- [Intake, formats, and limits](intake-and-formats.md)
- [Policy, quarantine, and audit](policy-and-quarantine.md)
- [Configuration and commands](operations.md)
- [Plugin and runtime integration](plugin-api.md)
- [Known limitations](limitations.md)
