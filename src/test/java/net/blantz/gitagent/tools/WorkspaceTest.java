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
package net.blantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WorkspaceTest {

  @Test
  void eachFrontendHasItsAppFolder() {
    assertThat(Workspace.appDir(AppType.REACT)).isEqualTo("apps/web");
    assertThat(Workspace.appDir(AppType.REACT_NATIVE)).isEqualTo("apps/mobile");
    assertThat(Workspace.appDir(AppType.BACKEND)).isEmpty();
    assertThat(Workspace.isFrontend(AppType.REACT)).isTrue();
    assertThat(Workspace.isFrontend(AppType.BACKEND)).isFalse();
  }

  @Test
  void theTemplatedLogicGoesToTheCoreAndTheAppImportsIt() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put("src/types.ts", "export interface Task { id: number }\n");
    files.put("src/labels.ts", "import type { Task } from './types';\n");
    files.put("src/format.ts", "export function show() {}\n");
    files.put("src/format.test.ts", "import { show } from './format';\n");
    files.put("src/api/client.ts", "export function request() {}\n");
    files.put(
        "src/api/tasks.ts",
        "import { request } from './client';\nimport type { Task } from '../types';\n");
    files.put("src/api/tasks.test.ts", "import { sampleTask } from '../test/samples';\n");
    files.put("src/test/samples.ts", "import type { Task } from '../types';\n");
    files.put(
        "src/pages/TaskListPage.tsx",
        "import { listTasks } from '../api/tasks';\n"
            + "import type { Task } from \"../types\";\n"
            + "import { show } from '../format';\n"
            + "import { Icon } from '../icons';\n");
    files.put(
        "src/pages/TaskListPage.test.tsx",
        "import { sampleTask } from '../test/samples';\n"
            + "vi.mock('../api/tasks');\n"
            + "const real = await vi.importActual('../api/tasks');\n");
    files.put(
        "src/App.tsx",
        "import { TaskListPage } from './pages/TaskListPage';\nimport './index.css';\n");
    files.put("src/index.css", ".card {}\n");

    Workspace.Split split = Workspace.split(files);

    assertThat(split.core())
        .containsOnlyKeys(
            "src/types.ts",
            "src/labels.ts",
            "src/format.ts",
            "src/format.test.ts",
            "src/api/client.ts",
            "src/api/tasks.ts",
            "src/api/tasks.test.ts",
            "src/test/samples.ts");
    // Inside the core, imports stay relative.
    assertThat(split.core().get("src/api/tasks.ts")).contains("from '../types'");
    assertThat(split.app().get("src/pages/TaskListPage.tsx"))
        .contains("from '@app/core/api/tasks'")
        .contains("from \"@app/core/types\"")
        .contains("from '@app/core/format'")
        .contains("from '../icons'");
    assertThat(split.app().get("src/pages/TaskListPage.test.tsx"))
        .contains("from '@app/core/test/samples'")
        .contains("vi.mock('@app/core/api/tasks')")
        .contains("vi.importActual('@app/core/api/tasks')");
    assertThat(split.app().get("src/App.tsx"))
        .contains("from './pages/TaskListPage'")
        .contains("import './index.css'");
    assertThat(split.app()).containsKey("src/index.css");
  }

  @Test
  void aCoderFileIsRewrittenTheSameWay() {
    java.util.Set<String> core =
        java.util.Set.of("src/api/tasks.ts", "src/api/client.ts", "src/types.ts");
    assertThat(
            Workspace.coreImports(
                "src/components/TaskCard.tsx",
                "import { listTasks } from '../api/tasks';\nimport { x } from './Other';\n",
                core))
        .isEqualTo(
            "import { listTasks } from '@app/core/api/tasks';\nimport { x } from './Other';\n");
    // The coder's own API module stays in the app; its client import moves to the core.
    assertThat(
            Workspace.coreImports(
                "src/pages/ReportPage.tsx", "import { report } from '../api/reports';\n", core))
        .isEqualTo("import { report } from '../api/reports';\n");
    assertThat(
            Workspace.coreImports(
                "src/api/reports.ts", "import { request } from './client';\n", core))
        .isEqualTo("import { request } from '@app/core/api/client';\n");
    assertThat(Workspace.coreImports("README.md", "see '../types'", core))
        .isEqualTo("see '../types'");
    assertThat(Workspace.coreImports("vite.config.ts", "import x from './types';", core))
        .isEqualTo("import x from './types';");
    assertThat(Workspace.inCore("src/api/tasks.ts")).isTrue();
    assertThat(Workspace.inCore("src/pages/A.tsx")).isFalse();
  }

  @Test
  void theRootAndCoreScaffold() {
    Map<String, String> root = Workspace.rootFiles("tasks-app", 0.9);

    assertThat(root.get("package.json"))
        .contains("\"name\": \"tasks-app\"")
        .contains("\"workspaces\": [\"packages/*\", \"apps/*\"]")
        .contains("\"private\": true")
        // The web app's React stays at the root whatever is installed first.
        .contains("\"react\": \"19.3.0\"")
        .contains("\"@types/react\": \"19.3.3\"");
    assertThat(root.get(".gitignore")).contains("node_modules/").contains("dist/");
    assertThat(root.get("README.md")).startsWith("# tasks-app").contains("packages/core");
    assertThat(root.get("CLAUDE.md")).contains("@app/core/api/<plural>");
    assertThat(root.get("packages/core/package.json"))
        .contains("\"name\": \"@app/core\"")
        .contains("\"./*\": \"./src/*.ts\"");
    assertThat(root.get("packages/core/tsconfig.json"))
        .contains("\"moduleResolution\": \"bundler\"");
    assertThat(root.get("packages/core/vitest.config.ts"))
        .contains("environment: 'node'")
        .contains("thresholds: { lines: 90 }");
    assertThat(Workspace.rootFiles("t", 0).get("packages/core/vitest.config.ts"))
        .doesNotContain("thresholds");
  }

  @Test
  void theCoderIsToldWhatTheCoreExports() {
    Map<String, String> core = new LinkedHashMap<>();
    core.put("src/types.ts", "export interface Task {\n  id: number;\n}\n");
    core.put("src/api/tasks.ts", "export async function listTasks(): Promise<Task[]> {}\n");
    core.put("src/api/tasks.test.ts", "it('x', () => {});\n");
    core.put("src/test/samples.ts", "export const sampleTask = {};\n");

    String notes = Workspace.notes(core);

    assertThat(notes)
        .contains("'@app/core/types'")
        .contains("vi.mock('@app/core/api/<plural>')")
        .contains("- @app/core/types: ")
        .contains("Task")
        .contains("- @app/core/api/tasks: ")
        .contains("listTasks")
        .doesNotContain("tasks.test")
        .doesNotContain("- @app/core/test/samples");
    assertThat(Workspace.notes(Map.of())).isEmpty();
  }

  @Test
  void aPlannedPathInTheAppsFolder() {
    assertThat(Workspace.inApp(AppType.REACT, "apps/web/src/A.tsx")).isEqualTo("src/A.tsx");
    assertThat(Workspace.inApp(AppType.REACT, "src/A.tsx")).isEqualTo("src/A.tsx");
    assertThat(Workspace.inApp(AppType.REACT, "packages/core/src/types.ts")).isNull();
    assertThat(Workspace.inApp(AppType.REACT, "apps/mobile/app/index.tsx")).isNull();
    assertThat(Workspace.inApp(AppType.BACKEND, "apps/x.java")).isEqualTo("apps/x.java");
  }

  @Test
  void theCoreIsCheckedBeforeTheApp() {
    assertThat(Workspace.coreCheck())
        .contains("tsc --noEmit -p ../../packages/core")
        .contains("vitest run --passWithNoTests --root ../../packages/core");
    assertThat(Workspace.inWorkspace("npm install -q && npx tsc && npx vite build", true))
        .isEqualTo(
            "(cd ../.. && npm install -q) && "
                + Workspace.coreCheck()
                + " && npx tsc && npx vite build");
    assertThat(Workspace.inWorkspace("export PATH=x && npm install -q && npx tsc", false))
        .isEqualTo("export PATH=x && (cd ../.. && npm install -q) && npx tsc");
    assertThat(Workspace.inWorkspace("npx tsc", true))
        .isEqualTo(Workspace.coreCheck() + " && npx tsc");
    assertThat(Workspace.inWorkspace("npx tsc", false)).isEqualTo("npx tsc");
  }

  @Test
  @DisplayName("git-agent#29: paths given to the core client lose a doubled /api")
  void undoubledApiPaths() {
    String api =
        "import { request } from '@app/core/api/client';\n"
            + "export const a = () => request<Resume>('/api/resumes/tailor', { method: 'POST' });\n"
            + "export const b = (id: number) => request<Page<Resume>>(`/api/resumes/${id}`);\n"
            + "export const c = () => request(\"/api\");\n"
            + "export const d = () => request('/apiary');\n"
            + "export const e = () => fetch('/api/raw');\n";
    assertThat(Workspace.undoubledApiPaths("src/api/tailorApi.ts", api))
        .contains("request<Resume>('/resumes/tailor'")
        .contains("request<Page<Resume>>(`/resumes/${id}`)")
        .contains("request(\"\")")
        .contains("request('/apiary')")
        .contains("fetch('/api/raw')");
    // Not a script, or not the core client: left alone.
    assertThat(Workspace.undoubledApiPaths("README.md", api)).isEqualTo(api);
    String own = "import { request } from './myClient';\nrequest('/api/x');\n";
    assertThat(Workspace.undoubledApiPaths("src/api/x.ts", own)).isEqualTo(own);
  }

  @Test
  @DisplayName("git-agent#29: the core notes say request's path is relative to the base")
  void notesSayRelativePaths() {
    assertThat(Workspace.notes(Map.of("src/types.ts", "export interface A { id: number }")))
        .contains("never request('/api/items/1')");
  }

  @Test
  void onlyScriptsUnderSrcHaveTheirCoreImportsMoved() {
    java.util.Set<String> core = java.util.Set.of("src/types.ts", "lib/types.ts");
    String text = "import x from '../types';\n";
    assertThat(Workspace.coreImports("src/pages/A.tsx", text, core))
        .isEqualTo("import x from '@app/core/types';\n");
    assertThat(Workspace.coreImports("src/pages/README.md", text, core)).isEqualTo(text);
    assertThat(Workspace.coreImports("lib/pages/A.tsx", text, core)).isEqualTo(text);
  }

  @Test
  void onlyTheFirstNpmInstallMovesToTheRoot() {
    assertThat(Workspace.inWorkspace("npm install -q && npm install --no-save x && npx tsc", true))
        .isEqualTo(
            "(cd ../.. && npm install -q) && "
                + Workspace.coreCheck()
                + " && npm install --no-save x && npx tsc");
  }
}
