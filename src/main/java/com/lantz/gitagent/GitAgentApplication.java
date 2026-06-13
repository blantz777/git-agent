package com.lantz.gitagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

@SpringBootApplication
@ComponentScan({"com.lantz.gitagent", "com.lantz.mcp"})
@SuppressWarnings("PMD.UseUtilityClass")
public class GitAgentApplication {

  public static void main(String[] args) {
    SpringApplication.run(GitAgentApplication.class, args);
  }
}
