package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class MockitoRepairsTest {

  private static final String CONTROLLER_TEST = "src/test/java/p/FooControllerTest.java";

  private static final String SERVICE_TEST = "src/test/java/p/FooServiceTest.java";

  private static Map<String, String> requests() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/p/FooRequest.java", "package p;\npublic class FooRequest {}\n");
    files.put(
        "src/main/java/p/BarRequest.java", "package p;\npublic record BarRequest(String a) {}\n");
    files.put(
        "src/main/java/p/EqRequest.java",
        "package p;\npublic class EqRequest {\n  public boolean equals(Object o) { return true; }\n}");
    files.put("src/main/java/p/LombokRequest.java", "@Data\npublic class LombokRequest {}");
    files.put("src/main/java/p/Null.java", null);
    return files;
  }

  @Test
  void argumentMatchers_mockMvcRequestsAndEq() {
    Map<String, String> files = requests();
    String test =
        "package p;\n\nimport org.mockito.Mock;\nimport org.springframework.test.web.servlet.MockMvc;\n"
            + "class FooControllerTest {\n"
            + "  void a() {\n"
            + "    FooRequest request = new FooRequest();\n"
            + "    when(service.create(request)).thenReturn(x);\n"
            + "    when(service.update(1L, request)).thenReturn(x);\n"
            + "    verify(service, times(1)).update(1L, request);\n"
            + "    when(service.patch(id, any(FooRequest.class))).thenReturn(x);\n"
            + "    var bar = new BarRequest(\"a, b\");\n"
            + "    when(service.bar(bar)).thenReturn(x);\n"
            + "    EqRequest eq = new EqRequest();\n"
            + "    when(service.eq(eq, \"(s)\")).thenReturn(x);\n"
            + "    when(service.all()).thenReturn(x);\n"
            + "    when(service.map(new HashMap<String, Long>(), anyLong())).thenReturn(x);\n"
            + "    when(service.lambda(argThat(r -> r.size() > 1), 2)).thenReturn(x);\n"
            + "    Unknown u = null;\n"
            + "    when(service.unknown(u)).thenReturn(x);\n"
            + "    when(service.literal(Foo.BAR)).thenReturn(x);\n"
            // Run 36: a void method's stub, "doThrow(…).when(mock).m(…)".
            + "    doThrow(new RuntimeException()).when(service).put(99L, request);\n"
            + "  }\n}\n";
    files.put(CONTROLLER_TEST, test);
    files.put("src/test/java/p/Plain.java", "class Plain { void a() { when(s.m(1, any())); } }");
    files.put("src/test/java/p/NullTest.java", null);
    files.put("src/test/java/p/Other.kt", "org.mockito");
    files.put("src/main/java/p/Main.java", "org.mockito when(s.m(1, any()))");
    ImportFixer.Fixes fixes = MockitoRepairs.argumentMatchers(files);
    assertThat(fixes.changed()).containsOnlyKeys(CONTROLLER_TEST);
    assertThat(fixes.notes())
        .containsExactly(
            CONTROLLER_TEST
                + ": mocked calls' arguments (any(…) for request objects read from JSON) (eq(…)"
                + " beside matchers)");
    assertThat(files.get(CONTROLLER_TEST))
        .contains("import static org.mockito.ArgumentMatchers.any;\n")
        .contains("import static org.mockito.ArgumentMatchers.eq;\n")
        .contains("when(service.create(any(FooRequest.class)))")
        .contains("when(service.update(eq(1L), any(FooRequest.class)))")
        .contains("verify(service, times(1)).update(eq(1L), any(FooRequest.class));")
        .contains("when(service.patch(eq(id), any(FooRequest.class)))")
        .contains("when(service.bar(bar))")
        .contains("when(service.eq(eq, \"(s)\"))")
        .contains("when(service.map(new HashMap<String, Long>(), anyLong()))")
        .contains("when(service.lambda(argThat(r -> r.size() > 1), eq(2)))")
        .contains("when(service.unknown(u))")
        .contains("when(service.literal(Foo.BAR))")
        .contains(".when(service).put(eq(99L), any(FooRequest.class));");
    assertThat(MockitoRepairs.argumentMatchers(files).changed()).isEmpty();
  }

  @Test
  void argumentMatchers_qualifiedMatchers() {
    // Run 36: "org.mockito.ArgumentMatchers.any(X.class)" wasn't seen as a matcher, so it was
    // wrapped in eq(…), and Mockito counted 3 matchers for 2 arguments.
    Map<String, String> files = requests();
    String test =
        "import org.mockito.Mock;\n"
            + "class S { void a() {\n"
            + "  doNothing().when(s).update(eq(1L), org.mockito.ArgumentMatchers.any(A.class));\n"
            + "  verify(s).update(eq(1L), eq(org.mockito.ArgumentMatchers.any(A.class)));\n"
            + "  verify(s).delete(eq(eq(2L)));\n"
            + "  verify(s).keep(eq(x), eq(y).z(), anyLong());\n"
            + "} }";
    files.put(SERVICE_TEST, test);
    ImportFixer.Fixes fixes = MockitoRepairs.argumentMatchers(files);
    assertThat(files.get(SERVICE_TEST))
        .contains("update(eq(1L), org.mockito.ArgumentMatchers.any(A.class));\n  verify")
        .contains("verify(s).update(eq(1L), org.mockito.ArgumentMatchers.any(A.class));")
        .contains("verify(s).delete(eq(2L));")
        .contains("verify(s).keep(eq(x), eq(y).z(), anyLong());");
    assertThat(fixes.notes())
        .containsExactly(SERVICE_TEST + ": mocked calls' arguments (matchers taken out of eq(…))");
  }

  @Test
  void argumentMatchers_eqOnlyOutsideMockMvc_andKeepsImports() {
    Map<String, String> files = requests();
    String test =
        "import org.mockito.Mock;\nimport static org.hamcrest.Matchers.eq;\n"
            + "class S { void a() { FooRequest r = null; when(s.m(r, anyString())); } }";
    files.put(SERVICE_TEST, test);
    ImportFixer.Fixes fixes = MockitoRepairs.argumentMatchers(files);
    assertThat(fixes.notes())
        .containsExactly(SERVICE_TEST + ": mocked calls' arguments (eq(…) beside matchers)");
    assertThat(files.get(SERVICE_TEST))
        .contains("when(s.m(eq(r), anyString()))")
        .doesNotContain("ArgumentMatchers.eq");
  }

  @Test
  void requestType() {
    Map<String, String> files = requests();
    files.put("src/test/java/p/TestOnly.java", "class TestOnly {}");
    files.put("src/main/java/p/LombokValue.java", "@Value class LombokValue {}");
    files.put("src/main/java/p/Hashed.java", "@EqualsAndHashCode class Hashed {}");
    assertThat(MockitoRepairs.requestType("r", "FooRequest r = x;", files)).isEqualTo("FooRequest");
    assertThat(MockitoRepairs.requestType("r", "var r = new FooRequest();", files))
        .isEqualTo("FooRequest");
    assertThat(MockitoRepairs.requestType("r", "var r = make();", files)).isNull();
    assertThat(MockitoRepairs.requestType("1L", "", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "TestOnly r;", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "LombokRequest r = x;", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "LombokValue r = x;", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "Hashed r = x;", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "Null r = x;", files)).isNull();
    assertThat(MockitoRepairs.requestType("r", "BarRequest r = x;", files)).isNull();
  }

  @Test
  void unnecessaryStubs_deletesInTestsAndLenientInSetup() {
    String test =
        "package p;\n\nimport org.mockito.Mock;\n\nclass FooServiceTest {\n"
            + "  @BeforeEach\n"
            + "  void setUp() {\n"
            + "    when(repo.findAll()).thenReturn(List.of());\n" // 8
            + "    Mockito.doReturn(1).when(repo).count();\n" // 9
            + "    given(repo.count()).willReturn(1L);\n" // 10
            + "  }\n\n"
            + "  @Test\n"
            + "  @DisplayName(\"x\")\n"
            + "  void creates() {\n"
            + "    when(repo.save(any()))\n" // 16
            + "        .thenReturn(\n"
            + "            entity);\n"
            + "    service.create();\n"
            + "    assertThat(x).isNull(); // not a stub\n" // 20
            + "  }\n}\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(SERVICE_TEST, test);
    String out =
        "FAILED x — unnecessary stubbing at p.FooServiceTest.creates(FooServiceTest.java:16)"
            + " — unnecessary stubbing at p.FooServiceTest.setUp(FooServiceTest.java:8)"
            + " — unnecessary stubbing at p.FooServiceTest.setUp(FooServiceTest.java:9)"
            + " — unnecessary stubbing at p.FooServiceTest.setUp(FooServiceTest.java:10)"
            + " — unnecessary stubbing at p.FooServiceTest.creates(FooServiceTest.java:20)"
            + " — unnecessary stubbing at p.FooServiceTest.creates(FooServiceTest.java:99)"
            + " — unnecessary stubbing at p.Missing.creates(Missing.java:1)"
            + " — unnecessary stubbing at Top.t(Top.java:1)";
    ImportFixer.Fixes fixes = MockitoRepairs.unnecessaryStubs(out, files);
    assertThat(fixes.notes())
        .containsExactly(
            SERVICE_TEST + ": unnecessary stubs (1 removed, 2 in shared setup marked lenient())");
    assertThat(files.get(SERVICE_TEST))
        .contains("import org.mockito.Mock;\nimport static org.mockito.Mockito.lenient;\n")
        .contains("    lenient().when(repo.findAll()).thenReturn(List.of());\n")
        .contains("    Mockito.lenient().doReturn(1).when(repo).count();\n")
        .contains("    given(repo.count()).willReturn(1L);\n")
        .doesNotContain("repo.save")
        .contains("  void creates() {\n    service.create();\n");
    assertThat(MockitoRepairs.unnecessaryStubs(null, files).changed()).isEmpty();
  }

  @Test
  void unnecessaryStubs_onlyQualifiedLenient_noImport() {
    String test =
        "class FooServiceTest {\n  void setUp() {\n    Mockito.when(a.b()).thenReturn(1);\n}}";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(SERVICE_TEST, test);
    String out = "unnecessary stubbing at p.FooServiceTest.setUp(FooServiceTest.java:3)";
    ImportFixer.Fixes fixes = MockitoRepairs.unnecessaryStubs(out, files);
    assertThat(fixes.notes())
        .containsExactly(SERVICE_TEST + ": unnecessary stubs (1 in shared setup marked lenient())");
    assertThat(files.get(SERVICE_TEST))
        .doesNotContain("import")
        .contains("Mockito.lenient().when(a.b())");

    Map<String, String> unended = new LinkedHashMap<>();
    unended.put(SERVICE_TEST, "class T {\n  @Test\n  void t() {\n    when(a.b(\n");
    String at = "unnecessary stubbing at p.FooServiceTest.t(FooServiceTest.java:4)";
    assertThat(MockitoRepairs.unnecessaryStubs(at, unended).changed()).isEmpty();
  }

  @Test
  void isTestMethod_andStatementEnd() {
    String content = "class T {\n  @ParameterizedTest\n  void p() {}\n  void q() {}\n}";
    assertThat(MockitoRepairs.isTestMethod(content, "p")).isTrue();
    assertThat(MockitoRepairs.isTestMethod(content, "q")).isFalse();
    assertThat(MockitoRepairs.isTestMethod(content, "missing")).isFalse();
    List<String> lines = new ArrayList<>(List.of("when(a(", "b));", "x;"));
    assertThat(MockitoRepairs.statementEnd(lines, 0)).isEqualTo(1);
    List<String> many = new ArrayList<>();
    for (int i = 0; i < MockitoRepairs.MAX_STUB_LINES + 2; i++) {
      many.add("when(a(");
    }
    many.add(")));");
    assertThat(MockitoRepairs.statementEnd(many, 0)).isEqualTo(-1);
  }

  @Test
  void withStaticImport() {
    assertThat(MockitoRepairs.withStaticImport("package p;\nclass A {}", "o.M", "eq"))
        .isEqualTo("package p;\n\nimport static o.M.eq;\nclass A {}");
    assertThat(MockitoRepairs.withStaticImport("class A {}", "o.M", "eq"))
        .isEqualTo("import static o.M.eq;\nclass A {}");
    String has = "import static x.Y.eq;\nclass A {}";
    assertThat(MockitoRepairs.withStaticImport(has, "o.M", "eq")).isSameAs(has);
  }

  @Test
  void matchingParenAndSplitArgs() {
    assertThat(MockitoRepairs.matchingParen("(a, \")\", ')', \"\\\")\")", 0)).isEqualTo(19);
    assertThat(MockitoRepairs.matchingParen("(a", 0)).isEqualTo(-1);
    assertThat(MockitoRepairs.splitArgs("  ")).isEmpty();
    assertThat(MockitoRepairs.splitArgs("a, f(b, c), \"d,\\\"e\", 'f', List.of(1, 2)[0], {1, 2}"))
        .containsExactly("a", "f(b, c)", "\"d,\\\"e\"", "'f'", "List.of(1, 2)[0]", "{1, 2}");
  }

  @Test
  void unstubbedLookupLines() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/p/FooServiceImpl.java",
        "class FooServiceImpl {\n" // 1
            + "  Foo get(Long id) {\n" // 2
            + "    return repo.findById(id)\n" // 3
            + "        .orElseThrow(() -> nf());\n" // 4
            + "  }\n" // 5
            + "  Foo held(Long id) {\n" // 6
            + "    Optional<Role> roleOpt = roles.findById(owner.getRole().getId());\n" // 7
            + "    Role role = roleOpt.orElseThrow(() -> nf());\n" // 8
            + "    return x;\n" // 9
            + "  }\n" // 10
            + "  Foo none() { return other.orElseThrow(() -> nf()); }\n" // 11
            + "}\n");
    files.put(SERVICE_TEST, "class FooServiceTest {\n  @Mock Repo repo;\n  @Mock Roles roles;\n}");
    files.put("src/test/java/p/NoMocksTest.java", "class NoMocksTest { Repo repo; }");
    files.put("src/test/java/p/FooServiceImpl.java", "test copy");
    String fail =
        "FAILED %s FooServiceTest.%s(): org.springframework.web.server.ResponseStatusException:"
            + " 404 NOT_FOUND \"x\" (at p.FooServiceImpl.lambda$get$0(%s:%d))\n";
    String out =
        String.format(fail, SERVICE_TEST, "gets", "FooServiceImpl.java", 4)
            + String.format(fail, SERVICE_TEST, "getsAgain", "FooServiceImpl.java", 4)
            + String.format(fail, SERVICE_TEST, "gets", "FooServiceImpl.java", 4)
            + String.format(fail, SERVICE_TEST, "held", "FooServiceImpl.java", 8)
            + String.format(fail, SERVICE_TEST, "none", "FooServiceImpl.java", 11)
            + String.format(fail, SERVICE_TEST, "past", "FooServiceImpl.java", 99)
            + String.format(fail, SERVICE_TEST, "unknownMain", "Gone.java", 4)
            + String.format(fail, "src/test/java/p/Gone.java", "t", "FooServiceImpl.java", 4)
            + String.format(
                fail, "src/test/java/p/NoMocksTest.java", "t", "FooServiceImpl.java", 4);
    String lines = MockitoRepairs.unstubbedLookupLines(out, files);
    assertThat(lines)
        .startsWith("\n960. " + SERVICE_TEST + " — these tests get a 404")
        .contains(
            "gets (repo.findById(id), FooServiceImpl.java:4); getsAgain (repo.findById(id),"
                + " FooServiceImpl.java:4); held (roles.findById(owner.getRole().getId()),"
                + " FooServiceImpl.java:8). Stub exactly that call")
        .doesNotContain("none (")
        .doesNotContain("961.");
    assertThat(MockitoRepairs.unstubbedLookupLines(null, files)).isEmpty();
  }

  @Test
  void existenceLookups() {
    // Run 39: the service guards with existsById and calls deleteById; its tests were written for
    // findById and delete(entity), so both failed through all three repair rounds.
    String service = "src/main/java/p/service/IngredientService.java";
    String test = "src/test/java/p/service/IngredientServiceTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        service,
        """
        class IngredientService {
            public void delete(Long id) {
                if (!ingredientRepository.existsById(id)) {
                    throw new ResourceNotFoundException("Ingredient not found with id " + id);
                }
                ingredientRepository.deleteById(id);
            }
            public IngredientDto get(Long id) {
                return ingredientRepository.findById(id).map(this::toDto).orElseThrow();
            }
        }
        """);
    files.put(
        test,
        """
        class IngredientServiceTest {
            @Mock private IngredientRepository ingredientRepository;
            @InjectMocks private IngredientService ingredientService;

            @Test
            void delete_DeletesIngredient_When_Exists() {
                when(ingredientRepository.findById(10L)).thenReturn(Optional.of(sampleIngredient));

                ingredientService.delete(10L);

                verify(ingredientRepository).findById(10L);
                verify(ingredientRepository).delete(sampleIngredient);
            }

            @Test
            void delete_ThrowsResourceNotFoundException_When_IngredientNotFound() {
                when(ingredientRepository.findById(999L)).thenReturn(Optional.empty());

                assertThrows(ResourceNotFoundException.class, () -> ingredientService.delete(999L));
                verify(ingredientRepository).findById(999L);
                verify(ingredientRepository, never()).delete(any(Ingredient.class));
            }

            @Test
            void get_Missing() {
                when(ingredientRepository.findById(5L)).thenReturn(Optional.empty());
                assertThrows(Exception.class, () -> ingredientService.get(5L));
            }
        }
        """);
    String out =
        "FAILED "
            + test
            + " IngredientServiceTest.delete_DeletesIngredient_When_Exists():"
            + " p.exception.ResourceNotFoundException: 404 NOT_FOUND \"x\"\n"
            + "FAILED "
            + test
            + " IngredientServiceTest.delete_ThrowsResourceNotFoundException_When_IngredientNotFound():"
            + " org.mockito.exceptions.verification.WantedButNotInvoked: Wanted but not invoked\n"
            + "FAILED "
            + test
            + " IngredientServiceTest.get_Missing(): java.lang.AssertionError: x\n";
    ImportFixer.Fixes fixes = MockitoRepairs.existenceLookups(out, files);
    assertThat(fixes.notes())
        .containsExactly(test + ": stubs and verifies the existence checks the code makes (2)");
    String fixed = files.get(test);
    assertThat(fixed)
        .contains(
            """
                    when(ingredientRepository.existsById(10L)).thenReturn(true);

                    ingredientService.delete(10L);

                    verify(ingredientRepository).existsById(10L);
                    verify(ingredientRepository).deleteById(10L);
            """)
        .contains(
            """
                    when(ingredientRepository.existsById(999L)).thenReturn(false);

                    assertThrows(ResourceNotFoundException.class, () -> ingredientService.delete(999L));
                    verify(ingredientRepository).existsById(999L);
                    verify(ingredientRepository, never()).deleteById(any());
            """)
        // get() really calls findById: its test is left alone.
        .contains("when(ingredientRepository.findById(5L)).thenReturn(Optional.empty());");
    // Fixed once: nothing more to do.
    assertThat(MockitoRepairs.existenceLookups(out, files).changed()).isEmpty();
    assertThat(MockitoRepairs.existenceLookups(null, files).changed()).isEmpty();
  }

  @Test
  void existenceLookups_leftAlone() {
    String service = "src/main/java/p/AService.java";
    String test = "src/test/java/p/AServiceTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        service,
        """
        class AService {
            void both(Long id) { if (!repo.existsById(id)) { throw x; } repo.findById(id); }
            void plain(Long id) { if (!repo.existsById(id)) { throw x; } repo.delete(repo.getOne(id)); }
            void byId(Long id) { if (!repo.existsById(id)) { throw x; } repo.deleteById(id); }
        }
        """);
    files.put(
        test,
        """
        class AServiceTest {
            @InjectMocks AService service;
            @Test
            void both() {
                when(repo.findById(1L)).thenReturn(Optional.of(a));
                service.both(1L);
            }
            @Test
            void plain() {
                when(repo.findById(2L)).thenReturn(Optional.of(a));
                service.plain(2L);
                verify(repo).delete(a);
            }
            @Test
            void noId() {
                service.byId(3L);
                verify(repo).delete(a);
            }
            @Test
            void noCall() {
                when(repo.findById(4L)).thenReturn(Optional.of(a));
            }
            @Test
            void unknown() {
                service.gone(5L);
            }
        }
        """);
    files.put("src/test/java/p/NoInjectTest.java", "class NoInjectTest {}");
    files.put("src/test/java/p/OtherTest.java", "@InjectMocks Missing missing;");
    String out =
        Stream.of(
                test + " AServiceTest.both()",
                test + " AServiceTest.plain()",
                test + " AServiceTest.noId()",
                test + " AServiceTest.noCall()",
                test + " AServiceTest.unknown()",
                test + " AServiceTest.absent()",
                "src/test/java/p/NoInjectTest.java NoInjectTest.x()",
                "src/test/java/p/OtherTest.java OtherTest.x()",
                "src/test/java/p/Gone.java Gone.x()")
            .map(l -> "FAILED " + l + ": java.lang.AssertionError\n")
            .collect(Collectors.joining());
    ImportFixer.Fixes fixes = MockitoRepairs.existenceLookups(out, files);
    // Only plain() changes: its stub (delete stays, the code calls delete itself).
    assertThat(fixes.notes())
        .containsExactly(test + ": stubs and verifies the existence checks the code makes (1)");
    assertThat(files.get(test))
        .contains(
            "when(repo.existsById(2L)).thenReturn(true);\n        service.plain(2L);\n"
                + "        verify(repo).delete(a);")
        .contains("when(repo.findById(1L))")
        .contains("service.byId(3L);\n        verify(repo).delete(a);");
  }

  @Test
  void existenceStubs() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/p/FooServiceImpl.java",
        "class FooServiceImpl {\n" // 1
            + "  List<Bar> bars(Long fooId) {\n" // 2
            + "    if (!fooRepository.existsById(fooId)) {\n" // 3
            + "      throw new ResponseStatusException(HttpStatus.NOT_FOUND, \"x\");\n" // 4
            + "    }\n" // 5
            + "    return List.of();\n" // 6
            + "  }\n" // 7
            + "  void plain(Long id) {\n" // 8
            + "    throw new ResponseStatusException(HttpStatus.NOT_FOUND, \"y\");\n" // 9
            + "  }\n" // 10
            + "}\n");
    files.put(
        SERVICE_TEST,
        "import static org.mockito.Mockito.when;\n"
            + "class FooServiceTest {\n"
            + "  @Mock FooRepository fooRepository;\n"
            + "  @Test\n"
            + "  void bars() {\n"
            + "    when(fooRepository.findById(1L)).thenReturn(Optional.of(foo));\n"
            + "    service.bars(1L);\n"
            + "  }\n"
            + "  @Test\n"
            + "  void barsStubbed() {\n"
            + "    when(fooRepository.existsById(1L)).thenReturn(false);\n"
            + "  }\n"
            + "}\n");
    String fail =
        "FAILED %s FooServiceTest.%s(): org.springframework.web.server.ResponseStatusException:"
            + " 404 NOT_FOUND \"x\" (at p.FooServiceImpl.%s(FooServiceImpl.java:%d))\n";
    String out =
        String.format(fail, SERVICE_TEST, "bars", "bars", 4)
            + String.format(fail, SERVICE_TEST, "bars", "bars", 4)
            + String.format(fail, SERVICE_TEST, "barsStubbed", "bars", 4)
            + String.format(fail, SERVICE_TEST, "missing", "bars", 4)
            + String.format(fail, SERVICE_TEST, "bars", "plain", 9)
            + String.format(fail, SERVICE_TEST, "bars", "bars", 99)
            + String.format(fail, "src/test/java/p/Gone.java", "bars", "bars", 4);
    ImportFixer.Fixes fixes = MockitoRepairs.existenceStubs(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(SERVICE_TEST);
    assertThat(files.get(SERVICE_TEST))
        .contains("import static org.mockito.ArgumentMatchers.any;")
        .contains(
            "  void bars() {\n"
                + "    when(fooRepository.existsById(any())).thenReturn(true);\n"
                + "    when(fooRepository.findById(1L))")
        .containsOnlyOnce("existsById(any())")
        .contains("when(fooRepository.existsById(1L)).thenReturn(false);");
    assertThat(fixes.notes())
        .containsExactly(SERVICE_TEST + ": stubs the existence checks the code makes (1)");
    assertThat(MockitoRepairs.existenceStubs(null, files).changed()).isEmpty();
  }

  @Test
  void invocationCounts() {
    String test = "src/test/java/p/EventServiceTest.java";
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        test,
        "class EventServiceTest {\n"
            + "  @Test\n"
            + "  void create() {\n"
            + "    service.create(req);\n"
            + "    verify(venueRepository, times(2)).findById(1L);\n"
            + "    verify(eventRepository).save(any());\n"
            + "  }\n"
            + "  @Test\n"
            + "  void update() {\n"
            + "    verify(venueRepository).findById(1L);\n"
            + "  }\n"
            + "  @Test\n"
            + "  void other() {\n"
            + "    verify(venueRepository, times(2)).findById(1L);\n"
            + "  }\n"
            + "}\n");
    String out =
        "FAILED "
            + test
            + " EventServiceTest.create(): org.mockito.exceptions.verification.TooFewActualInvocations:"
            + " venueRepository.findById(1L); Wanted 2 times: But was 1 time: (at"
            + " p.EventServiceTest.create(EventServiceTest.java:5))\n"
            + "FAILED "
            + test
            + " EventServiceTest.update(): org.mockito.exceptions.verification.TooManyActualInvocations:"
            + " venueRepository.findById(1L); Wanted 1 time: But was 2 times: (at"
            + " p.EventServiceTest.update(EventServiceTest.java:10))\n"
            + "FAILED src/test/java/p/GoneTest.java GoneTest.x():"
            + " org.mockito.exceptions.verification.TooManyActualInvocations: a.b(); Wanted 1 time:"
            + " But was 2 times:\n";
    ImportFixer.Fixes fixes = MockitoRepairs.invocationCounts(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(test);
    assertThat(files.get(test))
        .contains(
            "  void create() {\n    service.create(req);\n    verify(venueRepository).findById(1L);")
        .contains("verify(eventRepository).save(any());")
        .contains("  void update() {\n    verify(venueRepository, times(2)).findById(1L);")
        .contains("  void other() {\n    verify(venueRepository, times(2)).findById(1L);");
    assertThat(fixes.notes())
        .containsExactly(test + ": verifies as many calls as the code makes (2)");
    assertThat(MockitoRepairs.invocationCounts(out, files).changed()).isEmpty();
    assertThat(MockitoRepairs.invocationCounts(null, files).changed()).isEmpty();
  }

  @Test
  void discardedSaves() {
    Map<String, String> files = new LinkedHashMap<>();
    String impl = "src/main/java/p/FooServiceImpl.java";
    files.put(
        impl,
        "class FooServiceImpl {\n"
            + "  FooDto create(FooDto dto) {\n"
            + "    Foo entity = toEntity(dto);\n"
            + "    fooRepository.save(entity);\n"
            + "    auditLog.save(entity);\n"
            + "    return toDto(entity);\n"
            + "  }\n"
            + "  FooDto update(Foo foo) {\n"
            + "    foo = fooRepository.save(foo);\n"
            + "    fooRepository.saveAndFlush(foo);\n"
            + "    return toDto(foo);\n"
            + "  }\n"
            + "}\n");
    files.put("src/main/java/p/Other.java", "class Other {\n    fooRepository.save(x);\n}\n");
    files.put(
        SERVICE_TEST,
        "class FooServiceTest {\n"
            + "  @Test\n"
            + "  void create() {\n"
            + "    when(fooRepository.save(any(Foo.class))).thenReturn(saved);\n"
            + "  }\n"
            + "}\n");
    String out =
        "FAILED "
            + SERVICE_TEST
            + " FooServiceTest.create(): org.opentest4j.AssertionFailedError: expected: <1> but"
            + " was: <null> (at p.FooServiceTest.create(FooServiceTest.java:12))\n"
            + "FAILED src/test/java/p/GoneTest.java GoneTest.x(): boom\n";
    ImportFixer.Fixes fixes = MockitoRepairs.discardedSaves(out, files);
    assertThat(fixes.changed()).containsOnlyKeys(impl);
    assertThat(files.get(impl))
        .contains("    entity = fooRepository.save(entity);\n")
        .contains("    auditLog.save(entity);\n")
        .contains("    foo = fooRepository.save(foo);\n")
        .contains("    foo = fooRepository.saveAndFlush(foo);\n");
    assertThat(fixes.notes())
        .containsExactly(impl + ": keeps what the repository's save returns (2)");
    assertThat(MockitoRepairs.discardedSaves(out, files).changed()).isEmpty();
    assertThat(MockitoRepairs.discardedSaves(null, files).changed()).isEmpty();
    // A test that doesn't stub save with a return value changes nothing.
    files.put(SERVICE_TEST, "class FooServiceTest {}\n");
    files.put(impl, "class FooServiceImpl {\n    fooRepository.save(e);\n}\n");
    assertThat(MockitoRepairs.discardedSaves(out, files).changed()).isEmpty();
  }

  @Test
  void injectMocksInitializers() {
    String test =
        "class FooTest {\n  @Mock private Repo repo;\n\n  @InjectMocks\n"
            + "  private FooService service = new FooServiceImpl(repo, other);\n}\n";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/FooTest.java", test);
    files.put("src/test/java/p/BarTest.java", "@InjectMocks private Bar bar;");
    files.put("src/test/java/p/Null.java", null);
    files.put("src/main/java/p/Foo.java", "@InjectMocks private A a = new B();");
    ImportFixer.Fixes fixes = MockitoRepairs.injectMocksInitializers(files);
    assertThat(fixes.changed()).containsOnlyKeys("src/test/java/p/FooTest.java");
    assertThat(files.get("src/test/java/p/FooTest.java"))
        .contains("  @InjectMocks\n  private FooServiceImpl service;\n")
        .doesNotContain("new FooServiceImpl");
    assertThat(fixes.notes()).hasSize(1);
  }

  @Test
  void unwantedVerifies() {
    String test =
        String.join(
            "\n",
            "package p;", // 1
            "", // 2
            "import static org.mockito.Mockito.*;", // 3
            "", // 4
            "class FooTest {", // 5
            "  @Test", // 6
            "  void testDelete() {", // 7
            "    doNothing().when(repo).deleteById(1L);", // 8
            "    service.delete(1L);", // 9
            "    verify(repo, times(1)).deleteById(1L);", // 10
            "    verify(repo).saveAll(list);", // 11
            "  }", // 12
            "}");
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/FooTest.java", test);
    String output =
        "FAILED a — verify at p.FooTest.testDelete(FooTest.java:10) wants repo.deleteById(…)"
            + " but the code called repo.findById(1 arg), repo.delete(1 arg)\n"
            + "FAILED b — verify at p.FooTest.testDelete(FooTest.java:11) wants repo.saveAll(…)"
            + " but the code called repo.save(1 arg), repo.saveAllAndFlush(1 arg)\n"
            + "FAILED c — verify at p.FooTest.x(FooTest.java:11) wants repo.saveAll(…)"
            + " but the code called other.save(1 arg)\n"
            + "FAILED d — verify at p.GoneTest.x(GoneTest.java:11) wants repo.saveAll(…)"
            + " but the code called repo.save(1 arg)\n"
            + "FAILED e — verify at p.FooTest.x(FooTest.java:2) wants repo.deleteById(…)"
            + " but the code called repo.delete(1 arg)\n"
            + "FAILED f — verify at p.FooTest.x(FooTest.java:99) wants repo.deleteById(…)"
            + " but the code called repo.delete(1 arg)\n";
    ImportFixer.Fixes fixes = MockitoRepairs.unwantedVerifies(output, files);
    assertThat(fixes.changed()).containsOnlyKeys("src/test/java/p/FooTest.java");
    assertThat(files.get("src/test/java/p/FooTest.java"))
        .contains("    verify(repo, times(1)).delete(any());")
        .contains("import static org.mockito.ArgumentMatchers.any;")
        .contains("verify(repo).saveAll(list);")
        .doesNotContain("doNothing()");
    assertThat(fixes.notes()).hasSize(1);
    assertThat(MockitoRepairs.unwantedVerifies(null, files).changed()).isEmpty();
    files.put(
        "src/test/java/p/ZTest.java",
        "class ZTest {\n  void t() {\n    verify(repo).flushAll(;\n  }\n}");
    assertThat(
            MockitoRepairs.unwantedVerifies(
                    "— verify at p.ZTest.t(ZTest.java:3) wants repo.flushAll(…) but the code called"
                        + " repo.flush(0 args)",
                    files)
                .changed())
        .isEmpty();
    files.put(
        "src/test/java/p/YTest.java",
        "class YTest {\n  void t() {\n    verify(repo).flushAll();\n  }\n}");
    MockitoRepairs.unwantedVerifies(
        "— verify at p.YTest.t(YTest.java:3) wants repo.flushAll(…) but the code called"
            + " repo.flush(0 args)",
        files);
    assertThat(files.get("src/test/java/p/YTest.java"))
        .contains("verify(repo).flush();")
        .doesNotContain("import static");
  }

  @Test
  void voidStubs_bdd() {
    String test =
        String.join(
            "\n",
            "package p;", // 1
            "", // 2
            "import static org.mockito.BDDMockito.given;", // 3
            "class FooTest {", // 4
            "  void a() {", // 5
            "    given(service.delete(999L)).willThrow(ex);", // 6
            "    given(service.clear()).willReturn(null);", // 7
            "    given(service.mixed()).thenReturn(null);", // 8
            "  }", // 9
            "}");
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/FooTest.java", test);
    String out =
        "/abs/src/test/java/p/FooTest.java:6: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/FooTest.java:7: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/FooTest.java:8: error: 'void' type not allowed here\n";
    ImportFixer.Fixes fixes = MockitoRepairs.voidStubs(out, files);
    assertThat(files.get("src/test/java/p/FooTest.java"))
        .contains("    willThrow(ex).given(service).delete(999L);\n")
        .contains("    willDoNothing().given(service).clear();\n")
        .contains("    given(service.mixed()).thenReturn(null);")
        .contains("import static org.mockito.BDDMockito.willThrow;")
        .contains("import static org.mockito.BDDMockito.willDoNothing;");
    assertThat(fixes.notes()).singleElement().asString().contains("willDoNothing/willThrow");
  }

  @Test
  void voidStubs() {
    String test =
        String.join(
            "\n",
            "package p;", // 1
            "", // 2
            "import static org.mockito.Mockito.when;", // 3
            "class FooTest {", // 4
            "  void a() {", // 5
            "    when(service.delete(999L))", // 6
            "        .thenThrow(new Nope(HttpStatus.NOT_FOUND, \"x\"));", // 7
            "    when(service.clear()).thenReturn(null);", // 8
            "    when(service.find(1L)).thenCallRealMethod();", // 9
            "    x = when(service.find(1L)).thenReturn(null);", // 10
            "  }", // 11
            "}");
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/test/java/p/FooTest.java", test);
    files.put("src/test/java/p/Null.java", null);
    String out =
        "/abs/src/test/java/p/FooTest.java:6: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/FooTest.java:8: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/FooTest.java:9: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/FooTest.java:10: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/FooTest.java:99: error: 'void' type not allowed here\n"
            + "/abs/src/test/java/p/Null.java:1: error: 'void' type not allowed here\n";
    ImportFixer.Fixes fixes = MockitoRepairs.voidStubs(out, files);
    assertThat(files.get("src/test/java/p/FooTest.java"))
        .contains(
            "    doThrow(new Nope(HttpStatus.NOT_FOUND, \"x\")).when(service).delete(999L);\n"
                + "    doNothing().when(service).clear();\n"
                + "    when(service.find(1L)).thenCallRealMethod();\n"
                + "    x = when(service.find(1L)).thenReturn(null);")
        .contains("import static org.mockito.Mockito.doThrow;")
        .contains("import static org.mockito.Mockito.doNothing;");
    assertThat(fixes.notes()).hasSize(1);
    assertThat(MockitoRepairs.voidStubs(null, files).changed()).isEmpty();
    files.put("src/test/java/p/B.java", "class B {\n    when(a.b(;\n}");
    assertThat(
            MockitoRepairs.voidStubs(
                    "src/test/java/p/B.java:2: error: 'void' type not allowed here", files)
                .changed())
        .isEmpty();
  }
}
