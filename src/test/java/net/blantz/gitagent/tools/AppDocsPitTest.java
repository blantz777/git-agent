/*
 * Copyright (C) 2026 Brian Lantz
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
 * PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.blantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.Test;

/** Edge cases of {@link AppDocs}: which files are controllers, odd contracts, the layout. */
class AppDocsPitTest {

  private static List<String> endpoints(Map<String, String> files, String contract) {
    return AppDocs.endpoints(files, contract).stream()
        .map(e -> e.method() + " " + e.path() + " " + e.what())
        .toList();
  }

  @Test
  void onlyMainControllersAreRead() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/test/java/a/NoteController.java",
        "class NoteController { @GetMapping(\"/test-only\") public void list() {} }");
    files.put(
        "src/main/java/a/NoteClient.java",
        "interface NoteClient { @GetMapping(\"/client-only\") List<Note> list(); }");
    files.put(
        "src/main/java/a/NoteController.java",
        "class NoteController { @GetMapping(\"/notes\") public void list() {} }");
    assertThat(endpoints(files, "")).containsExactly("GET /notes List");
  }

  @Test
  void aControllerWithoutAClassLineOrStringPaths() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/a/OddController.java",
        "@RequestMapping(Paths.BASE)\n@GetMapping(Paths.ALL) public void everything() {}");
    assertThat(endpoints(files, "")).containsExactly("GET / Everything");
  }

  @Test
  void aNullContractHasNoSummaries() {
    assertThat(AppDocs.endpoints(Map.of(), null)).isEmpty();
  }

  @Test
  void onlyHttpMethodsWithAnOperationComeFromTheContract() {
    String contract =
        """
        paths:
          /notes:
            parameters:
              summary: not an operation
            get: just text
            post:
              operationId: createNote
        """;
    assertThat(endpoints(Map.of(), contract)).containsExactly("POST /notes createNote");
  }

  @Test
  void anEntityWithoutAPurposeHasAnEmptyCell() {
    DomainModel model =
        new DomainModel(List.of(new DomainModel.Entity("Note", List.of(), "", null)));
    AppGenerator.Spec spec =
        new AppGenerator.Spec("Notes", "notes-api", AppType.BACKEND, 8180, "", "com.ex", model);
    assertThat(AppDocs.docs(spec, Map.of(), null).get("README.md")).contains("| Note |  |  |\n");
  }

  @Test
  void theWebLayoutLeavesOutTestsTypesDocsAndStyles() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{}");
    files.put("README.md", "x");
    files.put("src/App.tsx", "x");
    files.put("src/App.test.tsx", "x");
    files.put("src/vite-env.d.ts", "x");
    files.put("src/notes.md", "x");
    files.put("src/index.css", "x");
    files.put("src/pages/NotesPage.tsx", "x");
    AppGenerator.Spec spec =
        new AppGenerator.Spec("Notes", "notes-web", AppType.REACT, 8180, "", "com.ex", null);
    String claude = AppDocs.docs(spec, files, null).get("CLAUDE.md");
    assertThat(claude).contains("- `src/` — App\n").contains(" — NotesPage\n");
  }

  @Test
  void theMobileLayoutListsOnlyScripts() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("package.json", "{}");
    files.put("app/index.tsx", "x");
    files.put("app/notes.tsx", "x");
    files.put("assets/icon.png", "x");
    AppGenerator.Spec spec =
        new AppGenerator.Spec("Notes", "notes-mobile", AppType.REACT_NATIVE, 8180, "", "");
    String claude = AppDocs.docs(spec, files, null).get("CLAUDE.md");
    assertThat(claude).contains("- `app/` — index, notes\n").doesNotContain("icon");
  }
}
