package tests

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.scip_code.scip.Index
import org.scip_code.scip_java.CliEnvironment
import org.scip_code.scip_java.ScipJavaApp

/**
 * `index` and `aggregate` write an override one way, from the overriding method to the one it
 * overrides, and the same edge backwards only when asked to. The inverse has the flags of a real
 * override, so an index that has both does not say which of two methods overrides the other.
 */
class InverseRelationshipsTest {

    private val work: Path = Files.createTempDirectory("inverse-relationships").toRealPath()
    private val targetroot: Path = work.resolve("targetroot")

    @AfterEach
    fun cleanUp() {
        work.toFile().deleteRecursively()
    }

    @Test
    fun indexWritesAnOverrideOneWay() {
        index()

        assertOneWay(work.resolve("index.scip"))
    }

    @Test
    fun indexWritesTheInverseWhenAskedTo() {
        index("--aggregate-emit-inverse-relationships")

        assertBothWays(work.resolve("index.scip"))
    }

    @Test
    fun aggregateWritesAnOverrideOneWay() {
        index()
        val output = work.resolve("aggregated.scip")

        run("aggregate", "--output", output.toString(), "--targetroot", targetroot.toString())

        assertOneWay(output)
    }

    @Test
    fun aggregateWritesTheInverseWhenAskedTo() {
        index()
        val output = work.resolve("aggregated.scip")

        run(
            "aggregate",
            "--emit-inverse-relationships",
            "--output",
            output.toString(),
            "--targetroot",
            targetroot.toString(),
        )

        assertBothWays(output)
    }

    /** An interface and a class implementing it, in two files, indexed by the `scip` build tool. */
    private fun index(vararg extraArguments: String) {
        val sources = Files.createDirectories(work.resolve("foo"))
        Files.writeString(work.resolve("lsif-java.json"), "{}\n")
        Files.writeString(
            sources.resolve("Repo.java"),
            "package foo;\npublic interface Repo { String find(String id); }\n",
        )
        Files.writeString(
            sources.resolve("InMemoryRepo.java"),
            "package foo;\npublic class InMemoryRepo implements Repo {\n" +
                "  @Override public String find(String id) { return null; }\n}\n",
        )
        run(
            "index",
            "--temporary-directory",
            Files.createDirectories(work.resolve("cache")).toString(),
            "--targetroot",
            targetroot.toString(),
            *extraArguments,
        )
    }

    private fun run(vararg arguments: String) {
        val buffer = ByteArrayOutputStream()
        val stream = PrintStream(buffer, true, StandardCharsets.UTF_8.name())
        val app = ScipJavaApp()
        app.env =
            CliEnvironment(workingDirectory = work, standardOutput = stream, standardError = stream)
        val exit = app.run(arguments.toList())
        assertEquals(0, exit, buffer.toString(StandardCharsets.UTF_8.name()))
    }

    private fun assertOneWay(index: Path) {
        assertEquals(listOf("foo/Repo#find()."), relationships(index, "foo/InMemoryRepo#find()."))
        assertEquals(emptyList(), relationships(index, "foo/Repo#find()."))
    }

    private fun assertBothWays(index: Path) {
        assertEquals(listOf("foo/Repo#find()."), relationships(index, "foo/InMemoryRepo#find()."))
        assertEquals(listOf("foo/InMemoryRepo#find()."), relationships(index, "foo/Repo#find()."))
    }

    /** The descriptors of what the symbol ending with [descriptors] has a relationship to. */
    private fun relationships(index: Path, descriptors: String): List<String> =
        Index.parseFrom(Files.readAllBytes(index))
            .documentsList
            .flatMap { it.symbolsList }
            .single { it.symbol.endsWith(" $descriptors") }
            .relationshipsList
            .map { it.symbol.substringAfterLast(' ') }
}
