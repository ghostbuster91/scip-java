package org.scip_code.scip_java.resolver

import java.io.File
import java.nio.file.Path
import java.{util as ju}

import scala.concurrent.duration.Duration
import scala.concurrent.{Await, ExecutionContext}
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.control.NonFatal

import coursier.core.Publication
import coursier.parse.RepositoryParser
import coursier.util.Task
import coursier.{Classifier, Dependency, Fetch, Module, ModuleName, Organization, Repository, Resolve}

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

  /** The artifact's jar and its transitive dependencies' jars, versions as resolved. */
  def resolve(groupId: String, artifactId: String, version: String): ResolvedArtifact

  /** The artifact's sources jar, or empty when it publishes none. */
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

    def resolve(groupId: String, artifactId: String, version: String): ResolvedArtifact = {
      val root: Dependency = dependency(groupId, artifactId, version)
      val jars: List[(Dependency, Path)] =
        fetched(s"$groupId:$artifactId:$version", fetch(root)).collect {
          case (dep, _, file) if file.getName.endsWith(".jar") => (dep, file.toPath)
        }
      val (own, others) = jars.partition { case (dep, _) => dep.module == root.module }
      own.headOption match {
        case None =>
          throw new ResolutionFailed(s"$groupId:$artifactId:$version publishes no jar", null)
        case Some((_, binary)) =>
          val dependencies: List[ResolvedJar] = others.map { case (dep, path) =>
            new ResolvedJar(dep.module.organization.value, dep.module.name.value, dep.version, path)
          }
          new ResolvedArtifact(binary, dependencies.asJava)
      }
    }

    def sources(groupId: String, artifactId: String, version: String): ju.Optional[Path] = {
      val sourcesOnly: Fetch[Task] =
        // Excluding `*:*` is coursier's way of fetching one module without its dependencies.
        fetch(
          dependency(groupId, artifactId, version)
            .withExclusions(Set((Organization("*"), ModuleName("*"))))
        )
          .withClassifiers(Set(Classifier.sources))
          .withMainArtifacts(false)
      fetched(s"the sources of $groupId:$artifactId:$version", sourcesOnly)
        .collectFirst {
          case (_, publication, file) if publication.classifier == Classifier.sources => file.toPath
        }
        .toJava
    }

    private def fetch(root: Dependency): Fetch[Task] =
      Fetch().withRepositories(repositories).addDependencies(root)

    private def fetched(what: String, fetch: Fetch[Task]): List[(Dependency, Publication, File)] =
      try {
        val result: Fetch.Result = Await.result(fetch.ioResult.future()(ExecutionContext.global), Duration.Inf)
        result.detailedArtifacts.toList.map { case (dep, publication, _, file) => (dep, publication, file) }
      } catch {
        case NonFatal(e) => throw new ResolutionFailed(s"failed to fetch $what: ${e.getMessage}", e)
      }
  }

  private def dependency(groupId: String, artifactId: String, version: String): Dependency =
    Dependency(Module(Organization(groupId), ModuleName(artifactId), Map.empty), version)
}
