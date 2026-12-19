import groovy.json.JsonSlurper
import org.gradle.api.tasks.PathSensitivity
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.util.GradleVersion
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

plugins {
    java
    idea
}

val asmVersion = "9.10.1"

subprojects {
    configurations.all {
        resolutionStrategy {
            force(
                "org.ow2.asm:asm:$asmVersion",
                "org.ow2.asm:asm-commons:$asmVersion",
                "org.ow2.asm:asm-tree:$asmVersion",
                "org.ow2.asm:asm-analysis:$asmVersion",
                "org.ow2.asm:asm-util:$asmVersion"
            )
        }
    }
}

group = "org.veltismc"
version = "1.0.0-SNAPSHOT"

// ---------------------------------------------------------------------------
// Minecraft pipeline configuration
//
// The development cache lives at minecraft/<minecraftVersion>/, laid out by
// :patcher's VeltisWorkspace: the pristine decompile gets its own tree at
// minecraft/<version>/ — the only directory the decompile step writes, and the
// one a contributor reads as minecraft/<version>/net/minecraft/... — and
// everything else the pipeline produces sits in the workspace beside it at
// minecraft/workspace/<version>/. There are no temporary or per-run
// directories anywhere: every step reads and writes fixed, named locations,
// and the whole tree is git-ignored and outside `build/`, so neither
// `./gradlew clean` nor an IDE's blanket build/ exclusion can hide the
// workspace from the toolchain that reads it.
//
// A server installation uses a different layout (Vanilla/<v> and Veltis/<v>
// beside the server, with its work tree in the system temporary directory);
// this is the contributor's one.
// ---------------------------------------------------------------------------
val minecraftVersion = providers.gradleProperty("minecraftVersion")
    .orElse("26.4.1").get()

// ---------------------------------------------------------------------------
// Release channel
//
// The authoritative value lives in gradle.properties (channel=pre-alpha). Use
// -Pchannel=release on the command line to override it for one run. Validated
// against the known channel names so a typo fails the configuration phase
// rather than silently publishing under an invented name. `release` is the
// official channel; the retired `nightly` name is gone and `stable` survives
// only as a read-time alias for `release` on the website, never as a build
// channel.
// ---------------------------------------------------------------------------
val channel = providers.gradleProperty("channel")
    .orElse("pre-alpha")
    .get()
    .also { ch ->
        val validChannels = setOf("pre-alpha", "alpha", "beta", "release")
        require(ch in validChannels) {
            "Invalid release channel '$ch'. Supported values: ${validChannels.joinToString()}"
        }
    }

// ---------------------------------------------------------------------------
// Git commit identifier
//
// Resolution order:
//   1. GITHUB_SHA environment variable — set by GitHub Actions for every
//      workflow run and identifies the exact checked-out revision.
//   2. `git rev-parse HEAD` — reliable for local builds and for CI systems
//      that do not set GITHUB_SHA.
//
// Both paths validate the result as a full 40-character lowercase hex string
// before deriving the 7-character short form. If neither path produces a valid
// SHA the task configuration fails with a clear message rather than silently
// fabricating a commit identifier.
// ---------------------------------------------------------------------------
val gitSha: String by lazy {
    val envSha = System.getenv("GITHUB_SHA")?.trim()
    val candidate = if (!envSha.isNullOrEmpty()) {
        envSha
    } else {
        try {
            val proc = ProcessBuilder("git", "rev-parse", "HEAD")
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader().readText().trim()
            proc.waitFor()
            output
        } catch (e: Exception) {
            throw GradleException(
                "Cannot resolve the Git commit SHA.\n" +
                "  Tried: git rev-parse HEAD (failed: ${e.message})\n" +
                "  Fix: run this build inside a Git repository, or set GITHUB_SHA.",
                e
            )
        }
    }
    val fullShaPattern = Regex("^[0-9a-fA-F]{40}$")
    if (!fullShaPattern.matches(candidate)) {
        throw GradleException(
            "Resolved commit identifier '$candidate' is not a valid full Git SHA.\n" +
            "  A full SHA must be exactly 40 hexadecimal characters.\n" +
            "  If GITHUB_SHA is set, verify it contains the full commit hash,\n" +
            "  not a branch name or abbreviated ref."
        )
    }
    candidate.lowercase()
}
val shortSha: String by lazy { gitSha.take(7) }

// ---------------------------------------------------------------------------
// Final artifact names
//
// Two names, deliberately different, for two different consumers:
//
//   * the local distribution is always `build/distributions/veltis.jar`. It is
//     a constant: a script that starts a server, the website README and an
//     operator's notes must not have to know the channel or the commit, and the
//     same path has to serve a pre-alpha, a beta and a release build.
//
//   * the GitHub Actions upload is `Veltis <MinecraftVersion> <Channel>
//     <7-char-SHA>.jar`. Spaces are intentional and required; do not
//     substitute underscores/hyphens. This is the name a person sees on the
//     release page and in the website's download button.
//
// Both name the same bytes: CI renames `veltis.jar` to the release name when it
// publishes, so neither the build nor the website has to guess the other's
// convention. The release name is a provider (and so is the commit) so a task
// that does not need the SHA never resolves Git: `./gradlew help` still works on
// a source tree with no history.
// ---------------------------------------------------------------------------
val distributionArtifactName = "veltis.jar"

fun releaseArtifactName(): String = "Veltis $minecraftVersion $channel $shortSha.jar"

/**
 * The name a GitHub release actually stores the uploaded jar under.
 *
 * <p>A release never keeps the exact name it is handed: the platform normalizes
 * every uploaded asset's file name by replacing each run of characters outside
 * `[A-Za-z0-9_+@-]` with a dot and trimming the result, so
 * `Veltis 26.4 pre-alpha aaa8824.jar` is stored and served as
 * `Veltis.26.4.pre-alpha.aaa8824.jar`. `gh release upload` does not change this:
 * it mirrors the same rule only so `--clobber` can recognize an asset it has
 * already uploaded.
 *
 * <p>That is why the metadata carries this in addition to
 * the spaced name. The spaced name is the release title and the human-facing
 * form; this is the file the release holds and the one the durable download URL
 * points at. A workflow that verified the spaced name would fail with the asset
 * uploaded, because no release can hold it.
 */
fun githubAssetName(releaseName: String): String = releaseName
    .replace(Regex("[^A-Za-z0-9_+@-]+"), ".")
    .replace(Regex("\\.{2,}"), ".")
    .trim('.')
    .ifEmpty { "veltis.jar" }

/** The local distributable: one constant path, whatever the channel or commit. */
val distributionArtifactFile: Provider<RegularFile> =
    layout.buildDirectory.file("distributions/$distributionArtifactName")

/**
 * The name CI uploads under, as a provider. Resolving it resolves the commit,
 * which is why nothing at configuration time calls it.
 */
val releaseArtifactFileName: Provider<String> = providers.provider { releaseArtifactName() }

/** The name GitHub stores the release asset under; derived from the name above. */
val releaseAssetFileName: Provider<String> = providers.provider {
    githubAssetName(releaseArtifactName())
}

/**
 * The one GitHub Release tag this build publishes under.
 *
 * The server JAR and every native platform archive are assets of the same
 * release: the runtime reads this tag from the JAR's own embedded metadata and
 * resolves it against the release API, so a server can only ever install
 * modules built from its exact commit. The workflow reads the value from
 * `build-metadata.json` instead of rebuilding it, which keeps the release tag,
 * the native archives and the embedded metadata from drifting apart.
 */
val releaseTag: String by lazy { "veltis-$channel-$minecraftVersion-$shortSha" }

/** The build's machine-readable description; the website's input. */
val buildMetadataFile = layout.buildDirectory.file("metadata/build-metadata.json")

/**
 * The build identity the running server reads from its own JAR.
 *
 * <p>`META-INF/veltis/` is the only resource prefix the distributable packs
 * from `generated-resources`, so the file has to live there: a root-level
 * resource would be dropped by the jar's allowlist and the server would report
 * that it has no build metadata at all.
 */
val embeddedBuildInfoFile =
    layout.buildDirectory.file("generated-resources/META-INF/veltis/build-info.json")

/**
 * Serializes a value as a JSON string literal.
 *
 * <p>The metadata file is parsed by release tooling, so it is assembled with
 * this rather than `"...\"$value\"..."`: a quote or backslash in a value would
 * otherwise produce a file no parser accepts.
 */
fun jsonString(value: String): String = buildString {
    append('"')
    for (c in value) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }
    append('"')
}

/**
 * How many targets the patcher applies in parallel. One target is one task, so
 * a patch set with fewer targets than workers simply uses fewer threads. Bounded
 * on purpose: the pool is sized from this, never from the machine, so a build
 * behaves the same on a laptop and on CI.
 */
val patchWorkers = providers.gradleProperty("patchWorkers")
    .map { it.toInt() }
    .orElse(maxOf(1, Runtime.getRuntime().availableProcessors() - 1))
    .get()

val workspaceDir = layout.projectDirectory.dir("minecraft/workspace/$minecraftVersion")
val vanillaDir = workspaceDir.dir("vanilla")
val metadataDir = workspaceDir.dir("metadata")
val librariesDir = workspaceDir.dir("libraries")
// Beside the workspace, not inside it: the pristine decompile is the tree only
// the decompile step writes, and separating it keeps Gradle's snapshot of it
// meaningful (a rebuild under classes/ must not look like a change to the
// baseline every patch applies to). It is also the path a contributor reads —
// minecraft/<version>/net/minecraft/... — and the source root the IDE attaches
// to the Minecraft library.
val sourceDir = layout.projectDirectory.dir("minecraft/$minecraftVersion")
val patchedDir = workspaceDir.dir("patched")
val classesDir = workspaceDir.dir("classes")
val resourcesDir = workspaceDir.dir("resources")
val buildStateDir = workspaceDir.dir("build")
// The exploded mirror of the patch set's payload directory: the same deltas and
// resources the container carries, as plain files under the names the index
// uses. A generated view of one run's output, declared as an output of the task
// that writes it so a clean build knows it exists.
val runtimePatchesDir = workspaceDir.dir("runtime-patches")
val patchesDir = layout.projectDirectory.dir("server/Shulker")

val vanillaServerJar = vanillaDir.file("server.jar")
val vanillaClassesJar = vanillaDir.file("server-classes.jar")
val widenedServerJar = vanillaDir.file("server-widened.jar")
/**
 * The patched runtime artifact, at the path {@code VeltisWorkspace}'s
 * development layout gives it. Vanilla plus the Veltis bytecode patches, one
 * complete class set: the same jar `VeltisRuntime.classpath` puts first on the
 * live server's classpath, and the same one this build hands javac and the IDE,
 * so there is never a question of which copy of a class wins.
 */
val veltisServerJar = workspaceDir.file("veltis-server.jar")
val versionMetadataFile = metadataDir.file("version.json")
val libraryCoordinatesFile = metadataDir.file("libraries.txt")
val patchTargetsFile = buildStateDir.file("patch-targets.txt")
val runtimeMarkerFile = workspaceDir.file(".runtime-marker")
/**
 * Where the generated bytecode patch set lands inside the launcher jar.
 *
 * <p>One patch set per Minecraft version, named after the version, so a jar can
 * carry every version it was ever built for and `java -jar veltismc.jar
 * --version 26.4` either finds its patch set or says precisely which one it
 * looked for.
 */
val generatedPatchFile = layout.buildDirectory
    .file("generated-resources/META-INF/veltis/patches/$minecraftVersion.zip")
val packagedVersionFile = layout.buildDirectory
    .file("generated-resources/META-INF/veltis/minecraft-version.txt")
val packagedJavaVersionFile = layout.buildDirectory
    .file("generated-resources/META-INF/veltis/java-version.txt")

// ---------------------------------------------------------------------------
// Java compatibility
//
// Two separate numbers, and keeping them apart is the whole change:
//
//   * the *toolchain* is the JDK the build compiles with, kept at 26 so a
//     contributor's existing setup keeps working;
//   * the *class-file release* is the bytecode every module and every patched
//     Minecraft class is written as, and it is the minimum JVM the packaged
//     server will load on.
//
// Minecraft 26.4's own classes are class-file version 69 (Java 25) and its
// version document declares `javaVersion.majorVersion = 25`, so 25 is the floor
// the rest of the system must match. `javac --release 25` on a JDK 26 produces
// exactly that, which is what lets one build serve both Java 25 and Java 26.
//
// The value is read from the resolved metadata when it is available and falls
// back to 25 for a fresh checkout; `-PveltisJavaRelease=` overrides it for
// experiments and `-PveltisToolchainVersion=` moves the build JDK.
// ---------------------------------------------------------------------------
fun minecraftMetadataJavaRelease(): Int {
    val file = metadataDir.file("version.json").asFile
    if (!file.isFile) return 25
    return try {
        val match = Regex("\"javaVersion\"\\s*:\\s*\\{[^}]*\"majorVersion\"\\s*:\\s*(\\d+)")
            .find(file.readText(Charsets.UTF_8))
        match?.groupValues?.get(1)?.toIntOrNull() ?: 25
    } catch (e: Exception) {
        25
    }
}

val veltisJavaRelease: Int = providers.gradleProperty("veltisJavaRelease")
    .map { it.toInt() }
    .orElse(minecraftMetadataJavaRelease())
    .get()

val veltisToolchain: Int = providers.gradleProperty("veltisToolchainVersion")
    .map { it.toInt() }
    .orElse(26)
    .get()

/**
 * How many files of one category the patch set addresses, read from the manifest
 * the patcher writes. Used only in a build log line.
 */
fun patchTargetCount(category: String): Int {
    val manifest = patchTargetsFile.asFile
    if (!manifest.isFile) return 0
    return manifest.readLines().count { it.startsWith("$category\t") }
}

val pipelineClasspath by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

allprojects {
    group = rootProject.group
    version = rootProject.version
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "java-library")
    apply(plugin = "idea")

    java.toolchain.languageVersion.set(JavaLanguageVersion.of(veltisToolchain))

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.release.set(veltisJavaRelease)
    }

    idea {
        module {
            // The workspace is deliberately NOT excluded here. It holds the
            // directory the `minecraft` source set points at, and excluding a
            // source root is exactly how this ended up needing a manual "Mark
            // Directory as Sources Root" in every checkout. Excluding the
            // directory a source set declares makes the IDE disagree with Gradle
            // about what is source, and the IDE is the one that loses.
            //
            // What is excluded are the parts of a submodule's build output that
            // are inputs or byproducts rather than code: the verified jars, the
            // pristine decompile that patching copies, and the library tree.
            // None of them should be indexed, and indexing them is what made an
            // IDE import take minutes. `patched/` and `classes/` are left alone
            // because those are the files a contributor actually opens.
            excludeDirs = excludeDirs + setOf(file(".gradle"), file("build"))
        }
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }

    repositories {
        maven {
            url = uri("https://repo1.maven.org/maven2/")
            content { includeGroup("org.vineflower") }
        }
        mavenCentral()
        maven("https://libraries.minecraft.net/")
        maven("https://maven.fabricmc.net/")
        maven("https://repo.spongepowered.org/repository/maven-public/")
        maven("https://jitpack.io")
    }

    dependencies {
        testImplementation(platform("org.junit:junit-bom:5.12.1"))
        testImplementation("org.junit.jupiter:junit-jupiter")
        testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    }
}

repositories {
    maven {
        url = uri("https://repo1.maven.org/maven2/")
        content { includeGroup("org.vineflower") }
    }
    mavenCentral()
    maven("https://libraries.minecraft.net/")
    maven("https://maven.fabricmc.net/")
}

dependencies {
    // The decompiler the pipeline runs to produce `source/`. Named here rather
    // than exported by `:patcher`: that module declares Vineflower
    // `compileOnly`, so it cannot reach a runtime classpath, an installed jar or
    // `libraries/` — and this is the one classpath that actually needs it.
    // Removing it here breaks `decompileMinecraft` (and therefore `applyPatches`)
    // with a `NoClassDefFoundError` on first use of the marker's options.
    pipelineClasspath("org.vineflower:vineflower:1.12.0")
}

tasks.jar {
    manifest {
        attributes(
            "Main-Class" to "org.veltismc.launcher.VeltisLauncher"
        )
    }
}

// Pipeline entrypoints execute engine code compiled for the toolchain release,
// so they must run on a matching JVM rather than Gradle's own. The toolchain and
// the bytecode release are independent: this JVM compiles `--release
// $veltisJavaRelease` output for the server while itself running on JDK
// $veltisToolchain.
val pipelineLauncher = javaToolchains.launcherFor {
    languageVersion = JavaLanguageVersion.of(veltisToolchain)
}
java.toolchain.languageVersion.set(JavaLanguageVersion.of(veltisToolchain))

// ---------------------------------------------------------------------------
// The `minecraft` source set
//
// A real Gradle source set rather than an `idea { module { sourceDirs } }`
// edit, which is what made IntelliJ require a manual "Mark Sources Root" and
// go stale the moment the version changed. The source root is declared
// unconditionally, so an IDE opened before the first pipeline run still has the
// right folder registered; it simply stays empty until the pipeline fills it.
//
// The compile task is scoped to the files the patch set actually addresses
// rather than the whole tree. Decompiling Minecraft does not produce sources
// that compile wholesale, and compiling all ~15 000 of them to discover that is
// not useful. Unpatched classes come from the widened server jar at runtime, so
// the compiled output is exactly the delta the patches introduce.
// ---------------------------------------------------------------------------
val minecraft by sourceSets.creating {
    java.setSrcDirs(listOf(patchedDir.asFile))
    resources.setSrcDirs(emptyList<File>())
    // A real classpath. The empty `files()` this replaces is the other half of
    // the IntelliJ problem: with no classpath, every reference from a patched
    // file into Minecraft, into VeltisMC's own modules, or into a library is
    // unresolvable, so autocomplete and Ctrl+Click could not work however the
    // source root was marked.
    compileClasspath = minecraftSourceSetClasspath
}

// The IDE half of that same declaration.
//
// A contributor who imports this directory as a Gradle project gets the source
// root from the model above and needs to do nothing. `gradlew idea` is the
// other way in, and it writes .iml files directly: Gradle's Idea plugin fills
// those from the main and test source sets only, so without the sourceDirs line
// below the root module it emits would carry no source roots at all and the
// legacy import would be blind to MinecraftServer, Level, Entity and Commands.
// The folder is read back out of the source set rather than written here, so
// there is still one declaration of where the patched tree lives and the
// version in it cannot go stale.
//
// Minecraft itself arrives as a library, not as project source: classes from
// the pipeline's compiled output and verified baseline, sources from the
// pristine decompile at minecraft/<version>. Gradle's Idea plugin already
// emits file dependencies as classpath libraries, but a file dependency has no
// concept of sources — so the source attachment for those that carry Minecraft
// is declared here, and Ctrl+Click opens decompiled source instead of a
// FernFlower view of a class file. The whole tree lives under minecraft/,
// outside build/, so neither the blanket build/ exclusion nor a clean can hide
// it from the IDE.
idea {
    module {
        excludeDirs = excludeDirs + setOf(file("build"), file(".gradle"))
        sourceDirs = sourceDirs + minecraft.allSource.sourceDirectories.files
        iml {
            withXml(Action<org.gradle.api.XmlProvider> {
                val module = asElement()
                val document = module.ownerDocument
                // `.iml` regeneration merges with what is already on disk, so
                // re-running `gradlew idea` must not append this library a
                // second (third, ...) time: the guard makes the whole line
                // idempotent.
                // The name is ASCII on purpose: the .iml writer normalises the
                // em-dash, and a guard that compared the un-normalised string
                // would never recognise the entry a previous run wrote.
                val libraryName = "Minecraft $minecraftVersion - Veltis Patched"
                val alreadyDeclared = document.getElementsByTagName("library")
                    .let { libs -> (0 until libs.length).any { i ->
                        (libs.item(i) as? org.w3c.dom.Element)
                            ?.getAttribute("name") == libraryName } }
                if (!alreadyDeclared) {
                    val entry = document.createElement("orderEntry")
                    entry.setAttribute("type", "module-library")
                    val library = document.createElement("library")
                    library.setAttribute("name", libraryName)
                    library.appendChild(rootsElement(document, "CLASSES", minecraftLibraryClasses()))
                    library.appendChild(document.createElement("JAVADOC"))
                    // Only the pristine decompile: patched/ is this module's own source
                    // root, and a file that is both a module source and a library source
                    // is indexed twice for no gain. Unpatched classes — the ones not in
                    // patched/ — resolve through here.
                    library.appendChild(rootsElement(document, "SOURCES",
                        listOf(sourceDir.asFile)))
                    entry.appendChild(library)
                    module.appendChild(entry)
                }
            })
        }
    }
}

/**
 * A `<CLASSES>`/`<SOURCES>` element holding one `<root>` per file, in the .iml
 * URL form (`file://…` for a directory, `jar://…!/` for an archive).
 */
fun rootsElement(document: org.w3c.dom.Document, tag: String, files: List<File>): org.w3c.dom.Element {
    val element = document.createElement(tag)
    for (file in files) {
        val root = document.createElement("root")
        val path = file.invariantSeparatorsPath
        root.setAttribute("url", if (file.isDirectory) "file://$path" else "jar://$path!/")
        element.appendChild(root)
    }
    return element
}

/**
 * Every class root Minecraft resolves from in the IDE: the patched runtime
 * artifact (vanilla plus the Veltis bytecode patches — the same jar the server
 * runs and javac compiles against) and Mojang's declared libraries — the same
 * entries `VeltisRuntime.classpath` builds for the live server, minus this
 * process's own jar.
 *
 * <p>No directory of loose class files and no separate vanilla jar: a second
 * copy of a class on the library's root list is how "which one wins" becomes a
 * question that has to be answered at all, and the artifact is complete.
 */
fun minecraftLibraryClasses(): List<File> {
    val jars = librariesDir.asFile.walkTopDown()
        .filter { it.isFile && it.extension == "jar" }
        .toList()
    return listOf(veltisServerJar.asFile) + jars
}

/**
 * The files the patcher recorded as addressed, read from the manifest it wrote.
 *
 * <p>Deriving this from a file the engine produces — instead of re-parsing patch
 * text inside a Gradle script — keeps a single implementation of "which files
 * are patched". The file is written before patching starts, so it exists even if
 * a run fails.
 */
fun patchTargets(category: String): FileCollection = files(provider {
    val manifest = patchTargetsFile.asFile
    if (!manifest.isFile) {
        return@provider emptyList<File>()
    }
    val prefix = "$category\t"
    // Distinct(): two patches on one file list it twice, and handing javac the
    // same compilation unit twice is an error, not a no-op.
    manifest.readLines()
        .filter { it.startsWith(prefix) }
        .map { it.removePrefix(prefix) }
        .distinct()
        .map { patchedDir.asFile.resolve(it.replace('/', File.separatorChar)) }
        .filter { it.isFile }
})

/**
 * The classpath :server compiles against.
 *
 * <p>Two kinds of entry, in this order: the patched runtime artifact and
 * Mojang's declared libraries. It is exactly `VeltisRuntime.classpath` for the
 * live server minus this process's own jar, so a class that resolves here
 * resolves there too — javac sees the definition the runtime loads, never a
 * baseline copy of it. The artifact is complete (vanilla with the Veltis
 * bytecode patches applied), so a patched class appears once and there is no
 * "which entry wins" question to answer.
 *
 * <p>The artifact is the <em>unwidened</em> runtime. The development pipeline
 * widens roughly seven thousand vanilla classes so its own decompiled sources
 * can be recompiled over them, and shipping that widened jar is exactly what
 * the bytecode patch set exists to avoid. Compiling :server against it would
 * let javac accept a reference the unwidened runtime cannot resolve, and the
 * failure would then surface on an operator's machine as an IllegalAccessError
 * instead of as a build error here. The compiler is the cheapest guard
 * available: it is already running, it reports the file and the line, and it
 * cannot be bypassed by a configuration mistake. The widened jar stays on
 * {@code minecraftSourceSetClasspath}, where the decompiled sources need it
 * and where nothing outside the pipeline looks at it.
 *
 * <p>Produced by {@code prepareVeltisRuntime}, which is why :server depends on
 * that task rather than on the individual pipeline steps: the runtime is the
 * artifact, and the per-stage tasks are how a developer produces it, not a
 * separate contract this build has to re-derive.
 */
val minecraftCompileClasspath: FileCollection = files(
    veltisServerJar,
    fileTree(librariesDir) { include("**/*.jar") },
)

/**
 * What the `minecraft` source set resolves against.
 *
 * <p>Minecraft's own classes, plus the VeltisMC modules the patched sources call.
 * The empty classpath this replaces was the other half of the IntelliJ problem:
 * with no classpath at all, every reference from a patched file into Minecraft or
 * into VeltisMC's own code was unresolvable, so autocomplete and Ctrl+Click could
 * not work however the source root had been marked.
 *
 * <p>Deliberately excludes {@code classesDir}. A compilation unit must not resolve
 * against its own previous output, and including it would also make this task
 * depend on a directory the engine owns. The widened jar supplies every Minecraft
 * class, which is all javac needs.
 */
val minecraftSourceSetClasspath: FileCollection =
    files(widenedServerJar, fileTree(librariesDir) { include("**/*.jar") })

// The server module — the NMS entrypoint, the Veltis framework and the world
// engine in one jar — is the only thing outside the pipeline that compiles
// against Minecraft internals.
project(":server") {
    dependencies {
        implementation(files(rootProject.files(minecraftCompileClasspath)))
    }
    idea {
        module {
            // Gradle's Idea plugin already turns the file dependencies above into
            // classpath libraries, but a file dependency has no concept of
            // sources: Ctrl+Click on ServerLevel would open a FernFlower view of
            // a class file instead of the file being edited. Attach the patched
            // tree first — it holds the classes the patch set addresses, and it
            // is where the patched definitions of everything else live too — and
            // the pristine decompile behind it. Only to the entries that
            // actually carry Minecraft's classes: the library jars are somebody
            // else's code, and pointing their sources at the decompile would
            // open the wrong file for a right click.
            iml {
                withXml(Action<org.gradle.api.XmlProvider> {
                    val module = asElement()
                    val document = module.ownerDocument
                    val entries = module.getElementsByTagName("orderEntry")
                    for (i in 0 until entries.length) {
                        val entry = entries.item(i) as? org.w3c.dom.Element ?: continue
                        if (entry.getAttribute("type") != "module-library") continue
                        val classes = entry.getElementsByTagName("CLASSES")
                        if (classes.length == 0) continue
                        val urls = mutableListOf<String>()
                        val roots = classes.item(0).childNodes
                        for (j in 0 until roots.length) {
                            val node = roots.item(j) as? org.w3c.dom.Element ?: continue
                            if (node.tagName == "root") urls += node.getAttribute("url")
                        }
                        val carriesMinecraft = urls.any { url ->
                            // The .iml URL form for a jar is `jar://…!/`, so an
                            // archive is matched by its file name, not by where
                            // it ends.
                            (url.endsWith("/classes")
                                || url.contains("/vanilla/")
                                || url.contains("/veltis-server.jar"))
                                && url.contains("/minecraft/")
                        }
                        if (!carriesMinecraft) continue
                        val sources = entry.getElementsByTagName("SOURCES")
                        if (sources.length > 0) {
                            // In the .iml an orderEntry's CLASSES/JAVADOC/SOURCES
                            // live under its inner <library>, so the replacement
                            // has to happen there, not on the orderEntry.
                            val oldSources = sources.item(0) as? org.w3c.dom.Element ?: continue
                            val library = oldSources.parentNode as? org.w3c.dom.Element
                            if (library != null) {
                                library.replaceChild(
                                    rootsElement(document, "SOURCES",
                                        listOf(patchedDir.asFile, sourceDir.asFile)),
                                    oldSources,
                                )
                            }
                        }
                    }
                })
            }
        }
    }
    tasks.named("compileJava") {
        // The runtime must exist before javac runs: the patched classes it
        // compiles against are its output.
        dependsOn(":prepareVeltisRuntime")
    }
    tasks.withType<Test>().configureEach {
        // The NMS integration tests load real Minecraft classes. Prepending the
        // dev-visible classes and the widened jar keeps them running against
        // the same patched classes javac and the IDE see, ahead of the packaged
        // artifact, and keeps every `net.minecraft.*` class unsigned: the
        // compile classpath carries the unsigned runtime artifact now, but the
        // prepend is what guarantees no test can ever pull a class from a jar
        // whose signature disagrees with another entry's. Compile classpaths
        // are deliberately untouched: :server must keep compiling against the
        // unwidened runtime so access errors stay build errors.
        classpath = files(classesDir, widenedServerJar, this.classpath)
    }
    tasks.withType<Test>().configureEach {
        // `-PveltisBench` runs the low-resource engine benchmark in the shape of
        // the deployment it exists for: one visible core (the JVM sizes its
        // container-aware pools and worker ceiling from this) and a two-gigabyte
        // heap (the pool ceilings are a fraction of it). Off by default so a
        // normal build never pays the heap or the time.
        if (providers.gradleProperty("veltisBench").isPresent) {
            maxHeapSize = "2g"
            jvmArgs("-XX:ActiveProcessorCount=1", "-Dveltis.bench=true")
            systemProperty(
                "veltis.bench.config",
                providers.gradleProperty("veltisBenchConfig").getOrElse("resource"),
            )
        }
        // `-PveltisBenchGrid=4` scales the redstone benchmark's per-cluster ring
        // grid (default 2 = 4 rings/cluster).
        providers.gradleProperty("veltisBenchGrid").orNull?.let { value ->
            systemProperty("veltis.bench.grid", value)
        }
    }
    tasks.withType<Test>().configureEach {
        // `-PveltisParallelRedstone=false|true` forwards the redstone parallelism
        // toggle to tests that fork a server child (the redstone benchmark passes
        // it on to the child verbatim).
        providers.gradleProperty("veltisParallelRedstone").orNull?.let { value ->
            systemProperty("veltis.parallelRedstone", value)
        }
        // Same story for the worker ceiling and the stats interval: the benchmark
        // forwards both to its forked child so serial/1-worker/N-worker runs are
        // configurable from the Gradle command line.
        providers.gradleProperty("veltisParallelRedstoneThreads").orNull?.let { value ->
            systemProperty("veltis.parallelRedstoneThreads", value)
        }
        providers.gradleProperty("veltisParallelRedstoneStats").orNull?.let { value ->
            systemProperty("veltis.parallelRedstoneStats", value)
        }
    }
}

/**
 * Compiles the patched Minecraft sources.
 *
 * <p>Kept alongside `prepareVeltisRuntime`, which compiles the same files through
 * `javax.tools`. This task exists for the IDE and for a developer who wants to
 * step through patched code with a debugger attached to a Gradle-compiled class
 * file; the production path is the engine's in-process compiler, so there is
 * exactly one compile on `buildVeltisMC`.
 *
 * <p>Output goes to this source set's own directory rather than to the runtime's
 * {@code classes/}. The engine owns that one; two tasks writing it would be
 * either an ordering hazard or a Gradle validation failure, and the only thing
 * gained by sharing it is a second copy of the same class files.
 *
 * <p>Only the patched .java files reach javac. Decompiling Minecraft does not
 * produce sources that compile wholesale — 111 of them still contain Vineflower's
 * `<unrepresentable>` placeholder — and compiling all ~15 000 to discover that
 * buries the real errors in noise. Unpatched classes come from the widened jar,
 * so this task's output is exactly the delta the patches introduce.
 */
tasks.named<JavaCompile>("compileMinecraftJava") {
    description = "Compiles the patched Minecraft sources (IDE path)"
    group = "minecraft"
    setSource(patchTargets("code"))
    classpath = minecraftSourceSetClasspath
    options.release.set(veltisJavaRelease)
    options.encoding = "UTF-8"
    dependsOn(":applyVeltisPatches", ":widenServerJarAccess", ":downloadLibraries")
}

// The patched sources are VeltisMC's code as much as Mojang's — patch 016 calls
// VeltisBootstrap from inside DedicatedServer. A project dependency rather than a
// loose class directory, because that is what gives an IDE source-level
// navigation: Ctrl+Click on VeltisBootstrap opens VeltisBootstrap.java instead of
// a decompiled view of a class file.
dependencies {
    "pipelineClasspath"(project(":patcher"))
    add("minecraftCompileOnly", project(":server"))
    // A declared output of prepareVeltisRuntime: the engine compiles the same
    // sources this source set does, and the IDE must not see a half-built one.
    tasks.named("compileMinecraftJava") {
        dependsOn(":prepareVeltisRuntime")
    }
}

// Data and module patches address resources, not code. Only the delta is copied:
// the vanilla jar already carries Minecraft's own resources, and copying them
// again would be a second set of identical bytes that could win over a patched
// one purely on classpath order. `VeltisRuntime.copyResourceDelta` does the same
// thing at runtime, so the two produce the same tree.
val processMinecraftResources = tasks.named<ProcessResources>("processMinecraftResources") {
    group = "minecraft"
    description = "Copies the resources the data and module patches changed"
    from(patchTargets("data"))
    from(patchTargets("modules"))
    destinationDir = resourcesDir.asFile
    dependsOn(":applyVeltisPatches")
}

// ---------------------------------------------------------------------------
// Generated resources packaged into the launcher jar
//
// Two small generated files, both derived from settings that already exist, and
// both generated by the engine rather than by string formatting in a build
// script. They are what lets a single jar be both the launcher and the patch
// distribution.
// ---------------------------------------------------------------------------

/**
 * Records the Minecraft version this jar was built for.
 *
 * <p>So `java -jar veltismc.jar` with no flags has a version to build against,
 * without a constant in launcher source that could drift from the build. A
 * version bump stays a one-line `gradle.properties` change.
 */
val writePackagedVersion by tasks.registering {
    group = "minecraft"
    description = "Records the Minecraft version the launcher jar defaults to"
    val target = packagedVersionFile
    inputs.property("minecraftVersion", minecraftVersion)
    outputs.file(target).withPropertyName("packagedVersion")
    doLast {
        val file = target.get().asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            # Generated by the VeltisMC build. The version java -jar veltismc.jar
            # builds for when --version is not given.
            $minecraftVersion
            """.trimIndent() + "\n"
        )
    }
}

/**
 * Records the minimum Java release the packaged server runs on.
 *
 * <p>Written from the same {@code veltisJavaRelease} the compiler targets, so
 * the runtime version guard the launcher executes and the class files it is
 * about to load are guaranteed to agree. The guard is compiled to Java 8 so it
 * can run on a JVM too old to load anything else in the jar, and it reads this
 * file rather than carrying a constant that could drift.
 */
val writePackagedJavaVersion by tasks.registering {
    group = "minecraft"
    description = "Records the minimum Java release the packaged server is compiled for"
    val target = packagedJavaVersionFile
    inputs.property("veltisJavaRelease", veltisJavaRelease)
    outputs.file(target).withPropertyName("packagedJavaVersion")
    doLast {
        val file = target.get().asFile
        file.parentFile.mkdirs()
        file.writeText(
            """
            # Generated by the VeltisMC build. The minimum Java feature release
            # java -jar veltismc.jar runs on; the class files in this jar are
            # compiled for exactly this release. Read by JavaVersionGuard before
            # any other class is loaded.
            $veltisJavaRelease
            """.trimIndent() + "\n"
        )
    }
}

// ---------------------------------------------------------------------------
// Pipeline steps
//
// Every step is a JavaExec with declared inputs and outputs, so Gradle can skip
// work that is genuinely done and rerun work that is not. The steps themselves
// are thin wrappers around :patcher (see patcher/PipelineRunner).
// ---------------------------------------------------------------------------
fun pipelineStep(
    name: String,
    step: String,
    description: String,
) = tasks.register<JavaExec>(name) {
    this.group = "minecraft"
    this.description = description
    classpath = pipelineClasspath
    mainClass = "org.veltismc.patchengine.PipelineRunner"
    javaLauncher.set(pipelineLauncher)
    // patchWorkers is used by the patching step and the release by the compile
    // step; each step ignores the argument it does not use.
    args(step, minecraftVersion, rootDir.absolutePath, patchWorkers.toString(),
        veltisJavaRelease.toString())
    dependsOn(":patcher:classes")
    // Any change to the pipeline code itself must invalidate the pipeline's
    // own outputs, otherwise a fix to the patcher would not take effect until
    // something unrelated changed.
    inputs.files(pipelineClasspath).withPropertyName("pipelineClasspath")
    // `-PveltisPipelineDebug` adds the Java stack trace to a failure. The
    // engine's own messages are written to be readable on their own, but a
    // message that comes from deep inside the JDK or a decompiler is not, and
    // without a stack there is nowhere to look. The same flag also turns the
    // pipeline JVMs' root logger to DEBUG: every preparation diagnostic the
    // engine prints is DEBUG (normal server startup shows only the bootstrap
    // lines), and the build's phase timings are behind this flag.
    if (providers.gradleProperty("veltisPipelineDebug").isPresent) {
        systemProperty("veltismc.debug", "true")
        systemProperty("veltis.log.level", "DEBUG")
    }
}

val downloadMinecraft = pipelineStep(
    "downloadMinecraft", "downloadMinecraft",
    "Resolves Minecraft $minecraftVersion on Mojang and verifies every artifact's SHA-1"
).also {
    it.configure {
        inputs.property("minecraftVersion", minecraftVersion)
        // Declaring the manifest URL as an input is what makes a change to the
        // acquisition endpoint re-run the download.
        // The classes jar alongside the bundler jar: it is extracted from the
        // bundler rather than downloaded separately, and it is the baseline the
        // bytecode patch set is cut from, so a build that does not know about it
        // would treat a required input as a stray file.
        outputs.files(versionMetadataFile, libraryCoordinatesFile, vanillaServerJar,
            vanillaClassesJar)
            .withPropertyName("minecraftArtifacts")
    }
}

val downloadLibraries = pipelineStep(
    "downloadLibraries", "downloadLibraries",
    "Fetches the library jars Mojang declares for $minecraftVersion"
).also {
    it.configure {
        inputs.files(versionMetadataFile, libraryCoordinatesFile)
            .withPropertyName("declarationInputs")
        inputs.property("minecraftVersion", minecraftVersion)
        outputs.dir(librariesDir).withPropertyName("minecraftLibraries")
        // Never skipped. Gradle decides a directory output is unchanged by
        // comparing it with its recorded snapshot, and an earlier step recreates
        // libraries/ as an empty directory before this check runs -- so on a fresh
        // clone Gradle saw an empty tree, called it up to date, and the build
        // carried on with no libraries at all. There is no honest predicate
        // available here either: metadata/libraries.txt lists the 56 resolvable
        // module coordinates, not the 114 artifact files actually fetched, so a
        // directory count cannot prove the tree is complete.
        //
        // The step is idempotent and cheap when warm: it SHA-1 verifies each
        // cached jar and fetches nothing, which measures ~370ms. Paying that to
        // remove a way to silently ship an empty classpath is the right trade.
        outputs.upToDateWhen { false }
        dependsOn(downloadMinecraft)
    }
}

/**
 * Widens class, field and method access in the verified class jar.
 *
 * <p>This runs before the decompile, not after it, and that ordering is the
 * whole point: the decompiled source is compiled against the widened jar, so a
 * method Mojang declared `protected` is `public` in both. Decompiling the
 * un-widened jar instead produces sources that cannot be compiled over the
 * widened classes at all — "attempting to assign weaker access privileges" on
 * every override the patch set touches.
 */
val widenServerJarAccess = pipelineStep(
    "widenServerJarAccess", "widenServerJarAccess",
    "Widens class/field/method access in the verified server jar"
).also {
    it.configure {
        // Before the decompile, not after it, and that ordering is the whole
        // point: the decompiled source is compiled against the widened jar, so a
        // method Mojang declared `protected` is `public` in both. Decompiling the
        // un-widened jar instead produces sources that cannot be compiled over the
        // widened classes at all — "attempting to assign weaker access privileges"
        // on every override the patch set touches.
        inputs.file(vanillaClassesJar).withPropertyName("serverClassesJar")
        outputs.file(widenedServerJar).withPropertyName("widenedServerJar")
        dependsOn(downloadMinecraft)
    }
}

val decompileMinecraft = pipelineStep(
    "decompileMinecraft", "decompileMinecraft",
    "Decompiles the verified server jar into the workspace's pristine source tree"
).also {
    it.configure {
        inputs.files(widenedServerJar, libraryCoordinatesFile)
            .withPropertyName("decompileInputs")
        outputs.dir(sourceDir).withPropertyName("decompiledSource")
        dependsOn(downloadLibraries, widenServerJarAccess)
    }
}

val applyVeltisPatches = pipelineStep(
    "applyVeltisPatches", "applyVeltisPatches",
    "Mirrors the decompiled source and applies server/Shulker/{code,data,modules}"
).also {
    it.configure {
        inputs.dir(patchesDir).withPropertyName("patchSet")
        inputs.dir(sourceDir).withPropertyName("decompiledSource")
        inputs.property("minecraftVersion", minecraftVersion)
        inputs.property("patchWorkers", patchWorkers)
        outputs.dir(patchedDir).withPropertyName("patchedSource")
        outputs.file(patchTargetsFile).withPropertyName("patchTargets")
        dependsOn(decompileMinecraft)
    }
}

val rebuildVeltisPatches = pipelineStep(
    "rebuildVeltisPatches", "rebuildVeltisPatches",
    "Regenerates server/Shulker/ from the current contents of the patched workspace"
).also {
    it.configure {
        // Deliberately NOT dependsOn(applyVeltisPatches). The rebuild workflow is
        // "edit a file in patched/ in the IDE, then run this task", and apply
        // re-mirrors the pristine source over patched/ with REPLACE_EXISTING --
        // so depending on it would discard the very edits being captured, and the
        // rebuild would diff a tree it had just overwritten. Only the pristine
        // baseline is needed here, which is decompileMinecraft's output.
        dependsOn(decompileMinecraft)

        // patched/ is hand-edited between runs, so its contents cannot be tracked
        // as an input: Gradle would either miss a change or consider the task up to
        // date while server/Shulker/ is stale. Reading the tree live and always running is
        // the only honest description of what this task does.
        outputs.upToDateWhen { false }
        outputs.dir(patchesDir).withPropertyName("regeneratedPatches")

        // -PpatchName="Improve Entity Logging" names the one patch this rebuild
        // creates instead of the name derived from the target path. A system
        // property rather than a fifth argument so the pipeline's step signature
        // stays (step, version, root, workers) for every other task, and the
        // rebuilder is the one place that decides what a name means.
        providers.gradleProperty("patchName").orNull?.let { requested ->
            systemProperty("veltismc.patchName", requested)
        }
    }
}

val cleanVeltisPatches = pipelineStep(
    "cleanVeltisPatches", "cleanVeltisPatches",
    "Discards the patched workspace and its compiled output"
).also {
    it.configure {
        // A clean task is meaningless if it can be up to date.
        outputs.upToDateWhen { false }
        outputs.dir(patchedDir).withPropertyName("patchedSource")
        outputs.dir(classesDir).withPropertyName("minecraftClasses")
        outputs.dir(resourcesDir).withPropertyName("minecraftResources")
    }
}

/**
 * The two commands a contributor actually types, as aliases of the pipeline's
 * own names.
 *
 * <p>Both spellings run the same task, so nothing is duplicated and nothing can
 * drift: `applyPatches` is `applyVeltisPatches`, and `rebuildPatches` is
 * `rebuildVeltisPatches`. The shorter pair is what CONTRIBUTING.md documents
 * because it is what reads like an instruction; the longer pair stays because
 * CI, the README and the engine's own log lines already use it, and renaming
 * them would break both for no gain.
 */
tasks.register("applyPatches") {
    group = "minecraft"
    description = "Mirrors the pristine decompiled source and applies server/Shulker/{code,data,modules}"
    dependsOn(applyVeltisPatches)
}

tasks.register("rebuildPatches") {
    group = "minecraft"
    description = "Turns edited files under patched/ back into server/Shulker/, renumbered contiguously"
    dependsOn(rebuildVeltisPatches)
}

/**
 * The whole chain, in one call, through the code the launcher runs.
 *
 * <p>This is the build's answer to "make the runtime ready", and it is the same
 * `VeltisRuntime.prepare()` a cold `java -jar veltismc.jar` calls. One
 * implementation, two callers — which is the point. A separate Gradle
 * composition of download/decompile/patch/compile tasks could drift from what a
 * server actually does, and the drift would show up as a jar that builds fine
 * and starts vanilla. The fine-grained tasks below still exist and still run:
 * they are what an IDE and a developer use to walk one stage at a time.
 *
 * <p>The engine keeps its own per-stage validity rules, so this task is skipped
 * only when the marker it writes still matches the version, the artifact hash,
 * the patch revision and the compiler release.
 */
val prepareVeltisRuntime = pipelineStep(
    "prepareVeltisRuntime", "prepareVeltisRuntime",
    "Builds the patched runtime exactly as the launcher does, and records its identity"
).also {
    it.configure {
        inputs.dir(patchesDir).withPropertyName("patchSet")
        inputs.property("minecraftVersion", minecraftVersion)
        inputs.property("patchWorkers", patchWorkers)
        inputs.property("classFileRelease", veltisJavaRelease)
        // The whole workspace is this task's output, because this task can build
        // all of it: it resolves, downloads, verifies, widens, decompiles, patches
        // and compiles for itself, each stage behind its own cache. Declaring only
        // classes/ would leave the download and decompile stages looking like
        // outputs of the per-stage tasks, whose ordering this task does not and
        // should not depend on.
        outputs.dir(vanillaDir).withPropertyName("vanillaArtifacts")
        outputs.dir(metadataDir).withPropertyName("minecraftMetadata")
        outputs.dir(librariesDir).withPropertyName("minecraftLibraries")
        outputs.dir(sourceDir).withPropertyName("decompiledSource")
        outputs.dir(patchedDir).withPropertyName("patchedSource")
        outputs.dir(classesDir).withPropertyName("patchedClasses")
        outputs.dir(resourcesDir).withPropertyName("patchedResources")
        outputs.dir(buildStateDir).withPropertyName("pipelineState")
        outputs.file(runtimeMarkerFile).withPropertyName("runtimeIdentity")
        outputs.dir(runtimePatchesDir).withPropertyName("runtimePatches")
        // The patched runtime artifact: the same jar the launcher runs and the
        // same one :server's classpath hands javac and the IDE. Declared so a
        // deleted or stale artifact re-runs the build instead of the compiler
        // silently reading last week's classes.
        outputs.file(veltisServerJar).withPropertyName("veltisServerJar")

        // The per-stage tasks and this one both produce the workspace, which Gradle
        // will call an overlapping output and refuse to cache. It is a real
        // duplication, and the ordering below is what keeps it harmless: when a
        // developer asks for both in one invocation (`prepareMinecraft
        // buildVeltisMC`) the per-stage chain runs first and this task then finds
        // every stage cached, so it reduces to the compile and the identity. The
        // alternative — making this task depend on the per-stage chain — would
        // mean the launcher and the build no longer share one implementation.
        mustRunAfter(downloadMinecraft, downloadLibraries, widenServerJarAccess,
            decompileMinecraft, applyVeltisPatches, rebuildVeltisPatches)
    }
}

/**
 * Fails the build unless the runtime really loads its patched classes.
 *
 * <p>Replaces the old check that unpacked the pre-packaged server jar and
 * compared bytes. That check could only prove a class was present in an
 * archive; the
 * failure it guards against is a classpath decision — vanilla winning because an
 * entry was ordered differently, or because a library shadowed it. This one
 * builds the loader the server will use and asks it where each patched class
 * resolves from and whether the bytes are patched.
 *
 * <p>Three layers instead of one, because each catches a different mistake:
 * the compiled class exists, it differs from vanilla (so no patch silently
 * applied nothing), and the loader serves exactly those bytes.
 */
val verifyVeltisRuntime = pipelineStep(
    "verifyVeltisRuntime", "verifyVeltisRuntime",
    "Proves the runtime classpath loads the patched classes and not the vanilla ones"
).also {
    it.configure {
        // The classpath input is declared by pipelineStep; only the dependency on
        // what it verifies is this task's own.
        dependsOn(prepareVeltisRuntime)
        // `-PveltisGuardCanary` reverses the classpath on purpose so the guard's
        // failure can be demonstrated rather than asserted. Forwarded explicitly
        // because a Gradle property is not a system property: without this the run
        // reports success and proves nothing, which is the one outcome a canary
        // must never produce.
        if (providers.gradleProperty("veltisGuardCanary").isPresent) {
            systemProperty("veltisGuardCanary", "true")
        }
    }
}

/**
 * Publishes the bytecode patch set into the resources the launcher jar is built
 * from.
 *
 * <p>This is the one thing that makes `java -jar server.jar` a complete
 * distribution: the patch set that turns a downloaded vanilla jar into a
 * VeltisMC server travels inside the launcher, under a name that says which
 * Minecraft version it addresses. An operator never has a `Shulker/` directory,
 * a Git checkout, a decompiler or a compiler, and never needs one.
 *
 * <p>Generated rather than assembled by the packaging script, so the file that
 * ships is the file the applier reads back and re-validates — a patch set that
 * this build could not read would fail here instead of on a stranger's machine.
 */
val publishBytecodePatch by tasks.registering {
    group = "minecraft"
    description = "Publishes the bytecode patch set the launcher jar distributes"
    val source = workspaceDir.file("build/veltis-patch.zip")
    inputs.file(source).withPropertyName("bytecodePatchSet")
    inputs.property("minecraftVersion", minecraftVersion)
    outputs.file(generatedPatchFile).withPropertyName("publishedPatchSet")
    dependsOn(prepareVeltisRuntime)
    doLast {
        val target = generatedPatchFile.get().asFile
        val version = "$minecraftVersion"
        target.parentFile.mkdirs()
        Files.copy(
            source.asFile.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
        logger.lifecycle(
            "Published {} ({} bytes) as META-INF/veltis/patches/{}.zip",
            source.asFile,
            target.length(),
            version,
        )
    }
}

/**
 * The per-stage chain, for an IDE and for a developer working on patches.
 *
 * <p>Not on the production path: `prepareVeltisRuntime` above builds the same
 * result through the engine's own staging, and `compileMinecraftJava` exists so
 * IntelliJ can resolve, navigate and debug the patched sources with a real
 * Gradle compile classpath rather than a folder someone marked by hand.
 */
val prepareMinecraft by tasks.registering {
    group = "minecraft"
    description = "Downloads, decompiles, patches and compiles Minecraft $minecraftVersion (IDE path)"
    dependsOn(applyVeltisPatches, ":compileMinecraftJava", processMinecraftResources)
}

// ---------------------------------------------------------------------------
// Packaging
// ---------------------------------------------------------------------------

/**
 * The distributable: the launcher, with no Minecraft code inside it.
 *
 * <p>Exactly one file, always `build/distributions/veltis.jar`. The name is a
 * constant on purpose: pre-alpha, beta and release builds all land on the same
 * path, an operator's start script never has to know the channel, and no
 * consumer of the distribution can mistake a versioned filename for a second
 * artifact. The channel- and commit-qualified name exists only for the GitHub
 * Actions upload, and CI produces it by renaming this file at publication time
 * (see the release workflow).
 *
 * <p>It is not a build prerequisite for running it: `java -jar veltis.jar`
 * builds the runtime on first launch and reuses it afterwards, so the same
 * artifact serves a developer, a CI job that wants the work done up front, and
 * an operator who has never seen a Gradle build. `buildVeltisMC` still exists to
 * do that work ahead of time; it is a prebuilder and a release step, not a gate
 * on starting a server.
 */
val packageVeltisMC by tasks.registering {
    group = "minecraft"
    description = "Packages the single distributable, build/distributions/veltis.jar"

    // Resolved lazily, as the block is: the launcher project is configured
    // after this one, so the reference cannot be made at script level.
    val launcherUberJar = project(":launcher").tasks.named("uberJar")
    dependsOn(launcherUberJar)
    // The launcher's own jar is the input. It is an intermediate with the name
    // the rest of the build already knows, and it is not the distributable.
    inputs.files(launcherUberJar)
        .withPropertyName("launcherUberJar")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("distributionArtifact", distributionArtifactName)
    outputs.file(distributionArtifactFile).withPropertyName("distribution")

    doFirst {
        // Exactly one runnable jar in build/distributions. Every other *.jar at
        // the top level is either the retired historical name (veltismc.jar,
        // veltis-server.jar) or a copy named for a different commit by the old
        // naming scheme, and either way it is a second downloadable artifact the
        // build must not leave behind. Directories a launch created (libraries/,
        // logs/) and the metadata directory are not runnable artifacts, so they
        // are left alone.
        val target = distributionArtifactName
        layout.buildDirectory.dir("distributions").get().asFile.listFiles()?.forEach { file ->
            if (file.isFile && file.extension == "jar" && file.name != target) {
                if (file.delete()) {
                    logger.info("Removed stale distributable {}", file.name)
                }
            }
        }
    }
    doLast {
        val target = distributionArtifactFile.get().asFile
        target.parentFile.mkdirs()
        val source = launcherUberJar.get().outputs.files.singleFile
        Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        logger.lifecycle("Packaged single distributable: {}", target)
    }
}

/**
 * The build's machine-readable description, written for the website and for
 * anyone who needs to know what a build produced without unpacking it.
 *
 * <p>Every value comes from the same root declarations the filename comes from,
 * so `-Pchannel=pre-alpha` changes both and they cannot disagree about the commit,
 * the Minecraft version or the artifact. It is pure JSON rather than a
 * properties file because that is what the site reads.
 */
val generateBuildMetadata by tasks.registering {
    group = "minecraft"
    description = "Writes build/metadata/build-metadata.json for the final distributable"

    val commit = providers.provider { gitSha }
    val shortCommit = providers.provider { shortSha }

    inputs.property("veltisVersion", version.toString())
    inputs.property("minecraftVersion", minecraftVersion)
    inputs.property("channel", channel)
    inputs.property("gitCommit", commit)
    inputs.property("gitShortCommit", shortCommit)
    inputs.property("releaseTag", releaseTag)
    inputs.property("artifact", releaseArtifactFileName)
    inputs.property("assetName", releaseAssetFileName)
    inputs.property("distributionArtifact", distributionArtifactName)
    inputs.property("javaRelease", veltisJavaRelease)
    inputs.property("recommendedJavaVersion", veltisToolchain)
    inputs.property("buildJdk", providers.provider {
        System.getProperty("java.runtime.version") ?: ""
    })
    inputs.property("gradleVersion", providers.provider { GradleVersion.current().version })
    outputs.file(buildMetadataFile).withPropertyName("buildMetadata")

    doLast {
        // `artifact` is the human release title (the spaced `Veltis 26.4 ...`
        // name); `assetName` is the same file as GitHub stores it, with the
        // platform's substitution of dots for spaces; `distributionArtifact` is
        // the file the build actually wrote and that the workflow renames.
        // Keeping all three, explicitly, is what stops a consumer from
        // assuming a name GitHub would never keep.
        //
        // The runtime/build facts below feed the release manifest
        // (.github/scripts/generate-release-manifest.sh), and they are kept
        // apart deliberately:
        //
        //   * `minimumJavaVersion` is the class-file release every module and
        //     every patched Minecraft class is written as — the floor the
        //     packaged server will load on (25 for Minecraft 26.4.x).
        //   * `recommendedJavaVersion` is the toolchain the project compiles
        //     and runs its test suite with (the CI build JDK), which is the
        //     newest runtime the build is actually verified against.
        //   * `buildJdk` / `gradleVersion` describe the build itself, never a
        //     runtime requirement.
        val buildJdk = System.getProperty("java.runtime.version") ?: ""
        val metadata = buildString {
            append("{\n")
            append("  \"channel\": ").append(jsonString(channel)).append(",\n")
            append("  \"version\": ").append(jsonString(version.toString())).append(",\n")
            append("  \"minecraftVersion\": ").append(jsonString(minecraftVersion)).append(",\n")
            append("  \"commit\": ").append(jsonString(commit.get())).append(",\n")
            append("  \"shortCommit\": ").append(jsonString(shortCommit.get())).append(",\n")
            append("  \"releaseTag\": ").append(jsonString(releaseTag)).append(",\n")
            append("  \"artifact\": ").append(jsonString(releaseArtifactFileName.get())).append(",\n")
            append("  \"assetName\": ").append(jsonString(releaseAssetFileName.get())).append(",\n")
            append("  \"distributionArtifact\": ").append(jsonString(distributionArtifactName)).append(",\n")
            append("  \"minimumJavaVersion\": ").append(veltisJavaRelease).append(",\n")
            append("  \"recommendedJavaVersion\": ").append(veltisToolchain).append(",\n")
            append("  \"buildJdk\": ").append(jsonString(buildJdk)).append(",\n")
            append("  \"gradleVersion\": ").append(jsonString(GradleVersion.current().version)).append("\n")
            append("}\n")
        }
        val file = buildMetadataFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(metadata)
        logger.lifecycle("Wrote build metadata: {}", file)
    }
}

/**
 * Writes the build identity that travels inside the distributable.
 *
 * <p>The values come from the same declarations the release name and tag come
 * from, so the JAR cannot claim a commit the release does not name. The
 * runtime reads `commit.full` to resolve the release and `releaseTag` to find
 * it; every native asset for this build is attached to that release.
 */
val generateEmbeddedBuildInfo by tasks.registering {
    group = "minecraft"
    description = "Writes META-INF/veltis/build-info.json into the distributable"

    val commit = providers.provider { gitSha }
    val shortCommit = providers.provider { shortSha }
    val productVersion = "$minecraftVersion-$channel"

    inputs.property("schemaVersion", 1)
    inputs.property("veltisVersion", productVersion)
    inputs.property("minecraftVersion", minecraftVersion)
    inputs.property("channel", channel)
    inputs.property("gitCommit", commit)
    inputs.property("releaseTag", releaseTag)
    outputs.file(embeddedBuildInfoFile).withPropertyName("embeddedBuildInfo")

    doLast {
        val document = buildString {
            append("{\n")
            append("  \"schemaVersion\": 1,\n")
            append("  \"commit\": {\n")
            append("    \"full\": ").append(jsonString(commit.get())).append(",\n")
            append("    \"short\": ").append(jsonString(shortCommit.get())).append("\n")
            append("  },\n")
            append("  \"minecraftVersion\": ").append(jsonString(minecraftVersion)).append(",\n")
            append("  \"veltisVersion\": ").append(jsonString(productVersion)).append(",\n")
            append("  \"channel\": ").append(jsonString(channel)).append(",\n")
            append("  \"releaseTag\": ").append(jsonString(releaseTag)).append("\n")
            append("}\n")
        }
        val file = embeddedBuildInfoFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(document)
        logger.lifecycle("Wrote embedded build info: {}", file)
    }
}

/**
 * Fails unless build/distributions contains exactly the final distributable.
 *
 * <p>The only honest way to check "the build produces one artifact" is to count
 * the artifacts after the build. The single constant name is what this enforces:
 * `veltis.jar`, and nothing else.
 */
val verifySingleDistributable by tasks.registering {
    group = "minecraft"
    description = "Fails unless build/distributions contains exactly build/distributions/veltis.jar"
    dependsOn(packageVeltisMC)

    val expected = distributionArtifactName
    inputs.property("expectedArtifact", expected)
    outputs.upToDateWhen { false }

    doLast {
        val dir = project.layout.buildDirectory.dir("distributions").get().asFile
        val present = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".jar") }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
        if (present != listOf(expected)) {
            throw GradleException(
                "build/distributions must hold exactly '$expected' but holds $present.\n" +
                    "  A versioned or stale jar is the cause: the local distribution is" +
                    " always veltis.jar, and the GitHub release name is applied at" +
                    " publication time, never here.\n" +
                    "  Run ./gradlew clean, or delete the stale jar and rebuild."
            )
        }
        // Open the jar that is about to ship. A resource that exists in the
        // build directory but not in the produced archive is exactly the bug
        // this check exists for: the runtime then reports no build metadata and
        // silently stays on Java.
        val jar = dir.resolve(expected)
        val embedded: Map<*, *> = ZipFile(jar).use { zip ->
            val entry = zip.getEntry("META-INF/veltis/build-info.json")
                ?: throw GradleException(
                    "$expected contains no META-INF/veltis/build-info.json.\n" +
                        "  Reason: the server cannot resolve its own commit-pinned native release" +
                        " without it.\n" +
                        "  Fix: :generateEmbeddedBuildInfo must be an input of the launcher's uberJar."
                )
            val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
            @Suppress("UNCHECKED_CAST")
            JsonSlurper().parseText(text) as? Map<*, *>
                ?: throw GradleException("$expected has build-info.json that is not a JSON object")
        }
        @Suppress("UNCHECKED_CAST")
        val commitObject = embedded["commit"] as? Map<*, *>
            ?: throw GradleException("$expected build-info.json has no commit object")
        if (commitObject["full"] != gitSha || commitObject["short"] != shortSha) {
            throw GradleException(
                "$expected embeds commit ${commitObject["full"]} but the build is $gitSha"
            )
        }
        if (embedded["releaseTag"] != releaseTag) {
            throw GradleException(
                "$expected embeds release tag ${embedded["releaseTag"]} but this build publishes as $releaseTag"
            )
        }
        logger.lifecycle("Verified single distributable: {} (embedded build info for {})", expected, gitSha)
    }
}

val buildVeltisMC = tasks.register("buildVeltisMC") {
    group = "minecraft"
    description = "Builds the runtime and the single distributable (optional; the jar self-bootstraps)"
    dependsOn(prepareVeltisRuntime, verifyVeltisRuntime, packageVeltisMC,
        generateBuildMetadata, verifySingleDistributable,
        ":launcher:verifyDistributableContent")
    doLast {
        logger.lifecycle("VeltisMC build completed:")
        logger.lifecycle("  distributable: {}", distributionArtifactFile.get().asFile)
        logger.lifecycle("  release name:  {}", releaseArtifactFileName.get())
        logger.lifecycle("  release asset: {}", releaseAssetFileName.get())
        logger.lifecycle("  metadata:      {}", buildMetadataFile.get().asFile)
        logger.lifecycle("  runtime:  {} ({} patched classes)", classesDir.asFile, patchTargetCount("code"))
    }
}

/**
 * The standard `build` produces the distributable jar and verifies the runtime,
 * so a green `build` means a jar that will actually start patched.
 *
 * <p>It does run the runtime preparation, and it has to: `:server` compiles
 * against Minecraft's classes, and the guard has to have a real artifact in order
 * to say anything about one. On a machine that already has the workspace that is
 * a warm validation — a few hundred milliseconds of reading a jar and hashing a
 * file — and on a fresh clone it is the one time the full chain runs, so the
 * first `./gradlew build` costs a download and a decompile and every later one
 * does not. `./gradlew buildVeltisMC` exists for the case where that work is the
 * point rather than a side effect.
 */
tasks.named("build") {
    dependsOn(verifyVeltisRuntime, packageVeltisMC, generateBuildMetadata,
        verifySingleDistributable, ":launcher:verifyDistributableContent")
}
