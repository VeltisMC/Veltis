# VeltisMC

**A performance-focused Minecraft server project.**

VeltisMC is an independently developed Minecraft server project focused on performance, extensibility, and a maintainable server architecture. The project aims to provide a foundation for server owners and developers who want to build reliable Minecraft server experiences.

- **Project:** [VeltisMC](https://www.veltismc.org)
- **Source code:** [GitHub](https://github.com/VeltisMC/Veltis)
- **Website:** [veltismc.org](https://www.veltismc.org)

> **Development status:** VeltisMC is under active development. Features, compatibility, and stability may vary between builds.

## Goals

- **Performance:** Identify and optimize server-side bottlenecks using profiling and reproducible benchmarks.
- **Extensibility:** Develop a clean, maintainable extension API for server developers.
- **Architecture:** Keep the codebase modular and make core systems easier to maintain.
- **Compatibility:** Evaluate compatibility with existing Minecraft server ecosystems where practical.
- **Reliability:** Prioritize correctness, predictable behavior, and testing alongside performance improvements.

## Getting Started

### Prerequisites

Check the repository's Gradle configuration for the exact required Java version and other build requirements.

You will need:

- Git
- JDK 26 to build and test (Minecraft 26.4 runtime requires Java 25+)
- The Gradle wrapper included in the repository

The configured Minecraft baseline is 26.4. The build resolves its official
version metadata and verifies downloaded artifacts against Mojang's checksums.

### Clone the Repository

```bash
git clone https://github.com/VeltisMC/Veltis.git
cd Veltis
```

### Build

```bash
./gradlew buildVeltisMC
```

If the build succeeds, check the repository's configured distribution and artifact directories for the generated server JAR.

To explicitly prepare the patched Minecraft runtime before packaging, run
`./gradlew prepareVeltisRuntime`.

### Optional native modules

The optional native layer uses independent C11 modules behind a stable C ABI
and Java's Foreign Function & Memory API. It is not required to build or start
the server; Java fallback remains available when a compatible native module is
not installed. The current native module is `transform`.

Native builds are separate from the ordinary Java build and require CMake 3.21+
and a C11 compiler:

```bash
./gradlew :veltis-native:buildNative
./gradlew :veltis-native:testNative
```

The loader identifies a module by name and ABI before use. If a checksum-verified
commit-pinned platform ZIP is available for the running server's exact build
and detected OS/CPU architecture, startup installs its verified module set into
`./native/<platform>/` and caches the ZIP under `./cache/native/`. The archive
SHA-256 must match the release manifest before anything is extracted; the
manifest and archives come from the same HTTPS GitHub Release. Missing,
unsupported, or invalid artifacts leave Java fallback in place. Native
publication requires no signing secret. Platform recognition does not itself
imply that a platform has a verified artifact.

See [`native/README.md`](native/README.md) for the module layout, build tasks,
ABI, and distribution format.

### Run

Use the launch command documented by the current repository version. The exact command and runtime requirements may change during development.

**Note:** Build success does not necessarily mean every feature is production-ready.

## Project Architecture

VeltisMC uses a modular Gradle-based codebase. Its modules and responsibilities should be understood from the current source tree and build configuration.

The project also uses the Shulker patch workflow for maintaining and applying source changes. When contributing, follow the existing workflow rather than editing generated or patched sources in a way that bypasses it.

## Performance and Benchmarking

Performance work should be guided by measurements rather than assumptions.

When evaluating an optimization, consider:

- Server tick duration and tail latency
- CPU and memory usage
- Allocation and garbage-collection overhead
- Behavior under different player and entity loads
- Correctness under concurrent execution, where applicable

Benchmark results should include the test environment, workload, methodology, and comparison baseline. No performance advantage should be assumed without reproducible evidence.

## Compatibility

Minecraft version support and compatibility with third-party server extensions are dependent on the specific VeltisMC build.

Consult the repository's current build configuration, release information, and documentation before deploying a build or migrating an existing server.

Do not assume that an extension written for another server implementation will work without an explicitly supported compatibility layer.

## Releases

Every published GitHub Release carries a `manifest.json` describing the build:
version, channel, commit, Minecraft version, Java requirements, and every
artifact with its URL, size and SHA-256. The newest stable release is served at
`https://github.com/VeltisMC/Veltis/releases/latest/download/manifest.json`
(other channels are prereleases and never appear there; the endpoint 404s until
the first stable release exists).

See [`docs/release-manifest.md`](docs/release-manifest.md) for the schema, the
publication pipeline, and how to validate a manifest
(`.github/scripts/release-manifest-selftest.sh`).

## Contributing

Contributions, bug reports, testing, and technical feedback are welcome.

Before submitting a change:

1. Review the existing architecture and coding conventions.
2. Keep changes focused and avoid unrelated modifications.
3. Preserve existing gameplay behavior unless a change is explicitly intended.
4. Add or update tests where appropriate.
5. Run the relevant build and tests.
6. Document meaningful architectural changes and performance claims.
7. Submit a pull request describing the problem, implementation, and validation.

For performance-sensitive changes, include benchmark evidence whenever possible.

## Bug Reports

When reporting a bug, include:

- VeltisMC build or commit
- Minecraft version
- Java version
- Operating system
- Steps to reproduce the issue
- Relevant logs, stack traces, or profiling results
- Expected behavior and actual behavior

Avoid sharing server credentials, access tokens, or other sensitive information in public reports.

## License

See the repository's `LICENSE` file for the applicable license and redistribution terms.

## Links

- **Website:** https://www.veltismc.org
- **GitHub repository:** https://github.com/VeltisMC/Veltis

## Credits

VeltisMC acknowledges the developers and contributors
whose work has helped the project.

See [Credits](CREDITS.md) for acknowledgements and
third-party project credits.

---

*VeltisMC is an independent development project. Verify the current repository documentation before using development builds in production.*
