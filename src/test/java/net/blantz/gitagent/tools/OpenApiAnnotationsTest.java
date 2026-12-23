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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OpenApiAnnotationsTest {

  private static final String CONTROLLER =
      """
      package com.example.vet.controller;

      import java.util.List;
      import org.springframework.web.bind.annotation.GetMapping;
      import org.springframework.web.bind.annotation.RequestMapping;
      import org.springframework.web.bind.annotation.RestController;

      /** Owners. */
      @RestController
      @RequestMapping("/api/owners")
      public class OwnerController {

          @GetMapping
          public List<OwnerDto> list() {
              return null;
          }

          @GetMapping("/{id}")
          public OwnerDto get(@PathVariable("id") Long id) {
              return null;
          }

          @PostMapping
          @ResponseStatus(HttpStatus.CREATED)
          public OwnerDto create(@Valid @RequestBody OwnerDto dto) {
              return null;
          }

          @DeleteMapping(path = "/{id}")
          public void delete(@PathVariable("id") Long id) {}

          @GetMapping("/due")
          public List<OwnerDto> dueThisMonth() {
              return null;
          }
      }
      """;

  @Test
  void aControllerGetsItsTagAndEachMappingItsOperation() {
    String out = OpenApiAnnotations.annotate(CONTROLLER);

    assertThat(out)
        .contains("import io.swagger.v3.oas.annotations.Operation;")
        .contains("import io.swagger.v3.oas.annotations.responses.ApiResponse;")
        .contains("import io.swagger.v3.oas.annotations.tags.Tag;")
        .contains("@RestController\n@Tag(name = \"Owner\")\n@RequestMapping")
        .contains("    @Operation(summary = \"List owners\")\n    @GetMapping\n")
        .contains(
            "    @Operation(summary = \"Get an owner\")\n"
                + "    @ApiResponse(responseCode = \"404\", description = \"No such owner\")\n"
                + "    @GetMapping(\"/{id}\")")
        .contains("    @Operation(summary = \"Create an owner\")\n    @PostMapping\n")
        .contains("    @Operation(summary = \"Delete an owner\")\n")
        .contains("    @Operation(summary = \"Due this month\")\n    @GetMapping(\"/due\")");
    // The imports go after the package line, once.
    assertThat(out.indexOf("import io.swagger")).isGreaterThan(out.indexOf("package "));
    // Annotating again changes nothing.
    assertThat(OpenApiAnnotations.annotate(out)).isEqualTo(out);
  }

  @Test
  void whatIsAlreadyThereStays() {
    String own =
        CONTROLLER
            .replace("@RestController\n", "@RestController\n@Tag(name = \"People\")\n")
            .replace(
                "    @GetMapping\n    public List<OwnerDto> list()",
                "    @Operation(summary = \"Everyone\")\n    @GetMapping\n    public List<OwnerDto> list()");

    String out = OpenApiAnnotations.annotate(own);

    assertThat(out).contains("@Tag(name = \"People\")").doesNotContain("@Tag(name = \"Owner\")");
    assertThat(out).contains("@Operation(summary = \"Everyone\")").doesNotContain("List owners");
    assertThat(out).contains("@Operation(summary = \"Get an owner\")");
  }

  @Test
  void aMultiLineOperationAboveTheMappingCounts() {
    // Run 84: the coder's @Operation ended in "})", and a second one made it uncompilable.
    String own =
        CONTROLLER.replace(
            "    @PostMapping\n",
            "    @Operation(\n"
                + "        summary = \"Create one\",\n"
                + "        responses = {\n"
                + "          @ApiResponse(responseCode = \"201\", description = \"Created\")\n"
                + "        })\n"
                + "    @PostMapping\n");

    String out = OpenApiAnnotations.annotate(own);

    assertThat(out).contains("summary = \"Create one\"").doesNotContain("Create an owner");
    assertThat(out).contains("@Operation(summary = \"Get an owner\")");
    assertThat(OpenApiAnnotations.annotate(out)).isEqualTo(out);
  }

  @Test
  void aCommentOrFieldAboveTheMappingEndsTheWalk() {
    String source =
        "@RestController\npublic class T {\n    // the list\n    @GetMapping\n    void a() {}\n"
            + "    private int n;\n    @PostMapping\n    void b() {}\n}\n";

    String out = OpenApiAnnotations.annotate(source);

    assertThat(out).contains("@Operation(summary = \"A\")").contains("@Operation(summary = \"B\")");
  }

  @Test
  void theOtherVerbsArticlesAndShapes() {
    String src =
        "package a;\n\nimport io.swagger.v3.oas.annotations.Operation;\n"
            + "import io.swagger.v3.oas.annotations.responses.ApiResponse;\n"
            + "import io.swagger.v3.oas.annotations.tags.Tag;\n\n"
            + "@RestController\npublic class ItemController {\n"
            + "    @PutMapping(\"/{id}\")\n    public ItemDto update(Long id) { return null; }\n"
            + "    @GetMapping\n    public List<ItemDto> listAll() { return null; }\n"
            + "    @PatchMapping\n    @Operation(summary = \"Below\")\n    void patch() {}\n"
            + "    @GetMapping(\"/x\")\n\n}";

    String out = OpenApiAnnotations.annotate(src);

    assertThat(out)
        .contains("@Operation(summary = \"Update an item\")")
        .contains("@Operation(summary = \"List items\")")
        .contains("@Operation(summary = \"Below\")")
        .doesNotContain("summary = \"Patch\"")
        // A mapping with no method after it still gets a summary.
        .contains("@Operation(summary = \"Call\")")
        .endsWith("}");
    // The imports were there already: added once.
    assertThat(out.split("import io.swagger.v3.oas.annotations.Operation;", -1)).hasSize(2);
    assertThat(OpenApiAnnotations.annotate("@RestController\nrecord Thing() {}\n"))
        .contains("@Tag(name = \"Api\")");
    assertThat(
            OpenApiAnnotations.annotate(
                "@RestController\n@Tag(name = \"T\")\npublic class T {\n    void x() {}\n}\n"))
        .isEqualTo("@RestController\n@Tag(name = \"T\")\npublic class T {\n    void x() {}\n}\n");
  }

  @Test
  void otherClassesAreLeftAlone() {
    String service =
        "package a;\n\n@Service\npublic class OwnerService {\n    @Transactional\n    void x() {}\n}\n";
    assertThat(OpenApiAnnotations.annotate(service)).isEqualTo(service);
    assertThat(OpenApiAnnotations.annotate("")).isEmpty();
  }

  @Test
  void aControllerWithoutAPackageLineOrSuffix() {
    String bare =
        "@RestController\npublic class Reports {\n    @GetMapping\n    public String all() { return \"\"; }\n}\n";

    String out = OpenApiAnnotations.annotate(bare);

    assertThat(out)
        .startsWith("import io.swagger.v3.oas.annotations.Operation;")
        .contains("@Tag(name = \"Reports\")")
        .contains("@Operation(summary = \"All\")");
  }

  @Test
  void writeBackToolsAnnotateOnlyInARepoThatUsesSpringdoc(@TempDir Path repo) throws Exception {
    File tree = repo.toFile();
    String path = "src/main/java/a/OwnerController.java";
    // No build file, or one without springdoc: the annotations wouldn't compile, so none.
    assertThat(OpenApiAnnotations.documented(tree, path, CONTROLLER)).isEqualTo(CONTROLLER);
    Files.writeString(repo.resolve("build.gradle"), "dependencies { implementation 'x:y:1' }");
    assertThat(OpenApiAnnotations.documented(tree, path, CONTROLLER)).isEqualTo(CONTROLLER);

    Files.writeString(
        repo.resolve("build.gradle.kts"),
        "implementation(\"org.springdoc:springdoc-openapi-starter-webmvc-ui:2.9.1\")");
    assertThat(OpenApiAnnotations.documented(tree, path, CONTROLLER))
        .contains("@Operation(summary = \"List owners\")");
    // Only Java files.
    assertThat(OpenApiAnnotations.documented(tree, "README.md", "@RestController"))
        .isEqualTo("@RestController");
  }

  @Test
  void anUnreadableBuildFileCountsAsNoSpringdoc(@TempDir Path repo) throws Exception {
    Path build = repo.resolve("build.gradle.kts");
    Files.writeString(build, "springdoc");
    Files.setPosixFilePermissions(build, PosixFilePermissions.fromString("---------"));
    try {
      assertThat(OpenApiAnnotations.usesSpringdoc(repo.toFile())).isFalse();
    } finally {
      Files.setPosixFilePermissions(build, PosixFilePermissions.fromString("rw-------"));
    }
  }

  @Test
  void theWholeAnnotatedFile() {
    String source =
        "package a;\n\n@RestController\npublic class PetController {\n"
            + "    @GetMapping(\"/{id}\")\n\n    public Pet get(Long id) { return null; }\n}\n";

    assertThat(OpenApiAnnotations.annotate(source))
        .isEqualTo(
            "package a;\n\n"
                + "import io.swagger.v3.oas.annotations.Operation;\n"
                + "import io.swagger.v3.oas.annotations.responses.ApiResponse;\n"
                + "import io.swagger.v3.oas.annotations.tags.Tag;\n\n"
                + "@RestController\n@Tag(name = \"Pet\")\npublic class PetController {\n"
                + "    @Operation(summary = \"Get a pet\")\n"
                + "    @ApiResponse(responseCode = \"404\", description = \"No such pet\")\n"
                + "    @GetMapping(\"/{id}\")\n\n    public Pet get(Long id) { return null; }\n}\n");
  }

  @Test
  void importsAlreadyThereAddNothingAndNoTrailingNewlineIsKept() {
    String source =
        "package a;\n\nimport io.swagger.v3.oas.annotations.Operation;\n"
            + "import io.swagger.v3.oas.annotations.responses.ApiResponse;\n"
            + "import io.swagger.v3.oas.annotations.tags.Tag;\n\n"
            + "@RestController\n@Tag(name = \"T\")\nclass T {\n    @PostMapping\n    void create() {}\n}";

    assertThat(OpenApiAnnotations.annotate(source))
        .isEqualTo(
            source.replace(
                "    @PostMapping", "    @Operation(summary = \"Create a t\")\n    @PostMapping"));
  }

  @Test
  void aPlainControllerOrAMentionIsNotARestController() {
    String mvc =
        "@Controller\nclass Pages {\n    @GetMapping\n    String home() { return \"\"; }\n}\n";
    assertThat(OpenApiAnnotations.annotate(mvc)).isEqualTo(mvc);
    String mention = "class Notes {\n    String s = \"a @RestController\";\n}\n";
    assertThat(OpenApiAnnotations.annotate(mention)).isEqualTo(mention);
  }

  @Test
  void aMappingAtTheEndOfTheFileStillGetsItsOperation() {
    String cut =
        "@RestController\n@Tag(name = \"T\")\nclass T {\n    @GetMapping\n    @ResponseBody";

    assertThat(OpenApiAnnotations.annotate(cut))
        .startsWith("import io.swagger.v3.oas.annotations.Operation;\n")
        .endsWith(
            "\n\n@RestController\n@Tag(name = \"T\")\nclass T {\n"
                + "    @Operation(summary = \"Call\")\n    @GetMapping\n    @ResponseBody");
  }

  /** A controller whose second method's mapping has {@code between} above it. */
  private static String twoMethods(String between) {
    return "@RestController\n@Tag(name = \"T\")\nclass T {\n"
        + "    @Operation(summary = \"First\")\n"
        + between
        + "    @GetMapping(\"/b\")\n    void b() {}\n}\n";
  }

  @Test
  void theWalkUpStopsAtWhatEndsTheMemberBefore() {
    for (String end :
        new String[] {
          "    abstract String a();\n",
          "    void a() {\n    }\n",
          "    // b, below\n",
          "    /** B, below. */\n",
          "\n"
        }) {
      assertThat(OpenApiAnnotations.annotate(twoMethods(end)))
          .as(end)
          .contains(end + "    @Operation(summary = \"B\")\n    @GetMapping(\"/b\")");
    }
  }

  @Test
  void theWalkUpGoesThroughAnAnnotationsOwnLines() {
    for (String own :
        new String[] {
          "    @ApiResponses(value = {@ApiResponse(responseCode = \"200\")}\n    )\n",
          "    @Tag(\n        name = \"x\",\n        extensions = {}\n    )\n"
        }) {
      String source = twoMethods(own);
      assertThat(OpenApiAnnotations.annotate(source)).as(own).isEqualTo(source);
    }
  }

  @Test
  void aMethodAfterABlankLineNamesTheSummary() {
    String source =
        "@RestController\n@Tag(name = \"T\")\nclass UserController {\n    @GetMapping\n\n"
            + "    List<User> list() { return null; }\n}\n";

    assertThat(OpenApiAnnotations.annotate(source))
        .contains("@Operation(summary = \"List users\")\n    @GetMapping\n\n");
  }

  @Test
  void aFolderNamedLikeABuildFileIsSkipped(@TempDir Path repo) throws Exception {
    Files.createDirectories(repo.resolve("build.gradle"));
    Files.writeString(repo.resolve("pom.xml"), "<artifactId>springdoc-openapi</artifactId>");
    assertThat(OpenApiAnnotations.usesSpringdoc(repo.toFile())).isTrue();
  }

  @Test
  void aMappingOnTheFirstLinesStillGetsItsOperation() {
    String source =
        "    @GetMapping(\"/a\")\n    void a() {}\n    @GetMapping(\"/b\")\n    void b() {}\n"
            + "// @RestController\n";
    String out = OpenApiAnnotations.annotate(source);
    assertThat(out.split("@Operation\\(", -1)).hasSize(3);
    assertThat(out)
        .containsPattern(
            "    @Operation\\(summary = \"[^\"]+\"\\)\n    @GetMapping\\(\"/a\"\\)\n    void a")
        .containsPattern(
            "    @Operation\\(summary = \"[^\"]+\"\\)\n    @GetMapping\\(\"/b\"\\)\n    void b");
  }

  @Test
  void anOperationOnTheVeryFirstLineCounts() {
    String source =
        "    @Operation(summary = \"Own\")\n    @GetMapping(\"/a\")\n    void a() {}\n"
            + "// @RestController\n";
    assertThat(OpenApiAnnotations.annotate(source)).isEqualTo(source);
  }
}
