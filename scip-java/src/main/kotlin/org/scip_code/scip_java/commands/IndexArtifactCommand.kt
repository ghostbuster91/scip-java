package org.scip_code.scip_java.commands

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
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

/**
 * `scip-java index-artifact`: indexes a published artifact from its binary and sources jars, with
 * no build to run. See [ArtifactIndexer].
 */
class IndexArtifactCommand : CliktCommand(name = "index-artifact") {

    override fun help(context: Context): String =
        "Generate an SCIP index for a published artifact from its binary jar and sources jar. " +
            "Definitions are attributed to the artifact's Maven coordinates. Scala 3 sources are " +
            "indexed from the TASTy in the binary jar, Java and Kotlin sources by compiling them " +
            "against the binary jar and the dependencies. Exits non-zero when nothing was indexed."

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

    private val binaryJar: Path by
        option("--binary-jar", help = "The artifact's jar of compiled classes.").path().required()

    private val sourcesJar: Path by
        option("--sources-jar", help = "The artifact's sources jar.").path().required()

    private val dependencies: Path? by
        option(
                "--dependencies",
                help =
                    "A file listing the artifact's compile classpath, one entry per line: " +
                        "'group<TAB>artifact<TAB>version<TAB>path' to attribute references into it, " +
                        "or a bare path. Without it, only references into the artifact itself and " +
                        "the JDK resolve.",
            )
            .path()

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
        val binary = cwd.resolve(binaryJar).normalize()
        val sources = cwd.resolve(sourcesJar).normalize()
        for ((flag, jar) in listOf("--binary-jar" to binary, "--sources-jar" to sources)) {
            if (!Files.isRegularFile(jar)) {
                app.error("$flag: no such file: $jar")
                return 1
            }
        }
        val deps = readDependencies(cwd) ?: return 1

        val explicit = temporaryDirectory?.let { cwd.resolve(it) }
        val work = explicit ?: Files.createTempDirectory("scip-java-artifact")
        try {
            return ArtifactIndexer(
                    app = app,
                    coordinates = coordinates,
                    binaryJar = binary,
                    sourcesJar = sources,
                    dependencies = deps,
                    output = cwd.resolve(output).normalize(),
                    javaHome = resolveJavaHome(cwd),
                    workDirectory = Files.createDirectories(work),
                )
                .run()
        } finally {
            if (explicit == null && cleanup) work.toFile().deleteRecursively()
        }
    }

    private fun readDependencies(cwd: Path): List<ArtifactDependency>? {
        val file = dependencies?.let { cwd.resolve(it) } ?: return emptyList()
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
