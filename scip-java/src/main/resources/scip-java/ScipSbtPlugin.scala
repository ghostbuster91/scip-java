// scip-java's sbt integration.
//
// `scip-java index` copies this file into a temporary directory and points sbt
// at it with `-Dsbt.global.plugins`, so an sbt build can be indexed without
// modifying any file in the repository. sbt compiles the sources of its global
// plugins directory itself, which is why this ships as a source file rather
// than as a published plugin.
//
// The plugin does three things:
//
//   1. Points `javaHome` at the `javac` wrapper that scip-java generated. zinc
//      forks `$javaHome/bin/javac` for every Java compilation whenever
//      `javaHome` is set, and that wrapper injects `-Xplugin:scip` into the
//      compiler options.
//   2. Writes the Maven coordinates of every project and of the jars on its
//      classpath to a `*.dependencies.txt` file in the targetroot, which
//      scip-java reads to enable cross-repository navigation.
//   3. Writes the `semanticdbTargetRoot` of every project to a
//      `*.semanticdb-roots.txt` file, which is where scip-java looks for the
//      SemanticDB files it converts into shards to index Scala sources.
//      Emitting them is sbt's own `semanticdbEnabled`, turned on by passing
//      `-Dsbt.semanticdb=true`, so this plugin only reports the locations.
//   4. Writes the class directories and compile classpath of every Scala 3
//      project to `*.tasty-roots.txt` and `*.tasty-classpath.txt`, which is how
//      scip-java finds the TASTy it indexes Scala 3 sources from. TASTy needs no
//      compiler flag -- every Scala 3 compilation emits it beside the class
//      files -- so this reports locations only, as in (3). The classpath goes
//      with it because TASTy cannot be read without one.
//   5. Writes the class directories of every project to `*.class-dirs.txt`, and
//      its Scala version, the build's default and its platform to
//      `*.scala-version.txt`. The first tells scip-java which project compiled a
//      Java source -- the one whose class directory holds its classes -- so that
//      source is attributed against that project's classpath. The second decides
//      which project describes a source that several cross-built projects
//      compile first: a JVM one before a Scala.js or Scala Native one, and among
//      those the one on the build's default Scala version. The others describe
//      it again, and the index's document for it carries the symbols of each.
//   6. Writes the other names every project's package is published under to a
//      `*.aliases.txt` file: its artifact at the other Scala versions it is
//      cross-built for, and the artifacts of the projects that build the same
//      module for another platform or Scala version. A build that is not
//      indexed (a Scala version `scipCompileAll` was not run at) is a name
//      nothing defines, which a consumer may still carry. scip-java itself does
//      not read the file: it is for whatever uploads the index, to join the
//      names.
//
// Both paths arrive as the `scip.javaHome` and `scip.targetroot` system
// properties. Each is optional: without them the plugin is a no-op, which keeps
// a stale global plugins directory from breaking an unrelated build.
import sbt._
import sbt.Keys._

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

object ScipSbtPlugin extends AutoPlugin {

  // `allRequirements` plus a `JvmPlugin` requirement means: enable for every
  // project that compiles JVM sources, without the build opting in.
  override def trigger = allRequirements
  override def requires = plugins.JvmPlugin

  private val scipJavaHome: Option[File] = sys.props.get("scip.javaHome").map(file)
  private val scipTargetroot: Option[Path] = sys.props.get("scip.targetroot").map(Paths.get(_))

  object autoImport {
    val scipWriteDependencies = taskKey[Unit](
      "Writes the Maven coordinates of this project and its dependencies for scip-java."
    )
    val scipWriteSemanticdbRoots = taskKey[Unit](
      "Writes the directories scalac emits SemanticDB files into for scip-java."
    )
    val scipWriteTastyRoots = taskKey[Unit](
      "Writes the class directories holding TASTy, and the compile classpath, for scip-java."
    )
  }
  import autoImport._

  override def globalSettings: Seq[Setting[?]] = Seq(commands += scipCompileAll)

  override def projectSettings: Seq[Setting[?]] =
    // Leave `javaHome` alone when the property is missing: there is no wrapper
    // to point it at, and overriding it with `None` would discard a build's own
    // value for no reason.
    scipJavaHome.toList.map(home => javaHome := Some(home)) ++
      Seq(
        scipWriteDependencies := writeDependencies.value,
        scipWriteSemanticdbRoots := writeSemanticdbRoots.value,
        scipWriteTastyRoots := writeTastyRoots.value,
        // `scipCompileAll` names every project it wants, so aggregation can only
        // pull back in the projects it deliberately left out: the rows built at
        // another Scala version. Asking an aggregating project for `compile` would
        // otherwise reach all of them.
        clean / aggregate := false,
        compile / aggregate := false,
        scipWriteDependencies / aggregate := false,
        scipWriteSemanticdbRoots / aggregate := false,
        scipWriteTastyRoots / aggregate := false,
      )

  /**
   * The plugins that make a project a Scala.js or a Scala Native one, by label, which is the fully
   * qualified name of the plugin object, so that this plugin keeps compiling without either on its
   * classpath.
   *
   * Such a project is indexed like any other. It may be a module of its own (a browser front end),
   * and its references to the libraries it uses are then found nowhere else. Or it is the other
   * platform of a cross-project, which shares most of its sources with the JVM one: a shard is
   * named by its source's path, so the JVM project writes a shared source's shard
   * (`*.scala-version.txt`), and the platform project describes it again in a variant, which
   * `scip-java` merges in. The source's document then defines each class under both artifacts.
   */
  private val nonJvmPlatformPlugins = Map(
    "org.scalajs.sbtplugin.ScalaJSPlugin" -> "sjs1",
    "scala.scalanative.sbtplugin.ScalaNativePlugin" -> "native",
  )

  /**
   * The platform a project is built for, `jvm` unless something says otherwise. sbt 2 states it on
   * the module or as the project's `platform`; a plugin written for sbt 1 keeps it inside the
   * cross version, and is then recognised by its name.
   */
  private def platformOf(
      module: ModuleID,
      setting: Option[String],
      autoPlugins: Seq[AutoPlugin],
  ): String =
    module.platformOpt
      .orElse(setting)
      .filter(name => name.nonEmpty && name != "jvm")
      .orElse(autoPlugins.map(_.label).collectFirst(nonJvmPlatformPlugins))
      .getOrElse("jvm")

  /**
   * The artifact a project publishes `module` as at one Scala version. sbt 2 keeps a platform
   * (`sjs1`, `native0.5`) beside the cross version, on the module or as the project's `platform`,
   * and names the artifact with the platform's suffix before the Scala one. A plugin written for
   * sbt 1 puts it inside the cross version instead, which `CrossVersion` then applies by itself.
   */
  private def publishedModule(module: ModuleID, platformSetting: Option[String], full: String): ModuleID = {
    val onPlatform = module.platformOpt
      .orElse(platformSetting)
      .filter(name => name.nonEmpty && name != "jvm")
      .fold(module)(name => module.withName(module.name + "_" + name))
    CrossVersion(full, CrossVersion.binaryScalaVersion(full))(onPlatform)
  }

  /**
   * Compiles every project of every build in the session, including the ones the root project does
   * not aggregate. Each phase is a single `all` command so that sbt runs the tasks it contains in
   * parallel.
   *
   * Takes an optional Scala version to index a cross-built repository at. Given one, it switches to
   * that version and leaves out the projects that do not list it in `crossScalaVersions` — the same
   * projects `++` itself leaves behind. Compiling those too is not an option: they would keep their
   * old Scala version while their dependencies switched, so their classpath would mix two
   * incompatible Scala versions and nothing would compile.
   */
  private def scipCompileAll: Command =
    Command.args("scipCompileAll", "[<scala-version>]") { (state, args) =>
      val requestedScalaVersion = args.headOption.filter(_.nonEmpty)
      val structure = Project.extract(state).structure

      // Mirrors sbt's own reading of the setting, where an empty
      // `crossScalaVersions` means the project is built at one version only.
      def crossVersions(ref: ProjectRef): Seq[String] =
        (ref / crossScalaVersions).get(structure.data).getOrElse(Nil) match {
          case Nil      => (ref / scalaVersion).get(structure.data).toSeq
          case versions => versions
        }

      def isIndexable(project: ResolvedProject, ref: ProjectRef): Boolean =
        project.autoPlugins.contains(plugins.JvmPlugin) &&
          requestedScalaVersion.forall(crossVersions(ref).contains)

      val projects = structure.allProjectPairs.collect {
        case (project, ref) if isIndexable(project, ref) => "{" + ref.build + "}" + ref.project
      }
      // Switch first, so the projects selected above compile at the requested
      // version. Issued even when nothing matched, so that sbt reports why.
      val switch = requestedScalaVersion.map("++" + _).toList
      if (projects.isEmpty) switch ::: state
      else {
        // Clean first, so incremental compilation cannot skip sources that an
        // earlier build already compiled, and so that cleaning a project cannot
        // wipe the targetroot from underneath the shards we are about to write.
        val clean = all(projects.map(_ + "/clean"))
        val compile = all(projects.flatMap { project =>
          List(
            project + "/Compile/compile",
            project + "/Test/compile",
            project + "/scipWriteDependencies",
            project + "/scipWriteSemanticdbRoots",
            project + "/scipWriteTastyRoots",
          )
        })
        switch ::: List(clean, compile) ::: state
      }
    }

  private def all(tasks: Seq[String]): String = ("all" +: tasks).mkString(" ")

  private def writeDependencies: Def.Initialize[Task[Unit]] = Def.task {
    val converter = fileConverter.value
    val projectId = thisProject.value.id
    val base = baseDirectory.value
    val classpath =
      (Compile / externalDependencyClasspath).value ++ (Test / externalDependencyClasspath).value

    val lines = scala.collection.mutable.LinkedHashSet.empty[String]
    def add(org: String, name: String, revision: String, entry: String): Unit =
      lines += List(org, name, revision, entry).mkString("\t")

    // The project's own coordinates first, so that the symbols it defines can
    // be resolved from other repositories, under the name of the published
    // artifact: `example` -> `example_3`, or `example_sjs1_3` for Scala.js.
    val projectModule =
      publishedModule(projectID.value, platform.?.value, scalaVersion.value)
    add(
      projectModule.organization,
      projectModule.name,
      projectModule.revision,
      (Compile / classDirectory).value.toString,
    )
    classpath.foreach { entry =>
      // Entries without this metadata are the outputs of other projects in the
      // build, which write their own coordinates above.
      entry.get(Keys.moduleIDStr).foreach { serialized =>
        val module = Classpaths.moduleIdJsonKeyFormat.read(serialized)
        add(
          module.organization,
          module.name,
          module.revision,
          converter.toPath(entry.data).toString,
        )
      }
    }

    write(projectId, base, ".dependencies.txt", lines.toSeq)
    write(projectId, base, ".dependency-scopes.txt", dependencyScopes.value)
    write(projectId, base, ".aliases.txt", packageAliases.value)
    write(
      projectId,
      base,
      ".class-dirs.txt",
      Seq((Compile / classDirectory).value.toString, (Test / classDirectory).value.toString).distinct,
    )
    // The project's version, then the build's: `ThisBuild / scalaVersion` is what a project
    // that does not choose its own compiles with, which is what "default" means here. Then
    // its platform, since a source a JVM project shares with another platform's is the JVM
    // one's to describe.
    write(
      projectId,
      base,
      ".scala-version.txt",
      Seq(
        scalaVersion.value,
        (ThisBuild / scalaVersion).value,
        platformOf(projectID.value, platform.?.value, thisProject.value.autoPlugins),
      ),
    )
  }

  /**
   * The project's external dependencies, each with the narrowest Maven scope that describes where
   * sbt puts it: `compile` (compile and runtime classpaths), `provided` (compile only), `runtime`
   * (runtime only) or `test` (the test classpath only). Lines are `group ⇥ artifact ⇥ version ⇥
   * scope`.
   *
   * Not part of `*.dependencies.txt`, whose four columns scip-java and other readers parse as they
   * are, and named so that it does not end in `dependencies.txt`, which scip-java globs for.
   * scip-java itself does not read it: it is for whatever uploads the index, to tell a library a
   * build ships from one only its tests use.
   */
  private def dependencyScopes: Def.Initialize[Task[Seq[String]]] = Def.task {
    type Module = (String, String, String)
    def modules(classpath: Classpath): Seq[Module] =
      classpath.flatMap(_.get(Keys.moduleIDStr)).map { serialized =>
        val module = Classpaths.moduleIdJsonKeyFormat.read(serialized)
        (module.organization, module.name, module.revision)
      }
    val compile = modules((Compile / externalDependencyClasspath).value)
    val runtime = modules((Runtime / externalDependencyClasspath).value)
    val test = modules((Test / externalDependencyClasspath).value)
    val compileSet = compile.toSet
    val runtimeSet = runtime.toSet
    def scope(module: Module): String =
      if (compileSet(module) && runtimeSet(module)) "compile"
      else if (compileSet(module)) "provided"
      else if (runtimeSet(module)) "runtime"
      else "test"
    (compile ++ runtime ++ test).distinct.map { module =>
      val (org, name, revision) = module
      List(org, name, revision, scope(module)).mkString("\t")
    }
  }

  /**
   * The other names this project's package is published under, one pair to a line: `maven/<group>/<
   * artifact> ⇥ maven/<group>/<artifact>`, as a SCIP symbol's package field spells them.
   *
   * A cross-built library is one package under several artifact names (`foo_3`, `foo_2.13`,
   * `foo_sjs1_3`), and an index is built for one of them. A consumer of another build then names
   * a package that nothing defines, and its references are not counted with the others'. Whatever
   * uploads the index reads this file to say that the names are one package.
   *
   * Read from settings, without compiling anything:
   *
   *   - this project's artifact at every version in `crossScalaVersions`;
   *   - the artifacts of every other project of the build with this project's organization and
   *     module name: its Scala.js or Scala Native platform, and a row built at another Scala
   *     version.
   *
   * A pair is written smaller name first, so that two projects that are each other's build write
   * the same line. A project published under one name writes none.
   */
  private def packageAliases: Def.Initialize[Task[Seq[String]]] = Def.task {
    val structure = buildStructure.value
    val self = thisProjectRef.value
    val own = projectID.value

    def packageName(module: ModuleID): String = "maven/" + module.organization + "/" + module.name

    def publishedAt(ref: ProjectRef, module: ModuleID, full: String): String =
      packageName(publishedModule(module, (ref / platform).get(structure.data), full))

    // Mirrors `scipCompileAll`: an empty `crossScalaVersions` means one version only.
    def published(ref: ProjectRef): Seq[String] =
      (ref / projectID).get(structure.data).toSeq.flatMap { module =>
        val versions =
          (ref / crossScalaVersions).get(structure.data).getOrElse(Nil) match {
            case Nil      => (ref / scalaVersion).get(structure.data).toSeq
            case declared => declared
          }
        versions.map(publishedAt(ref, module, _))
      }

    def sameModule(ref: ProjectRef): Boolean =
      (ref / projectID)
        .get(structure.data)
        .exists(other => other.organization == own.organization && other.name == own.name)

    val current = publishedAt(self, own, scalaVersion.value)
    val builds = structure.allProjectRefs.filter(ref => ref == self || sameModule(ref))
    builds
      .flatMap(published)
      .distinct
      .filter(_ != current)
      .map(other => List(current, other).sorted.mkString("\t"))
      .sorted
  }

  /**
   * Reports where scalac writes its SemanticDB output. scip-java converts those files into SCIP
   * shards, which is how Scala sources end up in the index; `semanticdbEnabled` itself is turned on
   * with `-Dsbt.semanticdb=true` on the command line.
   *
   * The paths are reported rather than guessed because `semanticdbTargetRoot` is configurable and
   * its default depends on sbt's target layout.
   */
  private def writeSemanticdbRoots: Def.Initialize[Task[Unit]] = Def.task {
    val roots = Seq((Compile / semanticdbTargetRoot).value, (Test / semanticdbTargetRoot).value)
    write(
      thisProject.value.id,
      baseDirectory.value,
      ".semanticdb-roots.txt",
      roots.map(_.toString).distinct,
    )
  }

  /**
   * Reports where the Scala 3 compiler put its TASTy, and the classpath needed to read it.
   *
   * Unlike SemanticDB, TASTy needs no compiler flag -- every Scala 3 compilation emits it next to
   * the class files -- so only the locations have to be reported. The classpath is reported too
   * because TASTy cannot be interpreted without one: it leaves the types of most subexpressions
   * implicit, to be reconstructed from the classpath.
   *
   * Only Scala 3 rows are reported. Scala 2 emits no TASTy at all, and reporting its class
   * directory would make scip-java read a directory it can find nothing in.
   */
  private def writeTastyRoots: Def.Initialize[Task[Unit]] = Def.task {
    val converter = fileConverter.value
    val projectId = thisProject.value.id
    val base = baseDirectory.value
    val isScala3 = scalaBinaryVersion.value == "3"

    val classDirs =
      if (isScala3)
        Seq((Compile / classDirectory).value.toString, (Test / classDirectory).value.toString)
      else Seq.empty
    val classpath =
      if (isScala3)
        ((Compile / dependencyClasspath).value ++ (Test / dependencyClasspath).value)
          .map(entry => converter.toPath(entry.data).toString)
      else Seq.empty

    write(projectId, base, ".tasty-roots.txt", classDirs.distinct)
    write(projectId, base, ".tasty-classpath.txt", classpath.distinct)
  }

  /**
   * Writes one file per project into the targetroot, because sbt runs these tasks in parallel and
   * scip-java globs for the suffix. The base directory goes into the name as well: two builds of a
   * multi-build session can each define a project with the same id.
   */
  private def write(projectId: String, base: File, suffix: String, lines: Seq[String]): Unit =
    scipTargetroot.foreach { targetroot =>
      val name = sanitize(projectId) + "-" + Integer.toHexString(base.toString.hashCode)
      Files.createDirectories(targetroot)
      Files.write(
        targetroot.resolve(name + suffix),
        lines.mkString("", "\n", "\n").getBytes(UTF_8),
      )
    }

  private def sanitize(name: String): String = name.replaceAll("[^a-zA-Z0-9_-]", "_")
}
