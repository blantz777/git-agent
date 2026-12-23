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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The chat completions client git-agent writes into a new backend whose description calls an
 * OpenAI-compatible API (run 86): {@code <package>.llm.ChatCompletionsClient} and its test, from
 * {@code templates/backend/llm/}. The coder's own clients got the call wrong in ways its tests hid:
 * run 86's service read the résumé's fields from the response envelope instead of {@code
 * choices[0].message.content}, and its tests stubbed {@code RestClient}'s {@code body(any())},
 * which binds to another overload than the service's call, so Mockito's strict stubs failed and the
 * service's catch-all reported "LLM service unavailable".
 */
final class LlmClient {

  private static final Pattern WANTED =
      Pattern.compile(
          "(?i)chat[ -]?completions?\\b|openai[- ]compatible|\\bLLMs?\\b|\\blanguage model");

  private static final String DIR = "backend/llm/";
  private static final String CLIENT = "ChatCompletionsClient";
  private static final String CONFIG = "LlmClientConfig";

  // Run 91: the coder never made the client a bean. Its properties come from the description:
  // "base URL from the property meetings.llm.base-url (default http://…/v1), model from
  // meetings.llm.model (default brainiac), a request timeout of 3 minutes".
  private static final Pattern PREFIX = Pattern.compile("([\\w.-]+)\\.base-url\\b");
  private static final Pattern BASE_URL =
      Pattern.compile("\\.base-url\\W{0,3}\\(default:? (https?://[^\\s)]+)\\)");
  private static final Pattern MODEL =
      Pattern.compile("\\.model\\W{0,3}\\(default:? ([^\\s)]+)\\)");
  private static final Pattern TIMEOUT = Pattern.compile("(?i)timeout of (\\d+) (second|minute)s?");

  private LlmClient() {}

  /**
   * Whether an app's description asks for a chat completions call.
   *
   * @param description the app's description
   * @return whether the backend gets the client
   */
  static boolean wanted(String description) {
    return description != null && WANTED.matcher(description).find();
  }

  /**
   * The client, its config (a bean from the properties the description names) and its test, in the
   * app's package.
   *
   * @param javaPackage the app's base package
   * @param description the app's description
   * @return path → content
   */
  static Map<String, String> files(String javaPackage, String description) {
    String dir = javaPackage.replace('.', '/') + "/llm/";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/" + dir + CLIENT + ".java", fill(CLIENT + ".java", javaPackage));
    files.put(
        "src/main/java/" + dir + CONFIG + ".java",
        fill(CONFIG + ".java", javaPackage)
            .replace("{{prefix}}", group(PREFIX, description, "app.llm"))
            .replace("{{baseUrl}}", group(BASE_URL, description, "http://localhost:8080/v1"))
            .replace("{{model}}", group(MODEL, description, "default"))
            .replace("{{timeout}}", timeout(description)));
    files.put(
        "src/test/java/" + dir + CLIENT + "Test.java", fill(CLIENT + "Test.java", javaPackage));
    return files;
  }

  /**
   * The properties the config reads, under the description's prefix.
   *
   * @param description the app's description
   * @return e.g. {@code meetings.llm}
   */
  static String prefix(String description) {
    return group(PREFIX, description, "app.llm");
  }

  private static String group(Pattern p, String text, String fallback) {
    Matcher m = p.matcher(text == null ? "" : text);
    return m.find() ? m.group(1).replaceAll("[.,;:]+$", "") : fallback;
  }

  private static String timeout(String description) {
    Matcher m = TIMEOUT.matcher(description == null ? "" : description);
    if (!m.find()) {
      return "PT2M";
    }
    return "PT" + m.group(1) + ("second".equalsIgnoreCase(m.group(2)) ? "S" : "M");
  }

  private static String fill(String template, String javaPackage) {
    return Templates.text(DIR + template).replace("{{javaPackage}}", javaPackage);
  }

  /**
   * Whether a planned file is the client or its test, under any folder: the coder skips it.
   *
   * @param path the planned path
   * @return whether it is git-agent's
   */
  static boolean covers(String path) {
    String name = path.substring(path.lastIndexOf('/') + 1);
    return (CLIENT + ".java").equals(name)
        || (CLIENT + "Test.java").equals(name)
        || (CONFIG + ".java").equals(name);
  }

  /**
   * What the planner and coder are told about the client.
   *
   * @param javaPackage the app's base package
   * @return the note
   */
  static String notes(String javaPackage, String description) {
    String type = javaPackage + ".llm." + CLIENT;
    String p = prefix(description);
    return "The app calls a chat completions API, so git-agent wrote "
        + type
        + ", its test, and "
        + javaPackage
        + ".llm."
        + CONFIG
        + ", which makes it the app's one bean from the properties "
        + p
        + ".base-url, "
        + p
        + ".model and "
        + p
        + ".timeout (do not list or rewrite them, and declare no other "
        + CLIENT
        + " bean): String complete(String system, String user) and String complete(String"
        + " system, String user, Map<String, Object> responseFormat) return the answer's message"
        + " content (choices[0].message.content) already taken out of the response, so parse"
        + " that text (for a JSON format, the JSON itself) and never the whole response; static"
        + " Map<String, Object> jsonSchema(String name, Map<String, Object> schema) builds a"
        + " json_schema response_format; a failed call or an answer without text throws the"
        + " unchecked "
        + CLIENT
        + ".ChatCompletionsException. Inject it by constructor and make every chat completions"
        + " call through it, never with RestClient yourself. In tests, mock "
        + CLIENT
        + " (@Mock in a service test, @MockitoBean in a web test) and stub complete(...) to return"
        + " the answer's text; never mock RestClient.";
  }
}
