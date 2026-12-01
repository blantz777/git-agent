package {{javaPackage}}.llm;

import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** The app's one {@link ChatCompletionsClient}, from its properties. Written by git-agent. */
@Configuration
public class LlmClientConfig {

  /**
   * The client every chat completions call goes through.
   *
   * @param builders Spring's RestClient builder, when the app has one
   * @param baseUrl the API's base URL
   * @param model the model to ask
   * @param timeout how long to wait for an answer
   * @return the client
   */
  @Bean
  public ChatCompletionsClient chatCompletionsClient(
      ObjectProvider<RestClient.Builder> builders,
      @Value("${{{prefix}}.base-url:{{baseUrl}}}") String baseUrl,
      @Value("${{{prefix}}.model:{{model}}}") String model,
      @Value("${{{prefix}}.timeout:{{timeout}}}") Duration timeout) {
    return new ChatCompletionsClient(
        builders.getIfAvailable(RestClient::builder), baseUrl, model, timeout);
  }
}
