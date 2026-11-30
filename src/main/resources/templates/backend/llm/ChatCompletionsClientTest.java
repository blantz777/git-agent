package {{javaPackage}}.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ChatCompletionsClientTest {

  private MockRestServiceServer server;
  private ChatCompletionsClient client;

  @BeforeEach
  void setUp() {
    RestClient.Builder builder = RestClient.builder().baseUrl("http://llm.test/v1");
    server = MockRestServiceServer.bindTo(builder).build();
    client = new ChatCompletionsClient(builder.build(), "test-model");
  }

  @Test
  void returnsTheAnswersContentAndSendsTheFormat() {
    server
        .expect(requestTo("http://llm.test/v1/chat/completions"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("\"json_schema\"")))
        .andExpect(content().string(org.hamcrest.Matchers.containsString("\"test-model\"")))
        .andRespond(
            withSuccess(
                "{\"choices\":[{\"message\":{\"content\":\"{\\\"a\\\":1}\"}}]}",
                MediaType.APPLICATION_JSON));

    String answer =
        client.complete(
            "Be brief.", "Hi", ChatCompletionsClient.jsonSchema("answer", Map.of("type", "object")));

    assertThat(answer).isEqualTo("{\"a\":1}");
    server.verify();
  }

  @Test
  void sendsNoSystemMessageWhenThereIsNone() {
    server
        .expect(
            org.springframework.test.web.client.ExpectedCount.times(2),
            requestTo("http://llm.test/v1/chat/completions"))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("system"))))
        .andRespond(
            withSuccess(
                "{\"choices\":[{\"message\":{\"content\":\"hello\"}}]}",
                MediaType.APPLICATION_JSON));

    assertThat(client.complete(null, "Hi")).isEqualTo("hello");
    assertThat(client.complete(" ", "Hi")).isEqualTo("hello");
    server.verify();
  }

  @Test
  void aFailedCallOrAnAnswerWithoutTextThrows() {
    server.expect(requestTo("http://llm.test/v1/chat/completions")).andRespond(withServerError());

    assertThatThrownBy(() -> client.complete("s", "u"))
        .isInstanceOf(ChatCompletionsClient.ChatCompletionsException.class);
    assertThatThrownBy(() -> ChatCompletionsClient.content("{\"choices\":[]}"))
        .hasMessageContaining("no message content");
    assertThatThrownBy(() -> ChatCompletionsClient.content("not json"))
        .hasMessageContaining("isn't JSON");
    assertThatThrownBy(() -> ChatCompletionsClient.content(null))
        .isInstanceOf(ChatCompletionsClient.ChatCompletionsException.class);
  }

  @Test
  void theBuilderConstructorSetsUpWithoutCallingAnything() {
    assertThat(
            new ChatCompletionsClient(
                RestClient.builder(), "http://llm.test/v1", "m", Duration.ofSeconds(5)))
        .isNotNull();
  }
}
