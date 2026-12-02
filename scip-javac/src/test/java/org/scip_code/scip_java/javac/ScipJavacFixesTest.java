package org.scip_code.scip_java.javac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scip_code.scip.Document;
import org.scip_code.scip.Index;
import org.scip_code.scip.Occurrence;
import org.scip_code.scip.SymbolInformation;
import org.scip_code.scip_java.shared.ScipRange;

/** Regression tests for javac overload ordering, SCIP kinds, and tab/multi-line range math. */
class ScipJavacFixesTest {

  private static Document compileAndReadShard(Path sourceroot, String relPath, String source)
      throws IOException {
    TestCompiler compiler =
        new TestCompiler(
            TestCompiler.PROCESSOR_PATH, Collections.emptyList(), sourceroot, sourceroot);
    CompileResult result =
        compiler.compile(
            Collections.singletonList(new VirtualFile(relPath, source)),
            Arrays.asList(
                "-Xplugin:scip -sourceroot:" + sourceroot + " -targetroot:" + sourceroot,
                "-d",
                sourceroot.toString()));
    assertTrue(result.isSuccess, "compilation should succeed:\n" + result.stdout);
    Path shard = sourceroot.resolve("META-INF/scip").resolve(relPath + ".scip");
    Index index = Index.parseFrom(Files.readAllBytes(shard));
    assertEquals(1, index.getDocumentsCount());
    return index.getDocuments(0);
  }

  @Test
  void sortsStaticOverloadsAfterInstanceOverloads(@TempDir Path sourceroot) throws IOException {
    String source =
        """
        package example;
        public class Mixed {
          public static int foo(int a) { return a; }
          public int foo(String s) { return s.length(); }
        }
        """;
    Document doc = compileAndReadShard(sourceroot, "example/Mixed.java", source);
    Map<String, SymbolInformation> symbols =
        doc.getSymbolsList().stream()
            .collect(Collectors.toMap(SymbolInformation::getSymbol, s -> s));

    // Instance method `foo(String)` must sort before static `foo(int)` regardless of declaration
    // order, so instance gets `foo().` and static gets `foo(+1).`.
    assertEquals(SymbolInformation.Kind.Method, symbols.get("example/Mixed#foo().").getKind());
    assertEquals(
        SymbolInformation.Kind.StaticMethod, symbols.get("example/Mixed#foo(+1).").getKind());
  }

  @Test
  void emitsKindsForRecordsEnumConstantsParametersAndPatternBindings(@TempDir Path sourceroot)
      throws IOException {
    String source =
        """
        package example;
        public class Kinds {
          public enum Color { RED }
          public record Point(int x) {}
          public int f(Object o) {
            try {
              if (o instanceof String s) return s.length();
            } catch (RuntimeException ex) {
              return ex.hashCode();
            }
            return 0;
          }
        }
        """;
    Document doc = compileAndReadShard(sourceroot, "example/Kinds.java", source);
    Map<String, SymbolInformation> bySymbol =
        doc.getSymbolsList().stream()
            .collect(Collectors.toMap(SymbolInformation::getSymbol, s -> s));
    Map<String, SymbolInformation> byName =
        doc.getSymbolsList().stream()
            .collect(Collectors.toMap(SymbolInformation::getDisplayName, s -> s, (a, b) -> a));

    assertEquals(
        SymbolInformation.Kind.EnumMember, bySymbol.get("example/Kinds#Color#RED.").getKind());
    assertEquals(SymbolInformation.Kind.Class, bySymbol.get("example/Kinds#Point#").getKind());
    assertEquals(SymbolInformation.Kind.Parameter, byName.get("o").getKind());
    assertEquals(SymbolInformation.Kind.Parameter, byName.get("ex").getKind());
    assertEquals(SymbolInformation.Kind.Variable, byName.get("s").getKind());
  }

  @Test
  void computesExactCharacterColumnsOnTabIndentedMultiLineRanges(@TempDir Path sourceroot)
      throws IOException {
    String source =
        "package example;\n"
            + "public class Tabs {\n"
            + "\tpublic void m() {\n"
            + "\t\tint x = 1;\n"
            + "\t}\n"
            + "}\n";
    Document doc = compileAndReadShard(sourceroot, "example/Tabs.java", source);

    Occurrence mDef =
        doc.getOccurrencesList().stream()
            .filter(o -> o.getSymbol().equals("example/Tabs#m()."))
            .findFirst()
            .orElseThrow();
    ScipRange nameRange = ScipRange.from(mDef);
    // Line 2: "\tpublic void m() {" -> '\t' is 1 char, "public void " is 12 chars => col 13..14.
    assertEquals(2, nameRange.startLine());
    assertEquals(13, nameRange.startCharacter());
    assertEquals(14, nameRange.endCharacter());

    var enclosing = mDef.getMultiLineEnclosingRange();
    // Enclosing range spans "\tpublic void m() {" (col 1) to "\t}" (col 2 on line 4).
    assertEquals(2, enclosing.getStartLine());
    assertEquals(1, enclosing.getStartCharacter());
    assertEquals(4, enclosing.getEndLine());
    assertEquals(2, enclosing.getEndCharacter());
  }
}
