package org.scip_code.scip_java.resolver

import java.io.File
import java.nio.file.Path
import java.{util as ju}

import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.control.NonFatal

import coursier.cache.Cache
import coursier.core.{Publication, Resolution, VariantPublication}
import coursier.parse.RepositoryParser
import coursier.util.{Artifact, Task}
import coursier.version.VersionConstraint
import coursier.{Artifacts, Classifier, Dependency, Fetch, Module, ModuleName, Organization, Repository, Resolve}

/** One jar of a resolved classpath and the coordinates it is published under.
  *
  * The types handed to scip-java are plain classes of Java types, as in `TastyToScip.Result`:
  * a case class extends `scala.Product`, which Kotlin cannot resolve without a Scala library
  * of its own on its compile classpath.
  */
final class ResolvedJar(
  val groupId: String,
  val artifactId: String,
  val version: String,
  val path: Path,
)

/** A published artifact's own jar, and the jars of its transitive dependencies. */
final class ResolvedArtifact(val binaryJar: Path, val dependencies: ju.List[ResolvedJar])

/** Resolution failed: an unknown artifact, an unreachable repository, a bad repository. */
final class ResolutionFailed(message: String, cause: Throwable) extends Exception(message, cause)

/** Fetches a published artifact's jars from Maven repositories. */
trait ArtifactResolver {

  /** The artifact's own jar, without resolving its transitive dependencies. */
  @throws[ResolutionFailed]
  def binaryJar(groupId: String, artifactId: String, version: String): Path

  /** The artifact's transitive dependencies' jars, versions as resolved. */
  @throws[ResolutionFailed]
  def dependencies(groupId: String, artifactId: String, version: String): ju.List[ResolvedJar]

  /** The artifact's jar and its transitive dependencies' jars, versions as resolved. */
  @throws[ResolutionFailed]
  def resolve(groupId: String, artifactId: String, version: String): ResolvedArtifact

  /** The artifact's sources jar, or empty when it publishes none. */
  @throws[ResolutionFailed]
  def sources(groupId: String, artifactId: String, version: String): ju.Optional[Path]
}

object ArtifactResolver {

  /** Resolves with coursier against `repositories`, written in coursier's syntax (a URL,
    * `central`, `ivy2Local`, ...), after its default ones when `withDefaults` is set: Maven
    * Central and the local Ivy repository, or whatever `COURSIER_REPOSITORIES` lists instead.
    * Credentials and mirrors come from coursier's own configuration, and downloads land in its
    * cache, so a second run is offline.
    *
    * Throws [[ResolutionFailed]] for a repository it cannot parse.
    */
  @throws[ResolutionFailed]
  def instance(repositories: ju.List[String], withDefaults: Boolean): ArtifactResolver = {
    val listed: List[Repository] = repositories.asScala.toList.map { input =>
      RepositoryParser
        .repository(input)
        .fold(error => throw new ResolutionFailed(s"invalid repository '$input': $error", null), identity)
    }
    val defaults: Seq[Repository] = if (withDefaults) Resolve.defaultRepositories else Nil
    if (defaults.isEmpty && listed.isEmpty)
      throw new ResolutionFailed("no repository to resolve from", null)
    new CoursierResolver(defaults ++ listed)
  }

  private final class CoursierResolver private[ArtifactResolver] (repositories: Seq[Repository])
      extends ArtifactResolver {

    def binaryJar(groupId: String, artifactId: String, version: String): Path = {
      val root: Dependency = nonTransitive(dependency(groupId, artifactId, version))
      val result: Fetch.Result = runFetch(s"$groupId:$artifactId:$version", fetch(root))
      val jars: List[(Dependency, Either[VariantPublication, Publication], Path)] =
        jarEntries(result.detailedArtifacts0)
      jars
        .collectFirst { case (dep, pub, path) if isMainArtifact(dep, pub, root) => path }
        .getOrElse(throw new ResolutionFailed(s"$groupId:$artifactId:$version publishes no jar", null))
    }

    def dependencies(groupId: String, artifactId: String, version: String): ju.List[ResolvedJar] = {
      val coordinates: String = s"$groupId:$artifactId:$version"
      val root: Dependency = dependency(groupId, artifactId, version)
      val resolution: Resolution = runFetch(coordinates, fetch(root).withMainArtifacts(false)).resolution
      val depArtifacts: Seq[(Dependency, Either[VariantPublication, Publication], Artifact)] =
        Artifacts
          .artifacts0(
            resolution = resolution,
            classifiers = Set.empty,
            attributes = Nil,
            mainArtifactsOpt = Some(true),
            artifactTypesOpt = None,
            classpathOrder = true,
          )
          .filterNot { case (dep, pub, _) => isMainArtifact(dep, pub, root) }
      val cache: Cache[Task] = Cache.default
      val tasks: Seq[Task[(Dependency, Option[File])]] = depArtifacts.map { case (dep, _, artifact) =>
        cache.file(artifact).run.flatMap {
          case Right(file)                  => Task.point((dep, Some(file)))
          case Left(_) if artifact.optional => Task.point((dep, None))
          case Left(err)                    => Task.fail(err)
        }
      }
      val fetched: Seq[(Dependency, Option[File])] =
        try Task.gather.gather(tasks).unsafeRun()(using cache.ec)
        catch {
          case NonFatal(e) => throw new ResolutionFailed(s"failed to fetch $coordinates: ${e.getMessage}", e)
        }
      val resolved: List[ResolvedJar] = fetched.toList.collect {
        case (dep, Some(file)) if file.getName.endsWith(".jar") =>
          toResolvedJar(resolution, dep, file.toPath)
      }
      resolved.asJava
    }

    def resolve(groupId: String, artifactId: String, version: String): ResolvedArtifact = {
      val root: Dependency = dependency(groupId, artifactId, version)
      val result: Fetch.Result = runFetch(s"$groupId:$artifactId:$version", fetch(root))
      val jars: List[(Dependency, Either[VariantPublication, Publication], Path)] =
        jarEntries(result.detailedArtifacts0)
      val (own, others) = jars.partition { case (dep, pub, _) => isMainArtifact(dep, pub, root) }
      own match {
        case Nil =>
          throw new ResolutionFailed(s"$groupId:$artifactId:$version publishes no jar", null)
        case (_, _, binary) :: extraOwn =>
          val dependencies: List[ResolvedJar] = (extraOwn ++ others).map { case (dep, _, path) =>
            toResolvedJar(result.resolution, dep, path)
          }
          new ResolvedArtifact(binary, dependencies.asJava)
      }
    }

    def sources(groupId: String, artifactId: String, version: String): ju.Optional[Path] = {
      val sourcesOnly: Fetch[Task] =
        fetch(nonTransitive(dependency(groupId, artifactId, version)))
          .withClassifiers(Set(Classifier.sources))
          .withMainArtifacts(false)
      runFetch(s"$groupId:$artifactId:$version", sourcesOnly).detailedArtifacts0
        .collectFirst {
          case (_, Right(publication), _, file) if publication.classifier == Classifier.sources => file.toPath
        }
        .toJava
    }

    private def fetch(root: Dependency): Fetch[Task] =
      Fetch().withRepositories(repositories).addDependencies(root)

    private def runFetch(what: String, fetch: Fetch[Task]): Fetch.Result =
      try fetch.runResult()
      catch {
        case NonFatal(e) => throw new ResolutionFailed(s"failed to fetch $what: ${e.getMessage}", e)
      }

    private def jarEntries(
      detailed: Seq[(Dependency, Either[VariantPublication, Publication], Artifact, File)]
    ): List[(Dependency, Either[VariantPublication, Publication], Path)] =
      detailed.toList.collect {
        case (dep, pub, _, file) if file.getName.endsWith(".jar") => (dep, pub, file.toPath)
      }

    private def isMainArtifact(
      dep: Dependency,
      pub: Either[VariantPublication, Publication],
      root: Dependency,
    ): Boolean =
      dep.module == root.module && pub.fold(_ => true, _.classifier == Classifier.empty)

    private def toResolvedJar(resolution: Resolution, dep: Dependency, path: Path): ResolvedJar = {
      val version: String =
        resolution.projectCache0
          .get(dep.moduleVersionConstraint)
          .map { case (_, project) => project.actualVersion0.asString }
          .getOrElse(dep.versionConstraint.asString)
      new ResolvedJar(dep.module.organization.value, dep.module.name.value, version, path)
    }
  }

  private def dependency(groupId: String, artifactId: String, version: String): Dependency =
    Dependency(Module(Organization(groupId), ModuleName(artifactId), Map.empty), VersionConstraint(version))

  // Excluding `*:*` is coursier's way of fetching one module without its dependencies.
  private def nonTransitive(dep: Dependency): Dependency =
    dep.withExclusions(Set((Organization("*"), ModuleName("*"))))
}
