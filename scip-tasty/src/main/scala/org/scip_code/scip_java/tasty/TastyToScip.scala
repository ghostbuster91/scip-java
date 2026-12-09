package org.scip_code.scip_java.tasty

import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.{FileSystems, Files, Path}
import java.{util as ju}

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try, Using}

import org.scip_code.scip.{Document, SymbolInformation}
import org.scip_code.scip_java.shared.{ScipShardPaths, ScipShardWriter}
import tastyquery.Classpaths.{Classpath, ClasspathEntry}
import tastyquery.Contexts
import tastyquery.Contexts.Context
import tastyquery.Exceptions.MemberNotFoundException
import tastyquery.Symbols.*
import tastyquery.jdk.ClasspathLoaders

/** Converts Scala 3 TASTy into SCIP shards, one per source file.
  *
  * The shards carry bare descriptor symbols in the same layout the javac and kotlinc
  * plugins write (`<targetroot>/META-INF/scip/<relative-source>.scip`), so `scip-aggregator`
  * qualifies them and resolves references across languages exactly as it already does. This
  * deliberately adds no second aggregation entry point.
  *
  * The entry point is shaped like `SemanticdbToScip`, and follows the same rule that
  * failures are warnings rather than errors: the worst a bad file should cost is its own
  * document, not the whole index.
  */
object TastyToScip {

  /** What one conversion produced.
    *
    * `coveredSources` are source-root-relative paths, which is what
    * `ScipShardPaths.shardPathForRelativeSource` keys on -- a second writer for the same
    * relative path would silently overwrite the shard.
    *
    * Deliberately a plain class rather than a `case class`: a case class extends
    * `scala.Product`, which Kotlin cannot resolve without a scala-library dependency of its
    * own, so returning one would force Scala onto every caller's compile classpath -- the
    * very leak this facade exists to prevent. Every member type here is a Java one.
    */
  final class Result(
    val shardsWritten: Int,
    val warnings: ju.List[String],
    val coveredSources: ju.Set[String],
    val writtenShards: ju.List[Path],
    /** Paths as pickled into TASTy whose source was not indexed because no file could be
      * matched to it. Each also has a warning saying why.
      */
    val unmatchedSources: ju.List[String],
    /** The sources this call described again, as shard variants: ones another project had
      * already written a shard for. Their shards are among `writtenShards`.
      */
    val variantSources: ju.Set[String],
  )

  /** Indexes every Scala 3 class found in `classDirs`.
    *
    * `classpath` must be the full compile classpath, including the JRE: TASTy cannot be
    * made sense of without it. `sourceRoot` is where the paths pickled into TASTy are
    * resolved from, so it must be the `-sourceroot` the project was compiled with.
    *
    * `shardDiscriminator` names the external-symbols shard this call writes. A caller
    * converting one project at a time -- one subproject of a multi-module sbt build, say --
    * must pass a discriminator unique to that project, or each call's shard overwrites the
    * last one's.
    *
    * `skipping` lists source-root-relative paths another project already wrote a shard for.
    * A shard path is a function of the source path alone, so when several projects compile
    * one source -- cross-built subprojects sharing a source directory -- the caller decides
    * which project describes it by converting that one first, and every later call skips it.
    */
  def convert(
    sourceRoot: Path,
    targetRoot: Path,
    classDirs: ju.List[Path],
    classpath: ju.List[Path],
    shardDiscriminator: String,
    skipping: ju.Set[String],
  ): Result =
    convert(sourceRoot, targetRoot, classDirs, classpath, shardDiscriminator, skipping, ju.Set.of())

  /** [[convert]], describing again the sources of `describedElsewhere`: paths another project
    * already wrote a shard for, which this project compiles too. Each gets a shard variant
    * under `shardDiscriminator` (`ScipShardPaths.variantShardPathForRelativeSource`), read
    * from this project's own TASTy, which the aggregator merges into the source's document.
    * So a source two builds share carries the symbols of both, each qualified against its own
    * project's classpath.
    */
  def convert(
    sourceRoot: Path,
    targetRoot: Path,
    classDirs: ju.List[Path],
    classpath: ju.List[Path],
    shardDiscriminator: String,
    skipping: ju.Set[String],
    describedElsewhere: ju.Set[String],
  ): Result =
    run(
      targetRoot,
      classDirs,
      classpath,
      shardDiscriminator,
      new UnderSourceRoot(sourceRoot, skipping.asScala.toSet),
      "TASTy indexing failed, leaving Scala sources to SemanticDB",
      describedElsewhere.asScala.toSet,
    )

  /** [[convert]] for a caller converting a single project, which has nothing to skip. */
  def convert(
    sourceRoot: Path,
    targetRoot: Path,
    classDirs: ju.List[Path],
    classpath: ju.List[Path],
    shardDiscriminator: String,
  ): Result =
    convert(sourceRoot, targetRoot, classDirs, classpath, shardDiscriminator, ju.Set.of())

  /** Indexes a published artifact: the Scala 3 classes in `binaries`, against the sources
    * unpacked from its sources jar into `sourcesRoot`.
    *
    * A sources jar is laid out by package (`com/example/Foo.scala`) while TASTy records where
    * the file sat in the library's own build (`core/src/main/scala/com/example/Foo.scala`),
    * so a recorded path is matched to the file under `sourcesRoot` that is its longest tail;
    * see [[ByPathTail]]. Documents are named by that file's path, since that is the one a
    * reader of the sources jar can open.
    *
    * `classpath` is the artifact's dependencies, without the JRE, which is added here.
    */
  def convertArtifact(
    sourcesRoot: Path,
    targetRoot: Path,
    binaries: ju.List[Path],
    classpath: ju.List[Path],
  ): Result =
    run(
      targetRoot,
      binaries,
      (classpath.asScala.toList ++ jdkClasspath()).asJava,
      "",
      new ByPathTail(sourcesRoot),
      "TASTy indexing failed",
      Set.empty,
    )

  private def run(
    targetRoot: Path,
    classDirs: ju.List[Path],
    classpath: ju.List[Path],
    shardDiscriminator: String,
    locator: SourceLocator,
    failure: String,
    describedElsewhere: Set[String],
  ): Result = {
    val warnings = mutable.ListBuffer.empty[String]
    val covered = mutable.LinkedHashSet.empty[String]
    val variants = mutable.LinkedHashSet.empty[String]
    val shards = mutable.ListBuffer.empty[Path]
    val unmatched = mutable.ListBuffer.empty[String]

    val written: Int =
      try
        convertInto(
          targetRoot,
          classDirs,
          classpath,
          shardDiscriminator,
          locator,
          warnings,
          covered,
          shards,
          unmatched,
          describedElsewhere,
          variants,
        )
      catch {
        // Reading the classpath and initializing the context can both fail -- an unreadable
        // jar, or running out of memory on a very large classpath. Scala indexing failing
        // wholesale must still leave the Java and Kotlin shards already on disk to be
        // aggregated into an index.
        //
        // `NonFatal` rather than `Exception`, because tasty-query reports some malformed
        // input with `assert`, which throws `AssertionError` -- an `Error`, not an
        // `Exception`. Indexing tapir hit exactly that while reading an annotation, and an
        // `Exception` handler let it escape and take the whole run down.
        case NonFatal(e) =>
          warnings += s"$failure: $e"
          0
        case e: StackOverflowError =>
          warnings += s"$failure: $e"
          0
      }

    new Result(
      written,
      warnings.toList.asJava,
      covered.asJava,
      shards.toList.asJava,
      unmatched.toList.asJava,
      variants.asJava,
    )
  }

  private def convertInto(
    targetRoot: Path,
    classDirs: ju.List[Path],
    classpath: ju.List[Path],
    shardDiscriminator: String,
    locator: SourceLocator,
    warnings: mutable.ListBuffer[String],
    covered: mutable.LinkedHashSet[String],
    shards: mutable.ListBuffer[Path],
    unmatched: mutable.ListBuffer[String],
    describedElsewhere: Set[String],
    variants: mutable.LinkedHashSet[String],
  ): Int = {
    var written: Int = 0
    val defined = mutable.HashSet.empty[String]
    val referenced = mutable.LinkedHashMap.empty[String, Symbol]
    val projectEntries: List[Path] = classDirs.asScala.toList
    val entries: Classpath = ClasspathLoaders.read(projectEntries ++ classpath.asScala.toList)
    // `findSymbolsByClasspathEntry` compares entries by `equals`, so the instances handed to
    // `initialize` are the ones that must be passed back in. `read` preserves input order,
    // so the project entries are the first `classDirs.size`.
    val projectCount: Int = projectEntries.size
    given Context = Contexts.Context.initialize(entries)
    given JavaOrderLookup = JavaOrderLookup(Some(new JavaMethodOrder(entries)))

    val located: List[Located] =
      locator.locate(groupBySource(entries.take(projectCount), warnings), warnings, unmatched)
    for (Located(pickledPath, relativePath, text, classes) <- located) {
      try {
        val indexer = new TastyDocumentIndexer(pickledPath, relativePath, text)
        classes.foreach(cls => cls.tree.foreach(indexer.index))
        val document: Document = indexer.result()
        defined ++= indexer.definedSymbols
        indexer.referencedSymbols.foreach { case (symbol, sym) =>
          referenced.getOrElseUpdate(symbol, sym)
        }
        if (document.getOccurrencesCount > 0) {
          // A source another project already described gets a variant beside that shard,
          // never in its place.
          val again: Boolean = describedElsewhere.contains(relativePath)
          val shard: Path =
            if (again)
              ScipShardPaths.variantShardPathForRelativeSource(
                targetRoot,
                shardDiscriminator,
                Path.of(relativePath),
              )
            else ScipShardPaths.shardPathForRelativeSource(targetRoot, Path.of(relativePath))
          Files.createDirectories(shard.getParent)
          ScipShardWriter.writeShard(shard, document)
          if (again) variants += relativePath else covered += relativePath
          shards += shard
          written += 1
        }
      } catch {
        case e: IOException        => warnings += s"failed to write a shard for $pickledPath: $e"
        // `NonFatal` covers `AssertionError`, which tasty-query throws on some malformed
        // input; an `Exception` handler would let it escape and end the run.
        case NonFatal(e)           => warnings += s"failed to index $pickledPath: $e"
        case e: StackOverflowError => warnings += s"failed to index $pickledPath: $e"
      }
    }

    shards ++= writeExternalSymbols(
      targetRoot,
      shardDiscriminator,
      defined.toSet,
      referenced.toList,
      warnings,
    )
    written
  }

  /** Describes the referenced symbols that no indexed source defines.
    *
    * Scoped to what the sources actually reference, rather than everything the dependency
    * jars contain. Describing whole jars would be enormous -- scala-library alone has tens
    * of thousands of public symbols -- and almost none of it would ever be looked at. What
    * a reader needs is the signature of the library symbol under the cursor, and that is
    * exactly this set.
    *
    * Written as one shard rather than per-source, because an external symbol belongs to no
    * document. `ScipWriter.emitTyped` concatenates `Index` messages, so a chunk carrying
    * only `external_symbols` composes with the per-document ones.
    */
  private def writeExternalSymbols(
    targetRoot: Path,
    shardDiscriminator: String,
    defined: Set[String],
    referenced: List[(String, Symbol)],
    warnings: mutable.ListBuffer[String],
  )(using Context, JavaOrderLookup): Option[Path] = {
    // No clique relationships here: a clique ties together symbols sharing one definition
    // occurrence, and an external symbol has no occurrence in this repository at all.
    val external: List[SymbolInformation] = referenced.collect {
      case (symbol, sym) if !defined.contains(symbol) =>
        scala.util
          .Try(TastyDescriber.describe(sym, symbol, TastyDescriber.displayNameOf(sym)).build())
          .toOption
    }.flatten

    if (external.isEmpty) None
    else {
      // Discriminated by project: a caller converting one project per call -- one
      // subproject of a multi-module sbt build -- would otherwise have each call's shard
      // overwrite the last one's, silently dropping every earlier project's external
      // symbols.
      val suffix: String = if (shardDiscriminator.isEmpty) "" else s"-$shardDiscriminator"
      val shard: Path = targetRoot
        .resolve(ScipShardPaths.SCIP_ROOT)
        .resolve(s"external-symbols-tasty$suffix.scip")
      try {
        Files.createDirectories(shard.getParent)
        ScipShardWriter.writeExternalSymbols(shard, external.asJava)
        Some(shard)
      } catch {
        case e: IOException =>
          warnings += s"failed to write external symbols: $e"
          None
      }
    }
  }

  /** Top-level classes grouped by the source file their tree came from.
    *
    * A file usually defines several top-level classes, and one document has to describe all
    * of them. The grouping key is `SourceFile.path`, which is what TASTy pickled relative to
    * the compile-time `-sourceroot`.
    */
  private def groupBySource(
    projectEntries: List[ClasspathEntry],
    warnings: mutable.ListBuffer[String],
  )(using Context): List[(String, List[ClassSymbol])] = {
    val grouped = mutable.LinkedHashMap.empty[String, mutable.ListBuffer[ClassSymbol]]
    // An entry contributing no packages -- an empty `test-classes` directory, say -- is never
    // registered with the loader, and `findSymbolsByClasspathEntry` throws
    // `UnknownClasspathEntry` for it rather than returning nothing. Skipped silently: a
    // project with no test sources is entirely normal and not worth a warning.
    for (entry <- projectEntries if entry.listAllPackages().nonEmpty) {
      eachRoot(entry, warnings).foreach { cls =>
        try
          cls.tree.foreach { tree =>
            val path: String = tree.pos.sourceFile.path
            if (path.nonEmpty) grouped.getOrElseUpdate(path, mutable.ListBuffer.empty) += cls
          }
        catch {
          case NonFatal(e) =>
            // A TASTy version mismatch surfaces here, lazily, rather than from
            // `ClasspathLoaders.read`. Report it against the class, not the run.
            warnings += s"failed to read the tree of ${cls.displayFullName}: $e"
        }
      }
    }
    grouped.view.mapValues(_.toList).toList
  }

  /** The top-level TASTy classes of one classpath entry, isolating failures to one class.
    *
    * Looks up each `.tasty` file individually via `entry.listAllPackages()` rather than
    * iterating `findSymbolsByClasspathEntry(entry)`: the latter shares one iterator across
    * the entire entry, so a single `AssertionError` from tasty-query aborts enumeration and
    * loses every remaining class in that module. Looking up each `ClassData` with a `.tasty`
    * file independently keeps every sibling class intact and names the failing class in the
    * warning.
    */
  private def eachRoot(
    entry: ClasspathEntry,
    warnings: mutable.ListBuffer[String],
  )(using Context): List[ClassSymbol] = {
    val ctx: Context = summon[Context]
    val roots = mutable.LinkedHashSet.empty[ClassSymbol]
    for {
      pkg <- entry.listAllPackages()
      cd <- pkg.listAllClassDatas() if cd.hasTastyFile
    } {
      val baseName: String = cd.binaryName.stripSuffix("$")
      val fullName: String =
        if (pkg.dotSeparatedName.isEmpty) baseName
        else s"${pkg.dotSeparatedName}.$baseName"
      def lookup(find: String => ClassSymbol): Unit =
        try roots += find(fullName)
        catch {
          case _: MemberNotFoundException => ()
          case NonFatal(e) =>
            warnings += s"failed to read $fullName: $e"
        }
      lookup(ctx.findTopLevelClass)
      lookup(ctx.findTopLevelModuleClass)
    }
    roots.toList
  }

  /** The source-root-relative path for a path as pickled into TASTy, if it is under the root.
    *
    * dotty relativizes source paths against `-sourceroot`, whose default is `"."`, so under
    * sbt -- which compiles with the build root as its working directory -- the pickled path
    * is already build-root-relative. That is not guaranteed though: a build that sets
    * `-sourceroot` elsewhere, or a source outside it, yields an absolute path. Both shapes
    * are accepted here rather than relying on the common case.
    *
    * A source outside the root yields `None`, matching `ScipShardPaths.shardPath`, which
    * returns empty for exactly that case. There is no sensible shard path for such a file.
    */
  private[tasty] def relativize(sourceRoot: Path, pickled: String): Option[String] = {
    val normalizedRoot: Path = sourceRoot.toAbsolutePath.normalize
    val candidate: Path = Path.of(pickled)
    val absolute: Path =
      if (candidate.isAbsolute) candidate.normalize
      else normalizedRoot.resolve(candidate).normalize
    if (!absolute.startsWith(normalizedRoot)) None
    else {
      // Shard paths and `Document.relative_path` are both unix-style regardless of platform.
      val relative: Path = normalizedRoot.relativize(absolute)
      Some((0 until relative.getNameCount).map(relative.getName(_).toString).mkString("/"))
        .filter(_.nonEmpty)
    }
  }

  private def readSource(sourceRoot: Path, relative: String): Option[String] = {
    val file: Path = sourceRoot.resolve(relative)
    if (Files.isRegularFile(file)) Some(new String(Files.readAllBytes(file), StandardCharsets.UTF_8))
    else None
  }

  /** The JRE, which tasty-query requires on the classpath explicitly: it resolves even
    * `java.lang` through the classpath it is given and has no implicit view of the platform.
    */
  private[tasty] def jdkClasspath(): List[Path] = {
    val modulesRoot: Path = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("modules")
    Using.resource(Files.list(modulesRoot)) { stream =>
      stream.iterator().asScala.filter(Files.isDirectory(_)).toList
    }
  }

  /** One source file to index: the path TASTy recorded for it, the path its document is
    * named by, its text, and the top-level classes compiled from it.
    */
  private final case class Located(
    pickledPath: String,
    relativePath: String,
    text: String,
    classes: List[ClassSymbol],
  )

  /** Decides which file each path recorded in TASTy is read from.
    *
    * Every recorded path either becomes a [[Located]] or is reported: a warning saying why,
    * and an entry in `unmatched` -- except a path the caller asked to skip, which is neither.
    */
  private sealed trait SourceLocator {
    def locate(
      groups: List[(String, List[ClassSymbol])],
      warnings: mutable.ListBuffer[String],
      unmatched: mutable.ListBuffer[String],
    )(using Context): List[Located]
  }

  /** A build's own sources: the recorded path is relative to the `-sourceroot` the build
    * compiled with, which is `sourceRoot`.
    */
  private final class UnderSourceRoot(sourceRoot: Path, skipping: Set[String])
      extends SourceLocator {

    def locate(
      groups: List[(String, List[ClassSymbol])],
      warnings: mutable.ListBuffer[String],
      unmatched: mutable.ListBuffer[String],
    )(using Context): List[Located] =
      groups.flatMap { case (pickledPath, classes) =>
        relativize(sourceRoot, pickledPath) match {
          case None =>
            warnings += s"skipping $pickledPath: outside the source root $sourceRoot"
            unmatched += pickledPath
            None
          case Some(relativePath) if skipping.contains(relativePath) =>
            // A project converted earlier already describes this source; see `convert`.
            None
          case Some(relativePath) =>
            Try(readSource(sourceRoot, relativePath)) match {
              case Success(Some(text)) => Some(Located(pickledPath, relativePath, text, classes))
              case Success(None) =>
                warnings += s"skipping $relativePath: no such file under $sourceRoot"
                unmatched += pickledPath
                None
              case Failure(e) =>
                warnings += s"skipping $relativePath: failed to read it: $e"
                unmatched += pickledPath
                None
            }
        }
      }
  }

  /** Sources laid out differently from how they were compiled -- unpacked from a sources jar,
    * which is laid out by package, while TASTy records the path in the library's own build.
    *
    * A recorded path is matched to the file under `sourcesRoot` that is its longest tail, on
    * whole path segments: `core/src/main/scala/com/example/Foo.scala` to
    * `com/example/Foo.scala`. That holds for recorded paths relative to the build's root and
    * absolute ones alike.
    *
    * A cross-built library can compile two files with the same tail into one artifact --
    * `jvm/.../Platform.scala` and `shared/.../Platform.scala` in one package -- of which the
    * sources jar can hold only one. So when several recorded paths claim one file, the file
    * is checked against each one's classes (see [[Fit]]) and goes to the one it fits best;
    * the others are reported. A lone claimant is checked too, so a sources jar from a
    * different release than the binary is reported rather than indexed into nonsense.
    */
  private final class ByPathTail(sourcesRoot: Path) extends SourceLocator {

    def locate(
      groups: List[(String, List[ClassSymbol])],
      warnings: mutable.ListBuffer[String],
      unmatched: mutable.ListBuffer[String],
    )(using Context): List[Located] = {
      val sources: List[String] = scalaSources(sourcesRoot)
      val claims: List[(String, List[ClassSymbol], Option[String])] =
        groups.sortBy(_._1).map { case (pickledPath, classes) =>
          (pickledPath, classes, longestTail(pickledPath, sources))
        }
      claims.foreach {
        case (pickledPath, _, None) =>
          warnings += s"skipping $pickledPath: the sources contain no file at the end of its path"
          unmatched += pickledPath
        case _ => ()
      }
      val byFile: List[(String, List[(String, List[ClassSymbol])])] =
        claims
          .collect { case (pickledPath, classes, Some(file)) => (file, (pickledPath, classes)) }
          .groupBy(_._1)
          .toList
          .sortBy(_._1)
          .map { case (file, claimed) => (file, claimed.map(_._2)) }

      byFile.flatMap { case (file, claimants) =>
        Try(readSource(sourcesRoot, file)) match {
          case Success(Some(text)) =>
            pick(file, text, claimants, warnings, unmatched)
          case other =>
            val reason: String = other.fold(e => s"failed to read it: $e", _ => "it vanished")
            claimants.foreach { case (pickledPath, _) =>
              warnings += s"skipping $pickledPath: matched $file, but $reason"
              unmatched += pickledPath
            }
            None
        }
      }
    }

    /** The claimant `file` describes, if any, reporting every other one. */
    private def pick(
      file: String,
      text: String,
      claimants: List[(String, List[ClassSymbol])],
      warnings: mutable.ListBuffer[String],
      unmatched: mutable.ListBuffer[String],
    )(using Context): Option[Located] = {
      val ranked: List[((String, List[ClassSymbol]), Fit)] =
        claimants
          .map { case claimant @ (pickledPath, classes) =>
            (claimant, Fit.of(pickledPath, classes, text))
          }
          .sortBy { case ((pickledPath, _), fit) => (-fit.matched, pickledPath) }
      val ((bestPath, bestClasses), bestFit) = ranked.head
      if (bestFit.rejects) {
        ranked.foreach { case ((pickledPath, _), _) =>
          warnings += s"skipping $pickledPath: $file in the sources does not match its TASTy"
          unmatched += pickledPath
        }
        None
      } else {
        ranked.tail.foreach { case ((pickledPath, _), _) =>
          warnings += s"skipping $pickledPath: $file in the sources is $bestPath, " +
            "and the sources hold no other file with that path"
          unmatched += pickledPath
        }
        Some(Located(bestPath, file, text, bestClasses))
      }
    }
  }

  /** How well a source text fits the classes TASTy says were compiled from it.
    *
    * `checked` counts the classes whose definition has a recorded position in the file, and
    * `matched` those whose name is written at that position -- the same check the indexer
    * makes before giving a definition an occurrence. Top-level definition wrappers
    * (`Foo$package`) are left out: they are positioned on no name.
    */
  private final case class Fit(matched: Int, checked: Int) {

    /** Every class that could be checked was, and none of them is in the text. */
    def rejects: Boolean = checked > 0 && matched == 0
  }

  private object Fit {

    def of(pickledPath: String, classes: List[ClassSymbol], text: String)(using Context): Fit =
      classes.foldLeft(Fit(0, 0)) { (fit, cls) =>
        // A class whose tree cannot be read is left unchecked rather than failing the file;
        // the indexer reports it when it gets there.
        Try(written(cls, pickledPath, text)).toOption.flatten match {
          case None        => fit
          case Some(found) => Fit(fit.matched + (if (found) 1 else 0), fit.checked + 1)
        }
      }

    /** Whether `cls`'s name is written where TASTy positions it, or `None` if it has no
      * position in this file to check.
      */
    private def written(cls: ClassSymbol, pickledPath: String, text: String)(using
      Context
    ): Option[Boolean] =
      if (cls.name.toString.contains("$package")) None
      else
        cls.tree
          .map(_.pos)
          .filter(pos => !pos.isUnknown && pos.sourceFile.path == pickledPath)
          .map { pos =>
            val name: String = TastyDescriber.sourceName(cls)
            pos.endOffset <= text.length &&
            List(pos.pointOffset, pos.startOffset).exists { at =>
              // A backticked name is positioned on the backtick.
              spells(text, at, name) || spells(text, at + 1, name)
            }
          }

    private def spells(text: String, at: Int, name: String): Boolean =
      at >= 0 && at + name.length <= text.length && text.regionMatches(at, name, 0, name.length)
  }

  /** Of `candidates` -- unix-style relative paths -- the longest one `pickledPath` ends
    * with, on whole path segments.
    */
  private[tasty] def longestTail(pickledPath: String, candidates: List[String]): Option[String] = {
    val recorded: List[String] = segments(pickledPath)
    candidates
      .filter(candidate => recorded.endsWith(segments(candidate)))
      .maxByOption(candidate => segments(candidate).length)
  }

  private def segments(path: String): List[String] =
    path.split("[/\\\\]").toList.filter(segment => segment.nonEmpty && segment != ".")

  /** Every `.scala` file under `root`, as unix-style paths relative to it. */
  private def scalaSources(root: Path): List[String] =
    if (!Files.isDirectory(root)) Nil
    else
      Using.resource(Files.walk(root)) { stream =>
        stream
          .iterator()
          .asScala
          .filter(path => Files.isRegularFile(path) && path.toString.endsWith(".scala"))
          .map { path =>
            val relative: Path = root.relativize(path)
            (0 until relative.getNameCount).map(relative.getName(_).toString).mkString("/")
          }
          .toList
          .sorted
      }
}
