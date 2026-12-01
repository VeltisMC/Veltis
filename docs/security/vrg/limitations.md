# Known limitations

VRG raises the cost of hostile resource packs substantially, but it is not a
formal proof of safety.

- Font analysis is bounded and independent, but a font format or CFF feature
  that the analyzer cannot fully validate is reported as `UNSUPPORTED` and
  quarantined under the default policy. It is not claimed to be clean.
- Heuristic detections are versioned and deterministic, not omniscient. A novel
  texture or metadata trick may be classified only `SUSPICIOUS`, which still
  blocks distribution by default.
- Zip and font bounds are configurable. Startup validation rejects clearly
  unsafe values, but an operator can still choose narrower or wider limits
  within the accepted ranges. Reports and audits record the versions in force.
- URL SSRF checks happen before connection and again on every redirect, and the
  socket connects to a validated resolved address rather than re-resolving the
  hostname. That prevents classic check/connect DNS rebinding, but a hostile
  resolver can still influence which address is validated. Keep
  `vrg.allow-private-urls=false` and use a controlled resolver in hostile
  environments.
- The distribution endpoint serves exact staged bytes over plain HTTP by
  default. Put TLS or an authenticated proxy in front of it if the network path
  to clients is untrusted. The packet hash still pins the bytes the client must
  verify.
- Manual approval is intentionally a break-glass path. It is available only for
  non-confirmed findings and is permanently audited; treat every approval as a
  security decision.
- No native acceleration is implemented. C11 work is deferred until Java
  profiling identifies a bottleneck; there is no C++ component.

## Reporting gaps

If you find a pack that bypasses VRG or causes an unbounded scan, keep the bytes
and open a security report with the SHA-256, scanner version, rule version, and
the report JSON. Do not delete quarantined confirmed threats.
