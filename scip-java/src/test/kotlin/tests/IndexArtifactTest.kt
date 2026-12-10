package tests

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.scip_code.scip.Index
import org.scip_code.scip_java.CliEnvironment
import org.scip_code.scip_java.ScipJavaApp

/**
 * `scip-java index-artifact` on artifacts built here, from a binary jar, a sources jar and a
 * dependency file, the way a caller indexing published libraries would invoke it.
 */
class IndexArtifactTest {

    private val work: Path = Files.createTempDirectory("index-artifact").toRealPath()

    @AfterEach
    fun cleanUp() {
        work.toFile().deleteRecursively()
    }

    @Test
    fun attributesDefinitionsToTheArtifactAndReferencesToItsDependencies() {
        val fixture = appWithDependency()
        val deps = work.resolve("deps.txt")
        Files.writeString(deps, "com.example\tdep\t1.0\t${fixture.dep}\n")

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--binary-jar",
                fixture.binary.toString(),
                "--sources-jar",
                fixture.sources.toString(),
                "--dependencies",
                deps.toString(),
            )

        assertAttributed(exit, output)
        assertTrue("resolving" !in output, "nothing should be resolved:\n$output")
    }

    /** Given only coordinates, the jars and the dependencies come from the repository. */
    @Test
    fun resolvesEverythingElseFromTheCoordinates() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        publish(repository, "dep", fixture.dep, sources = null, dependsOn = null)
        publish(repository, "app", fixture.binary, fixture.sources, dependsOn = "dep")

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertTrue("resolving com.example:app:1.0" in output, output)
        assertAttributed(exit, output)
    }

    @Test
    fun refusesAnArtifactThatPublishesNoSources() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        publish(repository, "dep", fixture.dep, sources = null, dependsOn = null)
        publish(repository, "app", fixture.binary, sources = null, dependsOn = "dep")

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertNotEquals(0, exit, output)
        assertTrue("com.example:app:1.0 publishes no sources jar" in output, output)
    }

    @Test
    fun reportsAnArtifactTheRepositoriesLack() {
        val repository = Files.createDirectories(work.resolve("repository"))

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:missing:1.0",
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertNotEquals(0, exit, output)
        assertTrue("failed to fetch com.example:missing:1.0" in output, output)
    }

    @Test
    fun rejectsAnUnparseableRepository() {
        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--no-default-repositories",
                "--repository",
                "not-a-repository",
            )

        assertNotEquals(0, exit, output)
        assertTrue("invalid repository 'not-a-repository'" in output, output)
    }

    @Test
    fun failsWhenNoRepositoriesAreConfigured() {
        val (exit, output) =
            run("--coordinates", "com.example:app:1.0", "--no-default-repositories")

        assertNotEquals(0, exit, output)
        assertTrue("no repository to resolve from" in output, output)
    }

    @Test
    fun reportsAPomOnlyArtifactThatPublishesNoJar() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        publish(
            repository,
            "app",
            binary = null,
            sources = fixture.sources,
            dependsOn = null,
            packaging = "pom",
        )

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertNotEquals(0, exit, output)
        assertTrue("com.example:app:1.0 publishes no jar" in output, output)
    }

    @Test
    fun resolvesOnlyTheBinaryJarWhenDependenciesAndSourcesAreGiven() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        // `missing-dep` is not in the repository: resolving only the binary jar must not fetch it.
        publish(repository, "app", fixture.binary, sources = null, dependsOn = "missing-dep")
        val deps = work.resolve("deps.txt")
        Files.writeString(deps, "com.example\tdep\t1.0\t${fixture.dep}\n")

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--sources-jar",
                fixture.sources.toString(),
                "--dependencies",
                deps.toString(),
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertTrue("resolving com.example:app:1.0" in output, output)
        assertAttributed(exit, output)
    }

    @Test
    fun resolvesOnlyDependenciesWhenBinaryAndSourcesAreGiven() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        publish(repository, "dep", fixture.dep, sources = null, dependsOn = null)
        // `app` publishes no jar of its own: resolving only dependencies must not require one.
        publish(
            repository,
            "app",
            binary = null,
            sources = null,
            dependsOn = "dep",
            packaging = "pom",
        )

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--binary-jar",
                fixture.binary.toString(),
                "--sources-jar",
                fixture.sources.toString(),
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertTrue("resolving com.example:app:1.0" in output, output)
        assertAttributed(exit, output)
    }

    @Test
    fun resolvesOnlySourcesWhenBinaryAndDependenciesAreGiven() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        publish(
            repository,
            "app",
            binary = null,
            sources = fixture.sources,
            dependsOn = "missing-dep",
            packaging = "pom",
        )
        val deps = work.resolve("deps.txt")
        Files.writeString(deps, "com.example\tdep\t1.0\t${fixture.dep}\n")

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--binary-jar",
                fixture.binary.toString(),
                "--dependencies",
                deps.toString(),
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertTrue("resolving com.example:app:1.0" in output, output)
        assertAttributed(exit, output)
    }

    @Test
    fun resolvesVersionRangesToConcreteDependencyVersions() {
        val fixture = appWithDependency()
        val repository = Files.createDirectories(work.resolve("repository"))
        publish(repository, "dep", fixture.dep, sources = null, dependsOn = null, version = "1.2")
        Files.writeString(
            repository.resolve("com/example/dep/maven-metadata.xml"),
            "<metadata><groupId>com.example</groupId><artifactId>dep</artifactId>" +
                "<versioning><versions><version>1.2</version></versions></versioning></metadata>\n",
        )
        publish(
            repository,
            "app",
            fixture.binary,
            fixture.sources,
            dependsOn = "dep",
            dependencyVersion = "[1.0,2.0)",
        )

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--no-default-repositories",
                "--repository",
                repository.toUri().toString(),
            )

        assertAttributed(exit, output, expectedDepVersion = "1.2")
    }

    /**
     * An override is one edge, from the overriding method to the one it overrides. The same edge
     * backwards has the flags of a real override, so an index that had both would not say which of
     * two methods overrides the other.
     */
    @Test
    fun writesAnOverrideOneWay() {
        val app =
            mapOf(
                "com/example/app/Repo.java" to
                    "package com.example.app;\npublic interface Repo { String find(String id); }\n",
                "com/example/app/InMemoryRepo.java" to
                    "package com.example.app;\npublic class InMemoryRepo implements Repo {\n" +
                        "  @Override public String find(String id) { return null; }\n}\n",
            )
        val binary = jar("app.jar", compile("app", *app.toList().toTypedArray()))
        val sources = jar("app-sources.jar", app.mapValues { it.value.toByteArray() })

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--binary-jar",
                binary.toString(),
                "--sources-jar",
                sources.toString(),
                "--dependencies",
                noDependencies(),
            )

        assertEquals(0, exit, output)
        val index = Index.parseFrom(Files.readAllBytes(work.resolve("index.scip")))
        val prefix = "scip-java maven maven/com.example/app 1.0 com/example/app/"
        fun relationships(descriptors: String): List<String> =
            index.documentsList
                .flatMap { it.symbolsList }
                .single { it.symbol == prefix + descriptors }
                .relationshipsList
                .map { it.symbol.removePrefix(prefix) }
        assertEquals(listOf("Repo#find()."), relationships("InMemoryRepo#find()."))
        assertEquals(emptyList(), relationships("Repo#find()."))
    }

    private class Fixture(val dep: Path, val binary: Path, val sources: Path)

    /** `com.example:app`, whose one class calls into `com.example:dep`. */
    private fun appWithDependency(): Fixture {
        val dep =
            jar(
                "dep.jar",
                compile(
                    "dep",
                    "com/example/dep/Greeting.java" to
                        "package com.example.dep;\npublic class Greeting { public String text() { return \"hi\"; } }\n",
                ),
            )
        val app =
            mapOf(
                "com/example/app/App.java" to
                    """
                    package com.example.app;

                    import com.example.dep.Greeting;

                    public class App {
                      public String run() { return new Greeting().text(); }
                    }
                    """
                        .trimIndent()
            )
        val binary = jar("app.jar", compile("app", *app.toList().toTypedArray(), classpath = dep))
        val sources = jar("app-sources.jar", app.mapValues { it.value.toByteArray() })
        return Fixture(dep, binary, sources)
    }

    private fun assertAttributed(exit: Int, output: String, expectedDepVersion: String = "1.0") {
        assertEquals(0, exit, output)
        assertTrue(output.contains("indexed 1 document(s) of com.example:app:1.0"), output)
        val index = Index.parseFrom(Files.readAllBytes(work.resolve("index.scip")))
        assertEquals(
            listOf("com/example/app/App.java"),
            index.documentsList.map { it.relativePath },
        )
        val symbols = index.documentsList.flatMap { doc -> doc.occurrencesList.map { it.symbol } }
        assertTrue(
            "scip-java maven maven/com.example/app 1.0 com/example/app/App#" in symbols,
            symbols.toString(),
        )
        assertTrue(
            "scip-java maven maven/com.example/dep $expectedDepVersion com/example/dep/Greeting#" in
                symbols,
            symbols.toString(),
        )
    }

    /** Lays `com.example:<artifact>:<version>` out in a Maven repository, with a POM. */
    private fun publish(
        repository: Path,
        artifact: String,
        binary: Path?,
        sources: Path?,
        dependsOn: String?,
        version: String = "1.0",
        dependencyVersion: String = "1.0",
        packaging: String? = null,
    ) {
        val dir = Files.createDirectories(repository.resolve("com/example/$artifact/$version"))
        if (binary != null) Files.copy(binary, dir.resolve("$artifact-$version.jar"))
        if (sources != null) Files.copy(sources, dir.resolve("$artifact-$version-sources.jar"))
        val packagingTag = if (packaging == null) "" else "<packaging>$packaging</packaging>"
        val dependency =
            if (dependsOn == null) ""
            else
                "<dependencies><dependency><groupId>com.example</groupId>" +
                    "<artifactId>$dependsOn</artifactId><version>$dependencyVersion</version>" +
                    "</dependency></dependencies>"
        Files.writeString(
            dir.resolve("$artifact-$version.pom"),
            "<project><modelVersion>4.0.0</modelVersion><groupId>com.example</groupId>" +
                "<artifactId>$artifact</artifactId><version>$version</version>" +
                "$packagingTag$dependency</project>\n",
        )
    }

    /** A dependency file listing nothing, which keeps a run from resolving dependencies. */
    private fun noDependencies(): String =
        Files.writeString(work.resolve("no-deps.txt"), "").toString()

    @Test
    fun failsWhenNoSourceProducesADocument() {
        val binary = jar("app.jar", compile("app", "A.java" to "public class A {}\n"))
        val sources = jar("app-sources.jar", mapOf("README.md" to "nothing here".toByteArray()))

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--binary-jar",
                binary.toString(),
                "--sources-jar",
                sources.toString(),
                "--dependencies",
                noDependencies(),
            )

        assertNotEquals(0, exit, output)
        assertTrue(output.contains("indexed no source of com.example:app:1.0"), output)
        assertTrue(Files.notExists(work.resolve("index.scip")), output)
    }

    /** Checked from the TASTy headers before anything is read, and named in the error. */
    @Test
    fun refusesTastyThisBuildCannotRead() {
        val tasty =
            byteArrayOf(
                0x5c,
                0xa1.toByte(),
                0xab.toByte(),
                0x1f,
                0x9c.toByte(),
                0xe3.toByte(),
                0x80.toByte(),
            )
        val binary = jar("app.jar", mapOf("com/example/Foo.tasty" to tasty))
        val sources =
            jar("app-sources.jar", mapOf("com/example/Foo.scala" to "object Foo".toByteArray()))

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app_3:1.0",
                "--binary-jar",
                binary.toString(),
                "--sources-jar",
                sources.toString(),
                "--dependencies",
                noDependencies(),
            )

        assertNotEquals(0, exit, output)
        assertTrue(output.contains("TASTy 28.99 (Scala 3.99)"), output)
    }

    @Test
    fun rejectsCoordinatesThatAreNotGroupArtifactVersion() {
        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app",
                "--binary-jar",
                "app.jar",
                "--sources-jar",
                "app-sources.jar",
            )

        assertNotEquals(0, exit, output)
        assertTrue(output.contains("expected GROUP:ARTIFACT:VERSION"), output)
    }

    @Test
    fun namesTheLineOfAMalformedDependencyFile() {
        val binary = jar("app.jar", compile("app", "A.java" to "public class A {}\n"))
        val sources = jar("app-sources.jar", mapOf("A.java" to "public class A {}\n".toByteArray()))
        val deps = work.resolve("deps.txt")
        Files.writeString(deps, "# a comment\n\ncom.example\tdep\n")

        val (exit, output) =
            run(
                "--coordinates",
                "com.example:app:1.0",
                "--binary-jar",
                binary.toString(),
                "--sources-jar",
                sources.toString(),
                "--dependencies",
                deps.toString(),
            )

        assertNotEquals(0, exit, output)
        assertTrue(output.contains("deps.txt:3"), output)
    }

    private fun run(vararg arguments: String): Pair<Int, String> {
        val buffer = ByteArrayOutputStream()
        val stream = PrintStream(buffer, true, StandardCharsets.UTF_8.name())
        val app = ScipJavaApp()
        app.env =
            CliEnvironment(workingDirectory = work, standardOutput = stream, standardError = stream)
        val exit = app.run(listOf("index-artifact") + arguments)
        return exit to buffer.toString(StandardCharsets.UTF_8.name())
    }

    /** Compiles [sources] into a fresh directory and returns its class files by jar entry name. */
    private fun compile(
        name: String,
        vararg sources: Pair<String, String>,
        classpath: Path? = null,
    ): Map<String, ByteArray> {
        val src = Files.createDirectories(work.resolve("$name-src"))
        val classes = Files.createDirectories(work.resolve("$name-classes"))
        val files =
            sources.map { (path, text) ->
                src.resolve(path).also {
                    Files.createDirectories(it.parent)
                    Files.writeString(it, text)
                }
            }
        val options = buildList {
            add("-d")
            add(classes.toString())
            if (classpath != null) {
                add("-classpath")
                add(classpath.toString())
            }
            addAll(files.map { it.toString() })
        }
        val exit =
            ToolProvider.getSystemJavaCompiler().run(null, null, null, *options.toTypedArray())
        assertEquals(0, exit, "fixture failed to compile")
        return Files.walk(classes).use { stream ->
            stream
                .filter { Files.isRegularFile(it) }
                .toList()
                .associate { classes.relativize(it).joinToString("/") to Files.readAllBytes(it) }
        }
    }

    private fun jar(name: String, entries: Map<String, ByteArray>): Path {
        val jar = work.resolve(name)
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            for ((entry, bytes) in entries) {
                out.putNextEntry(JarEntry(entry))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return jar
    }
}
