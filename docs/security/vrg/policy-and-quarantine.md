# Policy, quarantine, and audit

## Risk classes

| Class | Meaning | Default action |
| --- | --- | --- |
| `CLEAN` | No findings requiring action | `APPROVE` |
| `INFORMATIONAL` | Noted but not actionable | `APPROVE_WITH_WARNING` |
| `SUSPICIOUS` | Potentially hostile content | `QUARANTINE` |
| `MALICIOUS` | Confirmed hostile content | `BLOCK` |
| `UNSUPPORTED` | Format could not be fully verified | `QUARANTINE` |
| `SCAN_INCOMPLETE` | Timeout, queue saturation, or abort | `QUARANTINE` |
| `SCANNER_ERROR` | Scanner failed unexpectedly | `QUARANTINE` |

`MALICIOUS` is hard-wired to `BLOCK`. VRG refuses to start if an operator tries
to configure a distributable action for confirmed threats. Other non-confirmed
classes may be tightened to `BLOCK` but never loosened to an approving action.

## Versioned rules

Built-in rules live in `detection/ThreatDatabase.java` and carry a version.
Operators may add versioned rule files under `security/vrg/rules/`; `/vrg rules
reload` re-reads them. A reload updates the cache's required version so identical
bytes are rescanned under the new rules. Repeated detections are deterministic:
the same bytes under the same versions produce the same findings and decision.

## Reports

Every completed scan writes `security/vrg/reports/<sha256>.json` with the full
finding list, versions, source metadata, reason, and duration. Reports are
immutable and atomic. `/vrg inspect` renders the same data for administrators,
and `/vrg report` emits the JSON document.

## Quarantine

Non-distributable content is copied into
`security/vrg/quarantine/<sha256>/` with its report and review metadata. VRG
never automatically deletes confirmed threats. Retention is bounded by
`vrg.quarantine-retention-days` (`-1` keeps entries indefinitely).

Review workflow:

1. `/vrg quarantine list` and `/vrg quarantine inspect <id>`.
2. `/vrg quarantine approve <id> <reason>` for non-confirmed findings.
3. `/vrg quarantine reject <id> <reason>` to record a final rejection.

Approval requires an actor and reason. It is refused for `MALICIOUS` content,
records the original report unchanged, writes an override report, and is
appended to the audit log. On restart, only prior manual approvals for
non-malicious content are restored.

## Audit log

`logs/vrg/security-audit.log` records intake, intake failures, queue saturation,
approvals, denials, distribution denial, manual reviews, rule reloads, and
startup/shutdown. Fields are sanitized to prevent log injection. The audit log is
append-only and is the permanent evidence for manual overrides.

## Cache

The in-memory cache is loaded from stored reports at startup. A report is used
only when all of these match the current runtime:

- content SHA-256 (the cache key),
- `SCANNER_VERSION`,
- `FONT_ANALYZER_VERSION`,
- threat-database version,
- `POLICY_VERSION`.

Corrupt or unreadable reports cause a rescan, never an approval. Manual approval
replaces the cached verdict with an override, but that override is still subject
to the same version checks; any scanner, analyzer, rule, or policy change makes
it stale and forces a fresh scan. The original report is preserved separately
from the override.
