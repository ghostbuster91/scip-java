package org.scip_code.scip_java.tasty

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A sources jar is laid out by package, while TASTy records the path a file had in the
  * library's own build. `longestTail` is what joins the two.
  */
class PathTailTest {

  private val sources: List[String] = List(
    "com/monovore/decline/opts.scala",
    "com/monovore/decline/Help.scala",
    "opts.scala",
    "BinCompat.scala",
  )

  @Test
  def matchesABuildRelativePath(): Unit =
    assertEquals(
      Some("com/monovore/decline/opts.scala"),
      TastyToScip.longestTail("core/shared/src/main/scala/com/monovore/decline/opts.scala", sources),
    )

  /** A build that compiled with `-sourceroot` elsewhere records absolute paths. */
  @Test
  def matchesAnAbsolutePath(): Unit =
    assertEquals(
      Some("com/monovore/decline/opts.scala"),
      TastyToScip.longestTail("/home/ci/decline/core/src/main/scala/com/monovore/decline/opts.scala", sources),
    )

  @Test
  def matchesAWindowsPath(): Unit =
    assertEquals(
      Some("com/monovore/decline/Help.scala"),
      TastyToScip.longestTail("C:\\build\\core\\src\\main\\scala\\com\\monovore\\decline\\Help.scala", sources),
    )

  /** A file in the default package sits at the root of the sources jar. */
  @Test
  def matchesAFileAtTheRoot(): Unit =
    assertEquals(
      Some("BinCompat.scala"),
      TastyToScip.longestTail("core/src/main/scala-3/BinCompat.scala", sources),
    )

  /** `opts.scala` at the root is a tail too, but the longer match is the better one. */
  @Test
  def prefersTheLongestTail(): Unit =
    assertEquals(
      Some("opts.scala"),
      TastyToScip.longestTail("core/src/main/scala/opts.scala", sources),
    )

  /** Tails are matched on whole segments, so `Xopts.scala` does not end in `opts.scala`. */
  @Test
  def matchesWholeSegmentsOnly(): Unit =
    assertEquals(None, TastyToScip.longestTail("core/src/main/scala/com/Xopts.scala", sources))

  @Test
  def findsNothingForAFileTheSourcesLack(): Unit =
    assertEquals(None, TastyToScip.longestTail("core/src/main/scala/com/Missing.scala", sources))
}
