# Plugin and runtime integration

## Public plugin API

Integrations live in `org.veltismc.security.resourceguard.registry`:

- `PluginResourcePackApi.registerBytes(String pluginId, byte[] content)` — stage
  and scan an in-memory pack. The future completes with the content's SHA-256
  only when a distributable decision exists; otherwise it fails.
- `PluginResourcePackApi.registerFile(String pluginId, Path file)` — stage and
  scan a local file. The source path is never re-read after staging.
- `PluginResourcePackApi.distributionUrl(String sha256)` — return the
  VRG-controlled URL for an approved pack, or an empty `Optional`.

These are the only supported plugin entry points. The future result is a
SHA-256 identity, not a mutable path or a remote URL. All registration work runs
on the bounded scanner pool; bridge back to the server thread before touching
game state.

Plugins must not call `new VRGPackHttpServer(...)` or construct
`ApprovedResourcePack` values. The manager owns the distribution endpoint and
the approval registry.

## URL and configured-pack distribution

URL intake is deliberately not exposed as a general plugin API. Use the
server-owned paths instead:

- `VRGManager.registerConfiguredPack(url, packetId, sha1)` binds the
  server.properties pack to a packet id and hash before it is scanned.
- `VRGManager.requestDistribution(url, packetId, sha1, onApproved, onDenied)`
  defers a push until a current verdict and approval exist.

A denial completes that request. After an operator manually approves a
non-confirmed finding, call `requestDistribution` again; the cached override is
then used instead of re-scanning and re-denying the same bytes. Overrides stop
being valid as soon as a scanner, font-analyzer, rule, or policy version
changes.

The only URL handed to clients is the approved `distributionUrl()` on the local
VRG endpoint (`/vrg/packs/<sha256>`), and the SHA-1 in the packet is the hash of
those exact staged bytes. Sending a `ClientboundResourcePackPushPacket`
directly is caught by the final packet gate and dropped; using
`requestDistribution` gives the caller a denial reason and a traceable approval.

## Source labels

`PluginResourcePackApi` uses `PLUGIN` and `EXTENSION` internally. Other
intake paths use the matching `ResourcePackSource` value:

- `ADMIN_UPLOAD` for operator uploads,
- `LOCAL_FILE` for direct local paths,
- `CONFIG_PROPERTY` for server.properties packs,
- `URL_DOWNLOAD` for URL-sourced content,
- `CACHE` for restored cache entries,
- `DIRECTORY` for watched directories,
- `DISTRIBUTION` for deferred distribution requests,
- `REPLACEMENT` when content at an existing address changes.

The source and source ID are stored in the report and audit log. They are
metadata only; the verdict is always computed from the staged bytes.

## Patched Minecraft boundary

The Shulker patch `020-Resource-Guard-Integration.patch` wires reflective call
sites from patched NMS classes into `VRGBridge`:

1. `DedicatedServer.initServer` initializes VRG after the existing Veltis hook.
2. `MinecraftServer.stopServer` shuts VRG down.
3. `ServerConfigurationPacketListenerImpl` omits the configured-pack task until
   approval, avoiding stuck clients.
4. `ServerResourcePackConfigurationTask.start` rewrites URL/hash to the staged
   content and re-checks approval.
5. `ServerPackCommand.pushPack` and `Commands` route pushes/commands through the
   bridge, while `Connection.sendPacket` is the final gate for every outbound
   packet.

Patched classes use reflection via `VRGBridge`, never direct Veltis imports. A
vanilla-only classpath keeps working; a VRG initialization failure fails closed
for resource-pack packets.

## Java-only operation

No native library is required or loaded by VRG. The `vrg.native-acceleration`
setting is reserved for future profiling work and currently has no effect. Do
not ship a native scanner until the Java scanner has been profiled and the
native path has passed the same adversarial fixture suite.
