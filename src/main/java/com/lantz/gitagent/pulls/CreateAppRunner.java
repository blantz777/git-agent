package com.lantz.gitagent.pulls;

import com.lantz.gitagent.tools.CreateAppTool;
import org.springframework.stereotype.Component;

/** Runs an app request with {@code create_app} (git-agent#8). */
@Component
class CreateAppRunner implements AppRequests.AppCreator {

  private final CreateAppTool createApp;

  CreateAppRunner(CreateAppTool createApp) {
    this.createApp = createApp;
  }

  @Override
  public String create(AppRequests.Request request) {
    return createApp.createApp(
        request.description(), request.baseName(), request.type(), request.port());
  }
}
