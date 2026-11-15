package com.lantz.gitagent.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Model-free help for the repair rounds of generated apps: a {@code tsconfig} reference to a file
 * that doesn't exist is dropped, and the failed tests of a Gradle build are read from its JUnit XML
 * reports so the planner sees which tests failed and why.
 */
final class BuildRepairs {

  private static final Logger log = LoggerFactory.getLogger(BuildRepairs.class);

  private BuildRepairs() {}

  private static final ObjectMapper JSONC =
      JsonMapper.builder()
          .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
          .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
          .build();

  // tsc: "tsconfig.json(25,18): error TS6053: File '/abs/tsconfig.node.json' not found."
  private static final Pattern MISSING_REFERENCE =
      Pattern.compile(
          "((?:[\\w.-]+/)*tsconfig[\\w.-]*\\.json)\\(\\d+,\\d+\\): error TS6053: File '([^']+)'"
              + " not found");

  /**
   * Drops each {@code references} entry of a {@code tsconfig*.json} that points at a file tsc
   * reports missing (TS6053), and the {@code references} list if that empties it. In run 8 the web
   * app's {@code tsconfig.json} referenced a {@code tsconfig.node.json} nobody wrote, and tsc
   * stopped there for every round.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; changed files are updated here
   * @return the changed files and a note per dropped reference
   */
  static ImportFixer.Fixes tsconfigReferences(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    if (buildOutput == null) {
      return new ImportFixer.Fixes(changed, notes);
    }
    Matcher m = MISSING_REFERENCE.matcher(buildOutput);
    while (m.find()) {
      String config = m.group(1);
      String missing = m.group(2).substring(m.group(2).lastIndexOf('/') + 1);
      String content = changed.getOrDefault(config, files.get(config));
      String fixed = content == null ? null : withoutReference(content, missing);
      if (fixed != null) {
        changed.put(config, fixed);
        notes.add(config + ": dropped the reference to missing " + missing);
      }
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** The tsconfig without references to {@code missing} (by file name), or null if none. */
  static String withoutReference(String tsconfig, String missing) {
    JsonNode root;
    try {
      root = JSONC.readTree(tsconfig);
    } catch (JsonProcessingException e) {
      return null;
    }
    if (!(root instanceof ObjectNode obj) || !(obj.get("references") instanceof ArrayNode refs)) {
      return null;
    }
    boolean removed = false;
    for (Iterator<JsonNode> it = refs.elements(); it.hasNext(); ) {
      String path = it.next().path("path").asText("");
      String name = path.substring(path.lastIndexOf('/') + 1);
      if (name.equals(missing) || (name + ".json").equals(missing)) {
        it.remove();
        removed = true;
      }
    }
    if (!removed) {
      return null;
    }
    if (refs.isEmpty()) {
      obj.remove("references");
    }
    return obj.toPrettyString() + "\n";
  }

  // tsc: "error TS2305: Module '\"@testing-library/react\"' has no exported member 'screen'."
  private static final Pattern RTL_MISSING_DOM =
      Pattern.compile(
          "error TS2305: Module '\"@testing-library/react\"' has no exported member '"
              + "(screen|waitFor|within|fireEvent|waitForElementToBeRemoved|getByRole|prettyDOM)'");

  /** The {@code @testing-library/dom} version added when it's missing. */
  static final String TESTING_LIBRARY_DOM_VERSION = "^10.4.0";

  /**
   * Adds {@code @testing-library/dom} to {@code package.json}'s devDependencies when tsc says
   * {@code @testing-library/react} doesn't export {@code screen}, {@code waitFor} and the like:
   * React Testing Library 16 re-exports them from its peer {@code @testing-library/dom}, which npm
   * doesn't install with {@code --legacy-peer-deps}. In run 9 three test-only rounds juggled the
   * test's imports and left one error each time.
   *
   * @param buildOutput the failed build's output
   * @param files the project's files; {@code package.json} is updated here
   * @return the changed {@code package.json} and a note, or nothing
   */
  static ImportFixer.Fixes testingLibraryDom(String buildOutput, Map<String, String> files) {
    Map<String, String> changed = new LinkedHashMap<>();
    List<String> notes = new ArrayList<>();
    String pkg = files.get("package.json");
    if (buildOutput == null || pkg == null || !RTL_MISSING_DOM.matcher(buildOutput).find()) {
      return new ImportFixer.Fixes(changed, notes);
    }
    try {
      JsonNode root = JSONC.readTree(pkg);
      if (root instanceof ObjectNode obj
          && !obj.path("dependencies").has("@testing-library/dom")
          && !obj.path("devDependencies").has("@testing-library/dom")) {
        ObjectNode dev =
            obj.get("devDependencies") instanceof ObjectNode d
                ? d
                : obj.putObject("devDependencies");
        dev.put("@testing-library/dom", TESTING_LIBRARY_DOM_VERSION);
        changed.put("package.json", obj.toPrettyString() + "\n");
        notes.add(
            "package.json: added @testing-library/dom "
                + TESTING_LIBRARY_DOM_VERSION
                + " (the peer of @testing-library/react)");
      }
    } catch (JsonProcessingException e) {
      log.debug("BuildRepairs: package.json isn't JSON: {}", e.getMessage());
    }
    files.putAll(changed);
    return new ImportFixer.Fixes(changed, notes);
  }

  /** Failed tests listed per build, at most. */
  static final int MAX_FAILURES = 30;

  /** Characters of a failure message kept. */
  static final int MAX_MESSAGE = 240;

  private static final Pattern TESTS_RAN = Pattern.compile("\\d+ tests? completed, \\d+ failed");

  /**
   * Adds the failed tests to a Gradle build's output when its tests ran and some failed: Gradle's
   * own output (the end of it, all the report gets) says only "84 tests completed, 25 failed". Each
   * line names the test file, the test and the first line of its failure, plus the first stack
   * frame in the app's own code. In run 8 the API compiled and 25 of 84 tests failed; the planner,
   * seeing no names, rewrote ten services twice and broke the build.
   *
   * @param result the build's result
   * @param repoDir the repo root ({@code build/test-results/test})
   * @param files the project's files, to name each test's source file
   * @param javaPackage the app's package, for the stack frame
   * @return the result, with a "Failed tests" section appended if there were any
   */
  static BuildVerifier.Result withTestFailures(
      BuildVerifier.Result result, File repoDir, Map<String, String> files, String javaPackage) {
    if (result.status() != BuildVerifier.Status.FAILED
        || javaPackage == null
        || !TESTS_RAN.matcher(result.output()).find()) {
      return result;
    }
    List<String> failures =
        testFailures(new File(repoDir, "build/test-results/test"), files, javaPackage);
    if (failures.isEmpty()) {
      return result;
    }
    return new BuildVerifier.Result(
        result.status(),
        result.output() + "\n\nFailed tests (build/test-results):\n" + String.join("\n", failures));
  }

  /**
   * Reads the failed tests from JUnit XML reports.
   *
   * @param dir {@code build/test-results/test}
   * @param files the project's files
   * @param javaPackage the app's package
   * @return lines {@code "FAILED path Class.method: message (at frame)"}, at most {@link
   *     #MAX_FAILURES}
   */
  static List<String> testFailures(File dir, Map<String, String> files, String javaPackage) {
    File[] reports = dir.listFiles((d, n) -> n.startsWith("TEST-") && n.endsWith(".xml"));
    List<String> out = new ArrayList<>();
    if (reports == null) {
      return out;
    }
    Arrays.sort(reports, Comparator.comparing(File::getName));
    for (File report : reports) {
      try {
        NodeList cases = parse(report).getElementsByTagName("testcase");
        for (int i = 0; i < cases.getLength() && out.size() < MAX_FAILURES; i++) {
          Element tc = (Element) cases.item(i);
          NodeList fails = tc.getElementsByTagName("failure");
          if (fails.getLength() == 0) {
            fails = tc.getElementsByTagName("error");
          }
          if (fails.getLength() > 0) {
            out.add(line(tc, (Element) fails.item(0), files, javaPackage));
          }
        }
      } catch (IOException | SAXException | ParserConfigurationException e) {
        log.debug("BuildRepairs: can't read {}: {}", report, e.getMessage());
      }
    }
    return out;
  }

  private static String line(
      Element tc, Element failure, Map<String, String> files, String javaPackage) {
    String cls = tc.getAttribute("classname");
    String path = "src/test/java/" + cls.replace('.', '/') + ".java";
    String where = files.containsKey(path) ? path : cls;
    String message = failure.getAttribute("message");
    if (message.isBlank()) {
      message = failure.getAttribute("type");
    }
    message = message.lines().findFirst().orElse("").strip();
    if (message.length() > MAX_MESSAGE) {
      message = message.substring(0, MAX_MESSAGE) + "…";
    }
    String frame =
        failure
            .getTextContent()
            .lines()
            .map(String::strip)
            .filter(l -> l.startsWith("at " + javaPackage + "."))
            .findFirst()
            .map(l -> " (" + l + ")")
            .orElse("");
    String simple = cls.substring(cls.lastIndexOf('.') + 1);
    return "FAILED "
        + where
        + " "
        + simple
        + "."
        + tc.getAttribute("name")
        + ": "
        + message
        + frame;
  }

  private static Document parse(File xml)
      throws ParserConfigurationException, IOException, SAXException {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
    DocumentBuilder b = f.newDocumentBuilder();
    return b.parse(xml);
  }
}
