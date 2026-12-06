package org.scip_code.scip_java.tasty

import java.nio.file.{Files, Path}
import java.util.zip.{ZipEntry, ZipOutputStream}

import scala.jdk.CollectionConverters.*
import scala.util.Using

import org.junit.jupiter.api.Assertions.{assertEquals, assertFalse, assertTrue}
import org.junit.jupiter.api.Test

/** TASTy accepts an older stable minor but rejects a newer one outright, so the check has to
  * be one-sided: only versions *above* the supported minor are a problem.
  */
class TastyVersionTest {

  @Test
  def acceptsTheSupportedMinorAndOlder(): Unit = {
    assertEquals(
      List.empty[String],
      TastyVersion.unsupported(List("3.3.9", "3.7.4", s"3.${TastyVersion.SupportedScalaMinor}.0").asJava).asScala.toList,
    )
  }

  @Test
  def rejectsANewerMinor(): Unit = {
    val newer: String = s"3.${TastyVersion.SupportedScalaMinor + 1}.0"
    assertEquals(List(newer), TastyVersion.unsupported(List(newer).asJava).asScala.toList)
  }

  /** Scala 2 is out of scope and has no TASTy, so it is not a TASTy version mismatch. */
  @Test
  def ignoresScala2(): Unit = {
    assertEquals(
      List.empty[String],
      TastyVersion.unsupported(List("2.13.16").asJava).asScala.toList,
    )
  }

  @Test
  def ignoresUnparseableVersions(): Unit = {
    assertEquals(
      List.empty[String],
      TastyVersion.unsupported(List("", "not-a-version", "3").asJava).asScala.toList,
    )
  }

  /** A release candidate of a newer minor is still unreadable. */
  @Test
  def rejectsAPrereleaseOfANewerMinor(): Unit = {
    val newer: String = s"3.${TastyVersion.SupportedScalaMinor + 1}.0-RC1"
    assertEquals(List(newer), TastyVersion.unsupported(List(newer).asJava).asScala.toList)
  }

  /** The message has to name the versions and the way out, since it is the only thing the
    * user sees before the run stops.
    */
  @Test
  def messageNamesTheVersionsAndTheRemedy(): Unit = {
    val message: String = TastyVersion.mismatchMessage(List("3.99.0").asJava)
    assertTrue(message.contains("3.99.0"), message)
    assertTrue(message.contains(s"3.${TastyVersion.SupportedScalaMinor}"), message)
    assertTrue(message.contains("branch"), message)
  }
}

/** The header check that stands in for tasty-query's own, before any class is read: it has to
  * agree with `TastyFormat.isVersionCompatible`, or an artifact is either refused needlessly
  * or let through to fail class by class.
  */
class TastyHeaderTest {

  private def header(major: Int, minor: Int, experimental: Int): Array[Byte] =
    Array(0x5c, 0xa1, 0xab, 0x1f).map(_.toByte) ++ nat(major) ++ nat(minor) ++ nat(experimental) ++
      Array.fill[Byte](16)(0)

  /** A TASTy `Nat`: big-endian base-128 digits, the last one flagged with the high bit. */
  private def nat(value: Int): Array[Byte] = {
    val digits: List[Int] =
      Iterator.iterate(value)(_ >>> 7).takeWhile(_ > 0).map(_ & 0x7f).toList.reverse match {
        case Nil  => List(0)
        case some => some
      }
    (digits.init :+ (digits.last | 0x80)).map(_.toByte).toArray
  }

  @Test
  def readsAStableHeader(): Unit =
    assertEquals(
      Some(TastyVersion.Header(28, 3, 0)),
      TastyVersion.readHeader(header(28, 3, 0)),
    )

  /** A minor of 128 or more takes two digits, which a one-byte read would get wrong. */
  @Test
  def readsMultiDigitNats(): Unit =
    assertEquals(
      Some(TastyVersion.Header(28, 200, 1)),
      TastyVersion.readHeader(header(28, 200, 1)),
    )

  @Test
  def rejectsAMissingMagicNumber(): Unit =
    assertEquals(None, TastyVersion.readHeader(Array[Byte](0xca.toByte, 0xfe.toByte, 0, 0, 0x80.toByte)))

  @Test
  def rejectsATruncatedHeader(): Unit =
    assertEquals(None, TastyVersion.readHeader(header(28, 3, 0).take(5)))

  @Test
  def readsTheSupportedMinorAndOlder(): Unit = {
    assertTrue(TastyVersion.Header(TastyVersion.SupportedMajor, 0, 0).isReadable)
    assertTrue(
      TastyVersion.Header(TastyVersion.SupportedMajor, TastyVersion.SupportedMinor, 0).isReadable
    )
  }

  @Test
  def refusesANewerMinorAnExperimentalOneAndAnotherMajor(): Unit = {
    import TastyVersion.{SupportedMajor, SupportedMinor}
    assertFalse(TastyVersion.Header(SupportedMajor, SupportedMinor + 1, 0).isReadable)
    assertFalse(TastyVersion.Header(SupportedMajor, SupportedMinor, 1).isReadable)
    assertFalse(TastyVersion.Header(SupportedMajor, 1, 2).isReadable)
    assertFalse(TastyVersion.Header(SupportedMajor + 1, 0, 0).isReadable)
  }

  @Test
  def listsTheUnreadableVersionsInAJar(): Unit = {
    val jar: Path = Files.createTempFile("tasty-headers", ".jar")
    try {
      val newer: Int = TastyVersion.SupportedMinor + 1
      Using.resource(new ZipOutputStream(Files.newOutputStream(jar))) { zip =>
        def put(name: String, bytes: Array[Byte]): Unit = {
          zip.putNextEntry(new ZipEntry(name))
          zip.write(bytes)
          zip.closeEntry()
        }
        put("a/Old.tasty", header(28, 3, 0))
        put("a/New.tasty", header(28, newer, 0))
        put("a/Nightly.tasty", header(28, newer, 2))
        put("a/Again.tasty", header(28, newer, 0))
        put("a/Broken.tasty", Array[Byte](1, 2, 3))
        put("a/NotTasty.class", Array[Byte](1, 2, 3))
      }
      val found: List[String] = TastyVersion.unreadableIn(jar).asScala.toList
      assertEquals(List(s"28.$newer", s"28.$newer-experimental-2", "unknown"), found)

      val message: String = TastyVersion.unreadableMessage(jar, found.asJava)
      assertTrue(message.contains(s"28.$newer (Scala 3.$newer)"), message)
      assertTrue(message.contains(s"nightly or release candidate of Scala 3.$newer"), message)
      assertTrue(message.contains(s"Scala 3.${TastyVersion.SupportedScalaMinor}"), message)
    } finally Files.deleteIfExists(jar)
  }
}
