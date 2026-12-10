package org.scip_code.scip_java.aggregator;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.protobuf.CodedInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scip_code.scip.Document;
import org.scip_code.scip.Index;
import org.scip_code.scip.Relationship;
import org.scip_code.scip.SymbolInformation;
import org.scip_code.scip.ToolInfo;
import org.scip_code.scip_java.shared.ScipShardPaths;
import org.scip_code.scip_java.shared.ScipShardWriter;

/**
 * An override is one edge, from the overriding method to the one it overrides. The aggregator adds
 * the same edge backwards only when asked to: the inverse has the flags of a real override, so a
 * reader of an index that has both cannot tell which of two methods overrides the other.
 */
class InverseRelationshipsTest {

  private static final String REPO_FIND = "com/example/Repo#find().";
  private static final String IN_MEMORY_FIND = "com/example/InMemoryRepo#find().";

  private static final Relationship OVERRIDE_OF_REPO_FIND =
      Relationship.newBuilder()
          .setSymbol(REPO_FIND)
          .setIsImplementation(true)
          .setIsReference(true)
          .build();

  @Test
  void anOverrideIsNotWrittenBackwardsUnlessAskedFor(@TempDir Path tmp) throws IOException {
    Index index = aggregate(tmp, /* emitInverseRelationships= */ false);

    assertEquals(List.of(), relationships(index, REPO_FIND));
    assertEquals(
        List.of(qualified(OVERRIDE_OF_REPO_FIND, index)), relationships(index, IN_MEMORY_FIND));
  }

  @Test
  void theInverseOfAnOverrideIsWrittenWhenAskedFor(@TempDir Path tmp) throws IOException {
    Index index = aggregate(tmp, /* emitInverseRelationships= */ true);

    List<Relationship> inverse = relationships(index, REPO_FIND);
    assertEquals(1, inverse.size(), inverse.toString());
    assertEquals(symbol(index, IN_MEMORY_FIND).getSymbol(), inverse.get(0).getSymbol());
    assertEquals(true, inverse.get(0).getIsImplementation());
    assertEquals(true, inverse.get(0).getIsReference());
    // The override itself is there either way.
    assertEquals(
        List.of(qualified(OVERRIDE_OF_REPO_FIND, index)), relationships(index, IN_MEMORY_FIND));
  }

  /** The interface and the class implementing it, each in a shard of its own. */
  private static Index aggregate(Path tmp, boolean emitInverseRelationships) throws IOException {
    Path targetroot = Files.createDirectories(tmp.resolve("targetroot"));
    Path scipRoot = targetroot.resolve(ScipShardPaths.SCIP_ROOT);
    ScipShardWriter.writeShard(
        scipRoot.resolve("com/example/Repo.java.scip"),
        document(
            "com/example/Repo.java",
            SymbolInformation.newBuilder()
                .setSymbol("com/example/Repo#")
                .setKind(SymbolInformation.Kind.Interface)
                .build(),
            SymbolInformation.newBuilder()
                .setSymbol(REPO_FIND)
                .setKind(SymbolInformation.Kind.AbstractMethod)
                .build()));
    ScipShardWriter.writeShard(
        scipRoot.resolve("com/example/InMemoryRepo.java.scip"),
        document(
            "com/example/InMemoryRepo.java",
            SymbolInformation.newBuilder()
                .setSymbol("com/example/InMemoryRepo#")
                .setKind(SymbolInformation.Kind.Class)
                .addRelationships(
                    Relationship.newBuilder()
                        .setSymbol("com/example/Repo#")
                        .setIsImplementation(true))
                .build(),
            SymbolInformation.newBuilder()
                .setSymbol(IN_MEMORY_FIND)
                .setKind(SymbolInformation.Kind.Method)
                .addRelationships(OVERRIDE_OF_REPO_FIND)
                .build()));

    Path output = tmp.resolve("index.scip");
    ScipAggregator.run(
        new ScipAggregatorOptions(
            List.of(targetroot),
            output,
            tmp,
            new ScipAggregatorReporter() {},
            ToolInfo.newBuilder().setName("test").setVersion("0").build(),
            /* parallel= */ false,
            List.of(),
            emitInverseRelationships,
            /* allowEmptyIndex= */ false,
            /* allowExportingGlobalSymbolsFromDirectoryEntries= */ false));

    CodedInputStream in = CodedInputStream.newInstance(Files.readAllBytes(output));
    in.setRecursionLimit(1000);
    return Index.parseFrom(in);
  }

  private static Document document(String path, SymbolInformation... symbols) {
    return Document.newBuilder()
        .setLanguage("java")
        .setRelativePath(path)
        .addAllSymbols(List.of(symbols))
        .build();
  }

  /** The one symbol of the index whose qualified string ends with {@code descriptors}. */
  private static SymbolInformation symbol(Index index, String descriptors) {
    List<SymbolInformation> found =
        index.getDocumentsList().stream()
            .flatMap(document -> document.getSymbolsList().stream())
            .filter(info -> info.getSymbol().endsWith(" " + descriptors))
            .toList();
    assertEquals(1, found.size(), descriptors + ": " + found);
    return found.get(0);
  }

  private static List<Relationship> relationships(Index index, String descriptors) {
    return symbol(index, descriptors).getRelationshipsList();
  }

  /** {@code relationship} as the aggregator writes it: to the qualified string of its target. */
  private static Relationship qualified(Relationship relationship, Index index) {
    return relationship.toBuilder()
        .setSymbol(symbol(index, relationship.getSymbol()).getSymbol())
        .build();
  }
}
