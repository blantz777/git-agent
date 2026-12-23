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

import java.io.File;
import java.util.List;
import net.blantz.gitagent.tools.EnhanceAppTool;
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
