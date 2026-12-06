package org.scip_code.scip_java.artifact

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import org.scip_code.scip_java.buildtools.ClasspathEntry

/** The Maven coordinates `group:artifact:version` an artifact is published under. */
data class MavenCoordinates(val groupId: String, val artifactId: String, val version: String) {

    override fun toString(): String = "$groupId:$artifactId:$version"

    /** The package the aggregator attributes the classfiles of [entry] to. */
    fun of(entry: Path): ClasspathEntry = ClasspathEntry(entry, groupId, artifactId, version)

    companion object {
        /** Parses `group:artifact:version`, or returns `null` if [text] is not of that shape. */
        fun parse(text: String): MavenCoordinates? {
            val parts = text.split(':')
            val valid =
                parts.size == 3 && parts.all { it.isNotEmpty() && it.none(Char::isWhitespace) }
            return if (valid) MavenCoordinates(parts[0], parts[1], parts[2]) else null
        }
    }
}

/**
 * One entry of the artifact's compile classpath. Without [coordinates] it is still read to make
 * sense of the sources, but symbols it defines cannot be attributed to a package.
 */
data class ArtifactDependency(val path: Path, val coordinates: MavenCoordinates?) {
    fun toClasspathEntry(): ClasspathEntry? = coordinates?.of(path)
}

/** A dependency file `index-artifact` cannot make sense of. */
class MalformedDependencies(message: String) : Exception(message)

object ArtifactDependencies {

    /**
     * Parses a dependency file: one entry per line, either `group ⇥ artifact ⇥ version ⇥ path` --
     * the format of the `dependencies.txt` files scip-java writes into a targetroot -- or a bare
     * path. Blank lines and lines starting with `#` are skipped. Relative paths resolve against
     * [base].
     */
    fun parse(file: Path, base: Path): List<ArtifactDependency> =
        Files.readAllLines(file, StandardCharsets.UTF_8).withIndex().mapNotNull { (index, raw) ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
            val fields = line.split('\t').map { it.trim() }
            when (fields.size) {
                1 -> ArtifactDependency(base.resolve(fields[0]).normalize(), null)
                4 -> {
                    val (groupId, artifactId, version, path) = fields
                    val coordinates =
                        MavenCoordinates.parse("$groupId:$artifactId:$version")
                            ?: throw MalformedDependencies(
                                "$file:${index + 1}: '$groupId', '$artifactId' and '$version' " +
                                    "are not Maven coordinates"
                            )
                    ArtifactDependency(base.resolve(path).normalize(), coordinates)
                }
                else ->
                    throw MalformedDependencies(
                        "$file:${index + 1}: expected 'group<TAB>artifact<TAB>version<TAB>path' " +
                            "or a bare path, got ${fields.size} tab-separated fields"
                    )
            }
        }
}
