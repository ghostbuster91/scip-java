package org.scip_code.scip_java.artifact

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile
import org.scip_code.scip_java.Embedded
import org.scip_code.scip_java.ScipJavaApp
import org.scip_code.scip_java.buildtools.ProcessRunner
import org.scip_code.scip_java.commands.AggregateRunner
import org.scip_code.scip_java.kotlin_analysis.KotlinAnalysisIndexer
import org.scip_code.scip_java.shared.ScipShardPaths
import org.scip_code.scip_java.tasty.TastyToScip
import org.scip_code.scip_java.tasty.TastyVersion

/**
 * Indexes one published artifact -- a binary jar and its sources jar -- into a SCIP index whose
 * definitions are attributed to the artifact's own Maven coordinates.
 *
 * Every source in the sources jar goes to the front-end for its language:
 * - Scala 3 to the TASTy in the binary jar. TASTy records where each file sat in the library's own
 *   build, and [TastyToScip.convertArtifact] matches that to the sources jar's package layout.
 * - Java to javac with the SCIP plugin, compiled against the binary jar and the dependencies.
 * - Kotlin to the Analysis API indexer, against the same classpath.
 *
 * Documents are named by their path in the sources jar. Nothing is fetched: resolving the
 * dependencies is the caller's job.
 *
 * @param workDirectory scratch space this indexer owns for the run; the caller removes it.
 */
class ArtifactIndexer(
    private val app: ScipJavaApp,
    private val coordinates: MavenCoordinates,
    private val binaryJar: Path,
    private val sourcesJar: Path,
    private val dependencies: List<ArtifactDependency>,
    private val output: Path,
    private val javaHome: Path,
    private val workDirectory: Path,
) {
    private val sourceroot: Path = workDirectory.resolve("sources")
    private val targetroot: Path = workDirectory.resolve("targetroot")

    fun run(): Int {
        sourceroot.toFile().deleteRecursively()
        targetroot.toFile().deleteRecursively()
        Files.createDirectories(targetroot)

        val classpath = presentDependencies()
        val sources =
            try {
                unpackSources()
            } catch (e: IOException) {
                app.error("failed to read the sources jar $sourcesJar: $e")
                return 1
            }
        val scala = sources.filter { it.toString().endsWith(".scala") }
        val java =
            sources.filter {
                it.toString().endsWith(".java") && it.fileName.toString() != "module-info.java"
            }
        val kotlin = sources.filter { it.toString().endsWith(".kt") }

        val scalaExit = indexScala(scala, classpath.map { it.path })
        if (scalaExit != 0) return scalaExit
        val jvmClasspath = listOf(binaryJar) + classpath.map { it.path }
        if (java.isNotEmpty()) indexJava(java, jvmClasspath)
        if (kotlin.isNotEmpty()) indexKotlin(kotlin, jvmClasspath)

        val documents = documentShards()
        if (documents.isEmpty()) {
            app.error(
                "indexed no source of $coordinates: $sourcesJar holds ${scala.size} Scala, " +
                    "${java.size} Java and ${kotlin.size} Kotlin source(s), and none of them " +
                    "produced a document. The warnings above say why."
            )
            return 1
        }
        app.info(summary(documents))

        // The artifact first: a classfile a dependency also provides (a shaded copy, say) is
        // attributed to the earliest package listing it, and the artifact is the authority on what
        // its own sources define.
        val packages =
            listOf(coordinates.of(binaryJar)) + classpath.mapNotNull { it.toClasspathEntry() }
        return AggregateRunner.aggregate(
            output = output,
            targetroots = listOf(targetroot),
            sourceroot = sourceroot,
            packages = packages,
            projects = emptyList(),
            app = app,
            parallel = true,
            emitInverseRelationships = false,
            allowEmptyIndex = false,
            allowExportingGlobalSymbolsFromDirectoryEntries = true,
        )
    }

    /**
     * Indexes the Scala sources from TASTy. Returns non-zero only when the TASTy is a version this
     * build cannot read: that is a reason to stop, not to produce an index missing all the Scala.
     */
    private fun indexScala(scala: List<Path>, classpath: List<Path>): Int {
        if (!jarContains(binaryJar, ".tasty")) {
            if (scala.isNotEmpty()) {
                app.warning(
                    "skipping ${scala.size} Scala source(s): $binaryJar contains no TASTy. " +
                        "Only Scala 3 artifacts can be indexed."
                )
            }
            return 0
        }
        val unreadable = TastyVersion.unreadableIn(binaryJar)
        if (unreadable.isNotEmpty()) {
            app.error(TastyVersion.unreadableMessage(binaryJar, unreadable))
            return 1
        }
        val result =
            TastyToScip.convertArtifact(sourceroot, targetroot, listOf(binaryJar), classpath)
        // Every unmatched source already has a warning of its own saying why; this is the count.
        result.warnings().forEach { app.warning(it) }
        val unmatched = result.unmatchedSources().size
        if (unmatched > 0) {
            app.warning(
                "$unmatched Scala source(s) recorded in the TASTy of $binaryJar are not indexed: " +
                    "no file in $sourcesJar could be matched to them"
            )
        }
        return 0
    }

    /**
     * Compiles the Java sources with the SCIP plugin. A source that fails to compile is common here
     * -- a sources jar can leave out generated code -- and costs at most its own document, so a
     * failed compilation is a warning; whether anything was indexed at all is judged afterwards.
     */
    private fun indexJava(java: List<Path>, classpath: List<Path>) {
        val javac = javaHome.resolve("bin").resolve(if (isWindows) "javac.exe" else "javac")
        if (!Files.isRegularFile(javac)) {
            app.warning(
                "skipping ${java.size} Java source(s): $javaHome has no bin/javac. " +
                    "Pass a JDK with --java-home."
            )
            return
        }
        val out = Files.createDirectories(workDirectory.resolve("javac"))
        val scipJar = Embedded.scipJar(out)
        val arguments = buildList {
            add("-encoding")
            add("utf8")
            add("-nowarn")
            // Annotation processors on a published artifact's classpath are not this run's to
            // execute, and what they generated is already in the binary jar.
            add("-proc:none")
            add("-implicit:none")
            add("-d")
            add(Files.createDirectories(out.resolve("classes")).toString())
            add("-sourcepath")
            add(sourceroot.toString())
            add("-classpath")
            add((listOf(scipJar) + classpath).joinToString(File.pathSeparator))
            add("-Xplugin:scip -targetroot:$targetroot -sourceroot:$sourceroot")
            addAll(java.map { it.toString() })
        }
        val argsfile = out.resolve("javacopts.txt")
        Files.write(argsfile, arguments.map(::quoteArgument))
        app.info(String.format("Compiling %,d Java source(s)", java.size))

        val diagnostics = mutableListOf<String>()
        val result =
            ProcessRunner.run(
                listOf(javac.toString(), "@$argsfile") + Embedded.javacLauncherJvmOptions,
                cwd = sourceroot,
                onStdout = { synchronized(diagnostics) { diagnostics += it } },
                onStderr = { synchronized(diagnostics) { diagnostics += it } },
            )
        if (result.exitCode != 0) {
            app.warning(
                "javac exited with code ${result.exitCode}; the Java sources it could not " +
                    "compile are indexed partially or not at all"
            )
            diagnostics.take(MAX_REPORTED_LINES).forEach { app.info(it) }
            val unreported = diagnostics.size - MAX_REPORTED_LINES
            if (unreported > 0) app.info("($unreported more line(s) of javac output not shown)")
        }
    }

    private fun indexKotlin(kotlin: List<Path>, classpath: List<Path>) {
        // The Analysis API does not compile anything: unresolved code degrades single occurrences,
        // so only a crash of the indexer itself surfaces here.
        try {
            KotlinAnalysisIndexer(
                    sourceroot = sourceroot,
                    targetroot = targetroot,
                    sourceRoots = kotlin,
                    classpath = classpath,
                    jdkHome = javaHome,
                )
                .run()
        } catch (e: Exception) {
            app.warning("Kotlin indexing failed, skipping ${kotlin.size} Kotlin source(s): $e")
        }
    }

    /**
     * The dependencies whose files exist. A missing one is reported and dropped rather than passed
     * on: tasty-query reads its whole classpath up front, and one bad entry would cost every Scala
     * document instead of the few references into it.
     */
    private fun presentDependencies(): List<ArtifactDependency> =
        dependencies.filter { dependency ->
            val exists = Files.exists(dependency.path)
            if (!exists) app.warning("ignoring dependency that does not exist: ${dependency.path}")
            exists
        }

    /**
     * Unpacks the Java, Kotlin and Scala sources of the sources jar into [sourceroot], returning
     * their paths. An entry that would land outside it -- `../`, an absolute name -- is skipped.
     */
    private fun unpackSources(): List<Path> {
        Files.createDirectories(sourceroot)
        return ZipFile(sourcesJar.toFile()).use { zip ->
            zip.entries()
                .asSequence()
                .filter { !it.isDirectory && SOURCE_SUFFIXES.any(it.name::endsWith) }
                .mapNotNull { entry ->
                    val target = sourceroot.resolve(entry.name).normalize()
                    if (!target.startsWith(sourceroot)) {
                        app.warning("skipping ${entry.name} in $sourcesJar: outside the jar's root")
                        null
                    } else {
                        Files.createDirectories(target.parent)
                        zip.getInputStream(entry).use {
                            Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING)
                        }
                        target
                    }
                }
                .toList()
                .distinct()
                .sorted()
        }
    }

    /** The document shards written so far, leaving out the shards of external symbols. */
    private fun documentShards(): List<Path> {
        val root = targetroot.resolve(ScipShardPaths.SCIP_ROOT)
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { stream ->
            stream
                .filter { Files.isRegularFile(it) && it.toString().endsWith(".scip") }
                .filter { !it.fileName.toString().startsWith("external-symbols") }
                .toList()
        }
    }

    private fun summary(documents: List<Path>): String {
        fun count(suffix: String) = documents.count { it.toString().endsWith("$suffix.scip") }
        return "indexed ${documents.size} document(s) of $coordinates: " +
            "${count(".scala")} Scala, ${count(".java")} Java, ${count(".kt")} Kotlin"
    }

    private fun jarContains(jar: Path, suffix: String): Boolean =
        ZipFile(jar.toFile()).use { zip ->
            zip.entries().asSequence().any { it.name.endsWith(suffix) }
        }

    companion object {
        private val SOURCE_SUFFIXES: List<String> = listOf(".java", ".kt", ".scala")

        /** Enough of javac's output to see what went wrong without burying the rest. */
        private const val MAX_REPORTED_LINES: Int = 20

        private val isWindows: Boolean =
            System.getProperty("os.name").orEmpty().startsWith("Windows")

        /** Quotes one argument for a javac `@argfile`, which reads `\` as an escape in quotes. */
        private fun quoteArgument(argument: String): String =
            "\"" + argument.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
