package org.scip_code.scip_java.shared;

import java.nio.file.Path;
import java.util.Iterator;
import java.util.Optional;

/**
 * Shared helpers for the canonical SCIP shard output-path and relative-path layout.
 *
 * <p>Every compiler plugin writes one SCIP shard per source file under {@code
 * <targetroot>/META-INF/scip/<relative-source-path>.scip} and labels documents with a unix-style
 * {@code <relative-source-path>}. Both {@code scip-javac} and {@code scip-kotlinc} share this
 * layout.
 *
 * <p>Plugin-specific behavior for files that are <em>not</em> under the sourceroot (e.g. javac's
 * {@code NoRelativePathMode} fallbacks or kotlinc's "skip with warning") stays in the plugins; this
 * class only covers the in-sourceroot happy path.
 */
public final class ScipShardPaths {
  /** Subdirectory of the target root that holds the generated {@code .scip} shards. */
  public static final String SCIP_ROOT = "META-INF/scip";

  private ScipShardPaths() {}

  /**
   * Returns the on-disk {@code .scip} shard path for an absolute source file under {@code
   * sourceRoot}, or {@link Optional#empty()} when the source file is not under {@code sourceRoot}.
   */
  public static Optional<Path> shardPath(
      Path targetRoot, Path sourceRoot, Path absoluteSourcePath) {
    Path normalizedRoot = sourceRoot.normalize();
    Path normalizedSource = absoluteSourcePath.normalize();
    if (!normalizedSource.startsWith(normalizedRoot)) {
      return Optional.empty();
    }
    Path relative = normalizedRoot.relativize(normalizedSource);
    return Optional.of(shardPathForRelativeSource(targetRoot, relative));
  }

  /**
   * Subdirectory of the target root that holds shard variants: a source several projects compile (a
   * cross-project's sources shared between platforms, a directory two Scala versions build) is
   * described once by the project converted first, under {@link #SCIP_ROOT}, and once more by each
   * other project, here, under that project's name. The aggregator merges a source's variants into
   * its one document, so that it carries the symbols of every build.
   */
  public static final String VARIANTS_ROOT = "META-INF/scip-variants";

  /**
   * Returns the shard path for another project's description of a source that already has a shard:
   * the path {@link #shardPathForRelativeSource} gives it, under {@code project}'s directory of
   * {@link #VARIANTS_ROOT}.
   */
  public static Path variantShardPathForRelativeSource(
      Path targetRoot, String project, Path relativeSourcePath) {
    String filename = relativeSourcePath.getFileName().toString() + ".scip";
    return targetRoot
        .resolve("META-INF")
        .resolve("scip-variants")
        .resolve(project)
        .resolve(relativeSourcePath)
        .resolveSibling(filename);
  }

  /**
   * The shard {@code shard} is a variant of, whether or not that one exists; empty when {@code
   * shard} is not a variant under {@code targetRoot}.
   */
  public static Optional<Path> primaryOfVariant(Path targetRoot, Path shard) {
    Path variants = targetRoot.resolve("META-INF").resolve("scip-variants").normalize();
    Path normalized = shard.toAbsolutePath().normalize();
    Path root = variants.toAbsolutePath().normalize();
    if (!normalized.startsWith(root)) return Optional.empty();
    Path relative = root.relativize(normalized);
    if (relative.getNameCount() < 2) return Optional.empty();
    return Optional.of(
        targetRoot
            .resolve("META-INF")
            .resolve("scip")
            .resolve(relative.subpath(1, relative.getNameCount()))
            .toAbsolutePath()
            .normalize());
  }

  /**
   * Returns the on-disk {@code .scip} shard path for a source file expressed as a path relative to
   * the source root.
   */
  public static Path shardPathForRelativeSource(Path targetRoot, Path relativeSourcePath) {
    String filename = relativeSourcePath.getFileName().toString() + ".scip";
    return targetRoot
        .resolve("META-INF")
        .resolve("scip")
        .resolve(relativeSourcePath)
        .resolveSibling(filename);
  }

  /**
   * Returns the unix-style {@code Document.relative_path} for the given absolute source file. When
   * the file lives under {@code sourceRoot}, the path is source-root-relative; otherwise it is the
   * file's absolute path. Both cases are joined with {@code '/'} regardless of platform.
   */
  public static String relativePath(Path sourceRoot, Path absoluteSourcePath) {
    Path normalizedRoot = sourceRoot.normalize();
    Path normalizedSource = absoluteSourcePath.normalize();
    Path uriPath =
        normalizedSource.startsWith(normalizedRoot)
            ? normalizedRoot.relativize(normalizedSource)
            : normalizedSource;
    StringBuilder out = new StringBuilder();
    Iterator<Path> it = uriPath.iterator();
    if (it.hasNext()) out.append(it.next().getFileName().toString());
    while (it.hasNext()) {
      out.append('/').append(it.next().getFileName().toString());
    }
    return out.toString();
  }
}
