package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lantz.gitagent.tools.CreateAppTool.AppType;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

@DisplayName("CreateAppTool")
class CreateAppToolTest {

  // ── parseTypes ────────────────────────────────────────────────────────────

  @Nested
  @DisplayName("parseTypes")
  class ParseTypes {

    @Test
    @DisplayName("react → [REACT]")
    void singleReact() {
      assertThat(CreateAppTool.parseTypes("react")).containsExactly(AppType.REACT);
    }

    @Test
    @DisplayName("react-native → [REACT_NATIVE]")
    void singleReactNative() {
      assertThat(CreateAppTool.parseTypes("react-native")).containsExactly(AppType.REACT_NATIVE);
    }

    @Test
    @DisplayName("reactnative alias → [REACT_NATIVE]")
    void reactNativeAlias() {
      assertThat(CreateAppTool.parseTypes("reactnative")).containsExactly(AppType.REACT_NATIVE);
    }

    @Test
    @DisplayName("mobile alias → [REACT_NATIVE]")
    void mobileAlias() {
      assertThat(CreateAppTool.parseTypes("mobile")).containsExactly(AppType.REACT_NATIVE);
    }

    @Test
    @DisplayName("backend → [BACKEND]")
    void singleBackend() {
      assertThat(CreateAppTool.parseTypes("backend")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("api alias → [BACKEND]")
    void apiAlias() {
      assertThat(CreateAppTool.parseTypes("api")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("server alias → [BACKEND]")
    void serverAlias() {
      assertThat(CreateAppTool.parseTypes("server")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("spring alias → [BACKEND]")
    void springAlias() {
      assertThat(CreateAppTool.parseTypes("spring")).containsExactly(AppType.BACKEND);
    }

    @Test
    @DisplayName("react+backend → [REACT, BACKEND]")
    void reactPlusBackend() {
      assertThat(CreateAppTool.parseTypes("react+backend"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("react,backend → [REACT, BACKEND] (comma separator)")
    void reactCommaBackend() {
      assertThat(CreateAppTool.parseTypes("react,backend"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("react+react-native+backend → all three types")
    void allThreeTypes() {
      assertThat(CreateAppTool.parseTypes("react+react-native+backend"))
          .containsExactly(AppType.REACT, AppType.REACT_NATIVE, AppType.BACKEND);
    }

    @Test
    @DisplayName("duplicates are deduplicated")
    void duplicatesDeduped() {
      assertThat(CreateAppTool.parseTypes("react+react")).containsExactly(AppType.REACT);
    }

    @Test
    @DisplayName("tokens are trimmed of whitespace")
    void whitespaceAroundTokens() {
      assertThat(CreateAppTool.parseTypes("react , backend"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("case-insensitive")
    void caseInsensitive() {
      assertThat(CreateAppTool.parseTypes("REACT+BACKEND"))
          .containsExactly(AppType.REACT, AppType.BACKEND);
    }

    @Test
    @DisplayName("unknown token alone throws IllegalArgumentException")
    void unknownTokenAloneThrows() {
      assertThatThrownBy(() -> CreateAppTool.parseTypes("angular"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("angular");
    }

    @Test
    @DisplayName("all unknown tokens throws IllegalArgumentException")
    void allUnknownThrows() {
      assertThatThrownBy(() -> CreateAppTool.parseTypes("angular+vue"))
          .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("unknown token mixed with valid is ignored (valid tokens returned)")
    void unknownMixedWithValidIgnored() {
      // Unknown tokens are logged and skipped; valid ones are returned
      assertThat(CreateAppTool.parseTypes("react+angular")).containsExactly(AppType.REACT);
    }
  }

  // ── parseFiles ────────────────────────────────────────────────────────────

  @Nested
  @DisplayName("parseFiles")
  class ParseFiles {

    @Test
    @DisplayName("parses single file block")
    void singleFile() {
      String input =
          """
          === FILE: src/App.tsx ===
          export default function App() { return <div/>; }
          === END ===
          """;
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files).containsKey("src/App.tsx");
      assertThat(files.get("src/App.tsx")).contains("export default function App");
    }

    @Test
    @DisplayName("parses multiple file blocks")
    void multipleFiles() {
      String input =
          """
          === FILE: package.json ===
          { "name": "app" }
          === END ===
          === FILE: src/index.ts ===
          console.log("hello");
          === END ===
          """;
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files).hasSize(2).containsKeys("package.json", "src/index.ts");
    }

    @Test
    @DisplayName("preserves insertion order")
    void preservesOrder() {
      String input =
          """
          === FILE: a.txt ===
          a
          === END ===
          === FILE: b.txt ===
          b
          === END ===
          === FILE: c.txt ===
          c
          === END ===
          """;
      assertThat(CreateAppTool.parseFiles(input).keySet())
          .containsExactly("a.txt", "b.txt", "c.txt");
    }

    @Test
    @DisplayName("strips trailing === from path line")
    void stripsTrailingEqualsFromPath() {
      String input = "=== FILE: src/App.tsx ===\ncontent\n=== END ===\n";
      Map<String, String> files = CreateAppTool.parseFiles(input);
      assertThat(files).containsKey("src/App.tsx");
    }

    @Test
    @DisplayName("content does not include END marker")
    void contentExcludesEndMarker() {
      String input = "=== FILE: a.txt ===\nhello\n=== END ===\n";
      assertThat(CreateAppTool.parseFiles(input).get("a.txt")).doesNotContain("=== END ===");
    }

    @Test
    @DisplayName("multi-line file content is preserved")
    void multiLineContent() {
      String input =
          """
          === FILE: Main.java ===
          package com.example;
          public class Main {
            public static void main(String[] args) {}
          }
          === END ===
          """;
      String content = CreateAppTool.parseFiles(input).get("Main.java");
      assertThat(content).contains("package com.example").contains("public class Main");
    }

    @Test
    @DisplayName("null input returns empty map")
    void nullInputReturnsEmpty() {
      assertThat(CreateAppTool.parseFiles(null)).isEmpty();
    }

    @Test
    @DisplayName("blank input returns empty map")
    void blankInputReturnsEmpty() {
      assertThat(CreateAppTool.parseFiles("   ")).isEmpty();
    }

    @Test
    @DisplayName("input with no FILE markers returns empty map")
    void noMarkersReturnsEmpty() {
      assertThat(CreateAppTool.parseFiles("Here is some text with no file markers.")).isEmpty();
    }

    @Test
    @DisplayName("last file block without END marker is still parsed")
    void lastBlockWithoutEndMarker() {
      String input = "=== FILE: a.txt ===\ncontent here\n";
      assertThat(CreateAppTool.parseFiles(input)).containsKey("a.txt");
    }
  }
}
