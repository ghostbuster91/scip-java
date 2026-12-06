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
        val deps = work.resolve("deps.txt")
        Files.writeString(deps, "com.example\tdep\t1.0\t$dep\n")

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
            "scip-java maven maven/com.example/dep 1.0 com/example/dep/Greeting#" in symbols,
            symbols.toString(),
        )
    }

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
