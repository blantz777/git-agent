package com.lantz.gitagent.tools;

import java.util.LinkedHashMap;
import java.util.Map;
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
   * The client and its test, in the app's package.
   *
   * @param javaPackage the app's base package
   * @return path → content
   */
  static Map<String, String> files(String javaPackage) {
    String dir = javaPackage.replace('.', '/') + "/llm/";
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/main/java/" + dir + CLIENT + ".java", fill(CLIENT + ".java", javaPackage));
    files.put(
        "src/test/java/" + dir + CLIENT + "Test.java", fill(CLIENT + "Test.java", javaPackage));
    return files;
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
    return (CLIENT + ".java").equals(name) || (CLIENT + "Test.java").equals(name);
  }

  /**
   * What the planner and coder are told about the client.
   *
   * @param javaPackage the app's base package
   * @return the note
   */
  static String notes(String javaPackage) {
    String type = javaPackage + ".llm." + CLIENT;
    return "The app calls a chat completions API, so git-agent wrote "
        + type
        + " and its test (do not list or rewrite them): new "
        + CLIENT
        + "(RestClient.Builder builder, String baseUrl, String model, Duration timeout) applies"
        + " the timeout; String complete(String system, String user) and String complete(String"
        + " system, String user, Map<String, Object> responseFormat) return the answer's message"
        + " content (choices[0].message.content) already taken out of the response, so parse"
        + " that text (for a JSON format, the JSON itself) and never the whole response; static"
        + " Map<String, Object> jsonSchema(String name, Map<String, Object> schema) builds a"
        + " json_schema response_format; a failed call or an answer without text throws the"
        + " unchecked "
        + CLIENT
        + ".ChatCompletionsException. Make it a @Bean in a @Configuration class from the app's own"
        + " properties, and make every chat completions call through it, never with RestClient"
        + " yourself. In tests, mock "
        + CLIENT
        + " (@Mock in a service test, @MockitoBean in a web test) and stub complete(...) to return"
        + " the answer's text; never mock RestClient.";
  }
}
