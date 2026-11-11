package com.lantz.gitagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Boot entry point for the git-agent service.
 *
 * <p>Component-scans {@code com.lantz.gitagent} (application code — config, git helpers, MCP tool
 * registration, and the tools themselves) and {@code com.lantz.mcp} (the {@code mcpserver}
 * library's {@code McpController} and related beans).
 */
@SpringBootApplication
@EnableScheduling
@ComponentScan({"com.lantz.gitagent", "com.lantz.mcp"})
@SuppressWarnings("PMD.UseUtilityClass")
public class GitAgentApplication {

  /** Creates the application class; Spring Boot invokes {@link #main} to bootstrap the context. */
  public GitAgentApplication() {}

  /**
   * Launches the Spring Boot application.
   *
   * @param args command-line arguments, forwarded to {@link SpringApplication#run}
   */
  public static void main(String[] args) {
    SpringApplication.run(GitAgentApplication.class, args);
  }
}
