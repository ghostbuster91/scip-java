package org.scip_code.scip_java.tasty

import java.nio.file.{Files, Path}

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.junit.jupiter.api.Assertions.{assertEquals, assertTrue}
import org.junit.jupiter.api.{AfterAll, BeforeAll, Test, TestInstance}
import org.scip_code.scip.Index
import org.scip_code.scip_java.shared.ScipShardPaths

/** `TastyToScip.convertArtifact` against a real compilation laid out like a cross-built
  * library: `jvm/` and `shared/` each have a `com/example/Platform.scala`, of which a
  * sources jar can hold only one.
  */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ArtifactConversionTest {

  private val shared: String =
    """package com.example
      |
      |trait SharedPlatform {
      |  def name: String
      |}
      |""".stripMargin

  private val jvm: String =
    """package com.example
      |
      |object JvmPlatform extends SharedPlatform {
      |  def name: String = "jvm"
      |}
      |""".stripMargin

  private val greeter: String =
    """package com.example
      |
      |class Greeter(platform: SharedPlatform) {
      |  def greet(who: String): String = s"hello $who from ${platform.name}"
      |}
      |""".stripMargin

  private val sharedPath: String = "core/shared/src/main/scala/com/example/Platform.scala"
  private val jvmPath: String = "core/jvm/src/main/scala/com/example/Platform.scala"
  private val greeterPath: String = "core/shared/src/main/scala/com/example/Greeter.scala"

  private var work: Path = null
  private var compiled: ParityHarness.Compiled = null

  @BeforeAll
  def compileOnce(): Unit = {
    work = Files.createTempDirectory("tasty-artifact").toRealPath()
    val build: Path = work.resolve("build")
    val files: List[Path] =
      List(sharedPath -> shared, jvmPath -> jvm, greeterPath -> greeter).map { case (path, text) =>
        write(build, path, text)
      }
    compiled = ParityHarness.compile(files, build, work.resolve("out"))
  }

  @AfterAll
  def cleanUp(): Unit =
    if (work != null)
      Using.resource(Files.walk(work)) { paths =>
        paths.iterator().asScala.toList.reverse.foreach(Files.deleteIfExists)
      }

  /** The case the tail alone cannot settle: both recorded paths end in the one file, so it
    * goes to the one whose classes it spells -- here the path sorting *last*, so this does
    * not pass by falling back to the order paths are listed in.
    */
  @Test
  def givesASharedTailToTheFileItFits(): Unit = {
    val result = convert("shared-wins", "com/example/Platform.scala" -> shared)
    assertEquals(
      Set("com/example/Greeter.scala", "com/example/Platform.scala"),
      result.coveredSources.asScala.toSet,
    )
    assertEquals(List(jvmPath), result.unmatchedSources.asScala.toList)
    assertTrue(
      result.warnings.asScala.exists(w => w.contains(jvmPath) && w.contains(sharedPath)),
      result.warnings.toString,
    )
    assertTrue(definitions("shared-wins", "com/example/Platform.scala").contains("com/example/SharedPlatform#"))
  }

  @Test
  def givesItToTheOtherClaimantWhenThatOneFits(): Unit = {
    val result = convert("jvm-wins", "com/example/Platform.scala" -> jvm)
    assertEquals(List(sharedPath), result.unmatchedSources.asScala.toList)
    assertTrue(definitions("jvm-wins", "com/example/Platform.scala").contains("com/example/JvmPlatform."))
  }

  /** A sources jar from another release than the binary is reported, not indexed. */
  @Test
  def refusesAFileThatFitsNoClaimant(): Unit = {
    val result = convert("neither", "com/example/Platform.scala" -> "package com.example\n\nclass Unrelated\n")
    assertEquals(Set(jvmPath, sharedPath), result.unmatchedSources.asScala.toSet)
    assertEquals(Set("com/example/Greeter.scala"), result.coveredSources.asScala.toSet)
  }

  @Test
  def reportsARecordedPathTheSourcesLack(): Unit = {
    val result = convert("missing")
    assertEquals(Set(jvmPath, sharedPath), result.unmatchedSources.asScala.toSet)
    assertTrue(result.warnings.asScala.exists(_.contains("no file at the end of its path")), result.warnings.toString)
  }

  /** Documents are named by their path in the sources jar, which is what a reader can open. */
  @Test
  def namesDocumentsByTheirPathInTheSources(): Unit = {
    convert("naming")
    val documents = Index.parseFrom(Files.readAllBytes(shard("naming", "com/example/Greeter.scala")))
    assertEquals(List("com/example/Greeter.scala"), documents.getDocumentsList.asScala.map(_.getRelativePath).toList)
  }

  /** Converts against a sources jar holding `Greeter.scala` and `sources`. */
  private def convert(name: String, sources: (String, String)*): TastyToScip.Result = {
    val sourcesRoot: Path = work.resolve(name).resolve("sources")
    (("com/example/Greeter.scala" -> greeter) +: sources).foreach { case (path, text) => write(sourcesRoot, path, text) }
    TastyToScip.convertArtifact(
      sourcesRoot,
      work.resolve(name).resolve("target"),
      List(compiled.classes).asJava,
      compiled.classpath.asJava,
    )
  }

  private def shard(name: String, relative: String): Path =
    ScipShardPaths.shardPathForRelativeSource(work.resolve(name).resolve("target"), Path.of(relative))

  private def definitions(name: String, relative: String): Set[String] =
    Index
      .parseFrom(Files.readAllBytes(shard(name, relative)))
      .getDocumentsList
      .asScala
      .flatMap(_.getSymbolsList.asScala.map(_.getSymbol))
      .toSet

  private def write(root: Path, relative: String, text: String): Path = {
    val file: Path = root.resolve(relative)
    Files.createDirectories(file.getParent)
    Files.writeString(file, text)
  }
}
