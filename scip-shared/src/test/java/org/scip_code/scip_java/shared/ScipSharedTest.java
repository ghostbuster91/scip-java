package org.scip_code.scip_java.shared;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.scip_code.scip_java.shared.ScipSymbols.Descriptor;
import org.scip_code.scip_java.shared.ScipSymbols.Descriptor.Kind;

/**
 * Unit tests for {@link ScipSymbols}, {@link SymbolDescriptor} edge cases, and {@link
 * ScipShardPaths}.
 */
class ScipSharedTest {

  @Test
  void globalLocalAndMethodOrFieldPredicates() {
    assertFalse(ScipSymbols.isGlobal(""));
    assertFalse(ScipSymbols.isGlobal(null));
    assertFalse(ScipSymbols.isGlobal("local 0"));
    assertTrue(ScipSymbols.isGlobal("com/example/Foo#"));

    assertFalse(ScipSymbols.isLocal(""));
    assertFalse(ScipSymbols.isLocal(null));
    assertTrue(ScipSymbols.isLocal("local 0"));

    assertTrue(ScipSymbols.isMethodOrField("com/example/Foo#bar()."));
    assertTrue(ScipSymbols.isMethodOrField("com/example/Foo#field."));
    assertFalse(ScipSymbols.isMethodOrField("com/example/Foo#"));
    assertFalse(ScipSymbols.isMethodOrField("com/example/"));
    assertFalse(ScipSymbols.isMethodOrField(null));
  }

  @Test
  void roundTripsDoubledBacktickEscaping() {
    String embedded = ScipSymbols.global("com/example/", new Descriptor(Kind.Term, "a`b"));
    assertEquals("com/example/`a``b`.", embedded);
    SymbolDescriptor parsedEmbedded = SymbolDescriptor.parseFromSymbol(embedded);
    assertEquals("a`b", parsedEmbedded.descriptor().name());
    assertEquals("com/example/", parsedEmbedded.owner());
    assertEquals(Kind.Term, parsedEmbedded.descriptor().kind());

    String singleBacktick = ScipSymbols.global("com/example/", new Descriptor(Kind.Term, "`"));
    assertEquals("com/example/````.", singleBacktick);
    SymbolDescriptor parsedSingle = SymbolDescriptor.parseFromSymbol(singleBacktick);
    assertEquals("`", parsedSingle.descriptor().name());
    assertEquals("com/example/", parsedSingle.owner());

    String emptyName = ScipSymbols.global("com/example/", new Descriptor(Kind.Term, ""));
    assertEquals("com/example/``.", emptyName);
    SymbolDescriptor parsedEmpty = SymbolDescriptor.parseFromSymbol(emptyName);
    assertEquals("", parsedEmpty.descriptor().name());
    assertEquals("com/example/", parsedEmpty.owner());

    assertThrows(
        IllegalArgumentException.class, () -> SymbolDescriptor.parseFromSymbol("com/unclosed`."));
  }

  @Test
  void shardPathsNormalizeDotSegments() {
    Path root = Path.of("/workspace/project");
    Path target = Path.of("/workspace/target");
    Path unnormalizedSource = Path.of("/workspace/project/sub/../src/Main.java");

    Optional<Path> shard = ScipShardPaths.shardPath(target, root, unnormalizedSource);
    assertEquals(Optional.of(Path.of("/workspace/target/META-INF/scip/src/Main.java.scip")), shard);
    assertEquals("src/Main.java", ScipShardPaths.relativePath(root, unnormalizedSource));
  }
}
