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
package net.blantz.gitagent.pulls;

import net.blantz.gitagent.tools.CreateAppTool;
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
