package {{javaPackage}}.llm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls an OpenAI-compatible chat completions API and returns the answer's text, already taken out
 * of the response ({@code choices[0].message.content}). Written by git-agent.
 */
public class ChatCompletionsClient {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RestClient http;
  private final String model;

  /**
   * Creates the client.
   *
   * @param builder Spring's RestClient builder
   * @param baseUrl the API's base URL, e.g. {@code http://host:8080/v1}
   * @param model the model to ask
   * @param timeout how long to wait for an answer
   */
  public ChatCompletionsClient(
      RestClient.Builder builder, String baseUrl, String model, Duration timeout) {
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
    factory.setReadTimeout(timeout);
    this.http = builder.baseUrl(baseUrl).requestFactory(factory).build();
    this.model = model;
  }

  /** Creates the client over a ready RestClient (tests bind a MockRestServiceServer to it). */
  ChatCompletionsClient(RestClient http, String model) {
    this.http = http;
    this.model = model;
  }

  /**
   * Asks the model.
   *
   * @param system the system prompt, or null for none
   * @param user the user message
   * @return the answer's text
   * @throws ChatCompletionsException when the call fails or the answer has no text
   */
  public String complete(String system, String user) {
    return complete(system, user, null);
  }

  /**
   * Asks the model for an answer in a given format.
   *
   * @param system the system prompt, or null for none
   * @param user the user message
   * @param responseFormat the {@code response_format} to send, e.g. {@link #jsonSchema}; null for
   *     none
   * @return the answer's text (for a JSON format, the JSON itself)
   * @throws ChatCompletionsException when the call fails or the answer has no text
   */
  public String complete(String system, String user, Map<String, Object> responseFormat) {
    List<Map<String, String>> messages = new ArrayList<>();
    if (system != null && !system.isBlank()) {
      messages.add(Map.of("role", "system", "content", system));
    }
    messages.add(Map.of("role", "user", "content", user));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", model);
    body.put("messages", messages);
    if (responseFormat != null) {
      body.put("response_format", responseFormat);
    }
    String raw;
    try {
      raw =
          http.post()
              .uri("/chat/completions")
              .contentType(MediaType.APPLICATION_JSON)
              .body(body)
              .retrieve()
              .body(String.class);
    } catch (RestClientException e) {
      throw new ChatCompletionsException("The chat completions call failed: " + e.getMessage(), e);
    }
    return content(raw);
  }

  /**
   * A {@code response_format} that holds the answer to a JSON schema.
   *
   * @param name the schema's name
   * @param schema the JSON schema
   * @return the response format
   */
  public static Map<String, Object> jsonSchema(String name, Map<String, Object> schema) {
    return Map.of(
        "type", "json_schema", "json_schema", Map.of("name", name, "schema", schema, "strict", true));
  }

  static String content(String raw) {
    JsonNode content;
    try {
      content =
          JSON.readTree(raw == null ? "" : raw)
              .path("choices")
              .path(0)
              .path("message")
              .path("content");
    } catch (JacksonException e) {
      throw new ChatCompletionsException("The chat completions answer isn't JSON", e);
    }
    if (!content.isString() || content.asString().isBlank()) {
      throw new ChatCompletionsException("The chat completions answer has no message content", null);
    }
    return content.asString();
  }

  /** The call failed, or its answer had no text. */
  public static class ChatCompletionsException extends RuntimeException {

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     * @param cause the cause, or null
     */
    public ChatCompletionsException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
