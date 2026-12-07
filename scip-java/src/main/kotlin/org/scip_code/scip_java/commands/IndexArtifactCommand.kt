package org.scip_code.scip_java.commands

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.scip_code.scip_java.ScipJavaApp
import org.scip_code.scip_java.artifact.ArtifactDependencies
import org.scip_code.scip_java.artifact.ArtifactDependency
import org.scip_code.scip_java.artifact.ArtifactIndexer
import org.scip_code.scip_java.artifact.MalformedDependencies
import org.scip_code.scip_java.artifact.MavenCoordinates
import org.scip_code.scip_java.resolver.ArtifactResolver
import org.scip_code.scip_java.resolver.ResolutionFailed
import org.scip_code.scip_java.resolver.ResolvedJar

/**
 * `scip-java index-artifact`: indexes a published artifact from its binary and sources jars, with
 * no build to run. See [ArtifactIndexer].
 */
class IndexArtifactCommand : CliktCommand(name = "index-artifact") {

    override fun help(context: Context): String =
        "Generate an SCIP index for a published artifact. Given only its Maven coordinates, the " +
            "binary jar, sources jar and dependencies are resolved from Maven repositories; any of " +
            "them can be passed instead. Definitions are attributed to the artifact's coordinates. " +
            "Scala 3 sources are indexed from the TASTy in the binary jar, Java and Kotlin sources " +
            "by compiling them against the binary jar and the dependencies. Exits non-zero when " +
            "nothing was indexed."

    private val app: ScipJavaApp by requireObject()

    private val coordinates: MavenCoordinates by
        option(
                "--coordinates",
                help = "The artifact's Maven coordinates.",
                metavar = "GROUP:ARTIFACT:VERSION",
            )
            .convert { text ->
                MavenCoordinates.parse(text) ?: fail("expected GROUP:ARTIFACT:VERSION, got '$text'")
            }
            .required()

    private val binaryJar: Path? by
        option(
                "--binary-jar",
                help = "The artifact's jar of compiled classes. Resolved when left out.",
            )
            .path()

    private val sourcesJar: Path? by
        option("--sources-jar", help = "The artifact's sources jar. Resolved when left out.").path()

    private val dependencies: Path? by
        option(
                "--dependencies",
                help =
                    "A file listing the artifact's compile classpath, one entry per line: " +
                        "'group<TAB>artifact<TAB>version<TAB>path' to attribute references into it, " +
                        "or a bare path. Resolved transitively when left out; pass an empty file " +
                        "for none.",
            )
            .path()

    private val repositories: List<String> by
        option(
                "--repository",
                help =
                    "A repository to resolve from, in coursier's syntax: a URL, or a name such " +
                        "as 'central' or 'ivy2Local'. Repeatable, and tried after the default " +
                        "repositories. Credentials come from coursier's configuration.",
                metavar = "REPOSITORY",
            )
            .multiple()

    private val defaultRepositories: Boolean by
        option(
                "--default-repositories",
                help =
                    "Whether to resolve from Maven Central and the local Ivy repository (or " +
                        "COURSIER_REPOSITORIES) besides the --repository ones.",
            )
            .flag("--no-default-repositories", default = true)

    private val output: Path by
        option("--output", help = "The path where to generate the SCIP index.")
            .path()
            .default(Paths.get("index.scip"))

    private val javaHome: Path? by
        option(
                "--java-home",
                help =
                    "The JDK to compile Java sources with and to resolve JDK references against. " +
                        "Defaults to JAVA_HOME, then to the JDK running scip-java.",
            )
            .path()

    private val cleanup: Boolean by
        option(
                "--cleanup",
                "--no-cleanup",
                help = "Whether to remove generated temporary files on exit.",
            )
            .flag("--no-cleanup", default = true)

    private val temporaryDirectory: Path? by option("--temporary-directory", hidden = true).path()

    override fun run() {
        val exit = doRun()
        if (exit != 0) throw ProgramResult(exit)
    }

    private fun doRun(): Int {
        val cwd = app.env.workingDirectory.toAbsolutePath()
        val inputs = inputs(cwd) ?: return 1

        val explicit = temporaryDirectory?.let { cwd.resolve(it) }
        val work = explicit ?: Files.createTempDirectory("scip-java-artifact")
        try {
            return ArtifactIndexer(
                    app = app,
                    coordinates = coordinates,
                    binaryJar = inputs.binaryJar,
                    sourcesJar = inputs.sourcesJar,
                    dependencies = inputs.dependencies,
                    output = cwd.resolve(output).normalize(),
                    javaHome = resolveJavaHome(cwd),
                    workDirectory = Files.createDirectories(work),
                )
                .run()
        } finally {
            if (explicit == null && cleanup) work.toFile().deleteRecursively()
        }
    }

    private data class Inputs(
        val binaryJar: Path,
        val sourcesJar: Path,
        val dependencies: List<ArtifactDependency>,
    )

    /**
     * The jars to index, as given on the command line, with whatever was left out resolved from
     * Maven repositories. Nothing is resolved when all three are given, so that run needs no
     * network. Returns `null` after reporting an error.
     */
    private fun inputs(cwd: Path): Inputs? {
        val binary = existing(cwd, "--binary-jar", binaryJar) ?: return null
        val sources = existing(cwd, "--sources-jar", sourcesJar) ?: return null
        val deps =
            if (dependencies == null) null else readDependencies(cwd, dependencies!!) ?: return null
        if (binary is Given && sources is Given && deps != null) {
            return Inputs(binary.path, sources.path, deps)
        }
        return try {
            val resolver = ArtifactResolver.instance(repositories, defaultRepositories)
            app.info("resolving $coordinates")
            val sourcesJar =
                (sources as? Given)?.path
                    ?: resolver
                        .sources(coordinates.groupId, coordinates.artifactId, coordinates.version)
                        .orElse(null)
                    ?: run {
                        app.error(
                            "$coordinates publishes no sources jar, and there is nothing to index " +
                                "without one. Pass it with --sources-jar if it is published elsewhere."
                        )
                        return null
                    }
            val (resolvedBinary, resolvedDeps) =
                when {
                    binary is Given && deps != null -> binary.path to deps
                    binary is Given ->
                        binary.path to
                            resolver
                                .dependencies(
                                    coordinates.groupId,
                                    coordinates.artifactId,
                                    coordinates.version,
                                )
                                .map(::toDependency)
                    deps != null ->
                        resolver.binaryJar(
                            coordinates.groupId,
                            coordinates.artifactId,
                            coordinates.version,
                        ) to deps
                    else -> {
                        val resolved =
                            resolver.resolve(
                                coordinates.groupId,
                                coordinates.artifactId,
                                coordinates.version,
                            )
                        resolved.binaryJar() to resolved.dependencies().map(::toDependency)
                    }
                }
            Inputs(resolvedBinary, sourcesJar, resolvedDeps)
        } catch (e: ResolutionFailed) {
            app.error(e.message ?: e.toString())
            null
        }
    }

    private fun toDependency(jar: ResolvedJar): ArtifactDependency =
        ArtifactDependency(
            jar.path(),
            MavenCoordinates(jar.groupId(), jar.artifactId(), jar.version()),
        )

    /** A jar given on the command line, or [Missing] when the flag was left out. */
    private sealed interface Jar

    private data class Given(val path: Path) : Jar

    private data object Missing : Jar

    /** [path] resolved against [cwd], or `null` after reporting that it does not exist. */
    private fun existing(cwd: Path, flag: String, path: Path?): Jar? {
        if (path == null) return Missing
        val jar = cwd.resolve(path).normalize()
        if (Files.isRegularFile(jar)) return Given(jar)
        app.error("$flag: no such file: $jar")
        return null
    }

    private fun readDependencies(cwd: Path, path: Path): List<ArtifactDependency>? {
        val file = cwd.resolve(path)
        if (!Files.isRegularFile(file)) {
            app.error("--dependencies: no such file: $file")
            return null
        }
        return try {
            ArtifactDependencies.parse(file, cwd)
        } catch (e: MalformedDependencies) {
            app.error(e.message ?: e.toString())
            null
        }
    }

    private fun resolveJavaHome(cwd: Path): Path =
        javaHome?.let { cwd.resolve(it) }
            ?: app.env.environmentVariables["JAVA_HOME"]?.let { Paths.get(it) }
            ?: Paths.get(System.getProperty("java.home"))
}
