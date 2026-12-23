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
package net.blantz.gitagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Boot entry point for the git-agent service.
 *
 * <p>Component-scans {@code net.blantz.gitagent} (application code — config, git helpers, MCP tool
 * registration, and the tools themselves) and {@code net.blantz.mcp} (the {@code mcpserver}
 * library's {@code McpController} and related beans).
 */
@SpringBootApplication
@EnableScheduling
@ComponentScan({"net.blantz.gitagent", "net.blantz.mcp"})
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
