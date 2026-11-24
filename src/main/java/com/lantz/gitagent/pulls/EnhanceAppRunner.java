package com.lantz.gitagent.pulls;

import com.lantz.gitagent.tools.EnhanceAppTool;
import java.io.File;
import java.util.List;
import org.springframework.stereotype.Component;

/** Runs an app issue or a revision of an app's pull request with {@code enhance_app}. */
@Component
class EnhanceAppRunner implements AppIssues.AppEnhancer {

  private final EnhanceAppTool enhanceApp;

  EnhanceAppRunner(EnhanceAppTool enhanceApp) {
    this.enhanceApp = enhanceApp;
  }

  @Override
  public String enhance(String name, List<File> repos, String change) {
    return enhanceApp.enhanceRepos(name, repos, change);
  }
}
