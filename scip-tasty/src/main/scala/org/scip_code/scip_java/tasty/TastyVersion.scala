package org.scip_code.scip_java.tasty

import java.nio.file.Path
import java.util.zip.ZipFile
import java.{util as ju}

import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The range of TASTy versions this build can read, and the Scala 3 versions it implies.
  *
  * tasty-query accepts an older stable minor but **rejects a newer one outright**, so a
  * repository built with a Scala 3 newer than this release supports cannot be indexed from
  * TASTy at all. That is handled by cutting an indexer branch per Scala 3 minor, which only
  * works if the mismatch is reported plainly instead of degrading into a partial index.
  *
  * The constants are duplicated from `tastyquery.reader.tasties.TastyFormat`, which is
  * `private[tasties]`. They are pinned next to the `tasty-query` entry in
  * `libs.versions.toml` so a branch bump is one edit.
  */
object TastyVersion {

  /** TASTy major version tasty-query 1.10.0 reads. */
  val SupportedMajor: Int = 28

  /** Highest TASTy minor version tasty-query 1.10.0 reads. */
  val SupportedMinor: Int = 10

  /** The highest Scala 3 minor this build can index: TASTy 28.N corresponds to Scala 3.N. */
  val SupportedScalaMinor: Int = SupportedMinor

  /**
   * The Scala 3 versions in `scalaVersions` that this build cannot read TASTy for.
   *
   * Takes the versions as reported by the build rather than reading TASTy headers, so the
   * check happens before any work and names what the user has to act on. Versions that are
   * not Scala 3, or that cannot be parsed, are ignored: they are either out of scope or will
   * surface later as a per-class warning.
   */
  def unsupported(scalaVersions: ju.Collection[String]): ju.List[String] =
    scalaVersions.asScala.toList.filter(isUnsupported).distinct.asJava

  private def isUnsupported(version: String): Boolean =
    minorOf(version).exists(_ > SupportedScalaMinor)

  /** The minor of a `3.x.y` version, or `None` if it is not a parseable Scala 3 version. */
  private[tasty] def minorOf(version: String): Option[Int] = {
    val parts = version.split("[.-]")
    if (parts.length < 2 || parts(0) != "3") None
    else parts(1).toIntOption
  }

  /** The version a `.tasty` file declares in its header: `major.minor`, plus a non-zero
    * `experimental` for TASTy written by a nightly or a release candidate.
    */
  final case class Header(major: Int, minor: Int, experimental: Int) {

    /** tasty-query's own rule (`TastyFormat.isVersionCompatible`) for a stable reader: the
      * same major, a minor no newer than its own, and nothing experimental.
      */
    def isReadable: Boolean = major == SupportedMajor && minor <= SupportedMinor && experimental == 0

    override def toString: String =
      if (experimental == 0) s"$major.$minor" else s"$major.$minor-experimental-$experimental"
  }

  /** The header at the start of a `.tasty` file, or `None` if it does not start with one.
    *
    * The layout is the magic number `5CA1AB1F`, then the major, minor and experimental
    * versions as TASTy `Nat`s: big-endian base-128 digits, the last of which has its high
    * bit set.
    */
  def readHeader(bytes: Array[Byte]): Option[Header] = {
    @tailrec
    def nat(at: Int, acc: Long): Option[(Int, Int)] =
      if (at >= bytes.length || acc > Int.MaxValue) None
      else {
        val digit: Int = bytes(at) & 0xff
        val value: Long = (acc << 7) | (digit & 0x7f)
        if ((digit & 0x80) != 0) Option.when(value <= Int.MaxValue)((value.toInt, at + 1))
        else nat(at + 1, value)
      }
    val magic: Boolean =
      bytes.length >= Magic.length && Magic.indices.forall(i => (bytes(i) & 0xff) == Magic(i))
    for {
      _ <- Option.when(magic)(())
      (major, afterMajor) <- nat(Magic.length, 0L)
      (minor, afterMinor) <- nat(afterMajor, 0L)
      (experimental, _) <- nat(afterMinor, 0L)
    } yield Header(major, minor, experimental)
  }

  /** The TASTy versions in `jar` that this build cannot read, sorted, without duplicates.
    *
    * Reads only the header of each `.tasty` entry, so it costs a few bytes per class. A
    * `.tasty` entry without a valid header is reported as `unknown`: tasty-query would
    * reject it just the same.
    */
  def unreadableIn(jar: Path): ju.List[String] =
    Using.resource(new ZipFile(jar.toFile)) { zip =>
      zip
        .entries()
        .asScala
        .filter(entry => !entry.isDirectory && entry.getName.endsWith(".tasty"))
        .flatMap { entry =>
          val bytes: Array[Byte] =
            Using.resource(zip.getInputStream(entry))(_.readNBytes(HeaderPrefixLength))
          readHeader(bytes) match {
            case Some(header) if header.isReadable => None
            case Some(header)                      => Some(header.toString)
            case None                              => Some("unknown")
          }
        }
        .toList
        .distinct
        .sorted
        .asJava
    }

  /** The message to fail with when [[unreadableIn]] found something, naming the versions,
    * the Scala releases that write them and what to do about it.
    */
  def unreadableMessage(jar: Path, versions: ju.List[String]): String = {
    val found: String = versions.asScala.map(describe).mkString(", ")
    s"$jar contains TASTy $found. This build of scip-java reads TASTy up to " +
      s"$SupportedMajor.$SupportedMinor, which is Scala 3.$SupportedScalaMinor, and newer or " +
      "experimental TASTy cannot be read at all. Use the scip-java branch that supports the " +
      "Scala version this artifact was published with."
  }

  private def describe(version: String): String =
    version.split("[.-]").toList match {
      case major :: minor :: Nil if major == SupportedMajor.toString =>
        s"$version (Scala 3.$minor)"
      case major :: minor :: _ if major == SupportedMajor.toString =>
        s"$version (a nightly or release candidate of Scala 3.$minor)"
      case _ => version
    }

  private val Magic: Array[Int] = Array(0x5c, 0xa1, 0xab, 0x1f)

  /** Enough for the magic number and three `Nat`s of up to five bytes each. */
  private val HeaderPrefixLength: Int = 32

  /** The message to fail with, naming the versions and what to do about them. */
  def mismatchMessage(unsupportedVersions: ju.List[String]): String = {
    val versions = unsupportedVersions.asScala.mkString(", ")
    s"This build of scip-java reads TASTy up to $SupportedMajor.$SupportedMinor, " +
      s"which is Scala 3.$SupportedScalaMinor. The build uses Scala $versions, whose TASTy is " +
      "forwards incompatible and cannot be read at all. Use the scip-java branch that " +
      s"supports Scala $versions, or build the repository with Scala 3.$SupportedScalaMinor " +
      "or older."
  }
}
