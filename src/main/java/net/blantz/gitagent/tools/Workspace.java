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

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.blantz.gitagent.tools.CreateAppTool.AppType;
import org.jspecify.annotations.Nullable;

/**
 * The layout of a generated frontend (git-agent#5): one repo with npm workspaces, the app's logic
 * once in {@code packages/core} ({@code @app/core}: types, labels, formatting, the API client and
 * its modules, test samples; plain TypeScript, no React, so web and mobile can use their own React)
 * and each frontend in its own folder ({@code apps/web}, {@code apps/mobile}) importing it.
 *
 * <p>The CRUD templates are written as for a single app; {@link #split} moves their logic to the
 * core and rewrites the app's imports to {@code @app/core/…}. Each app folder stays a complete app
 * (its own {@code package.json}, config and {@code src/}), so the build, the layer checks and the
 * model-free repairs run in it as before.
 */
final class Workspace {

  /** The core package's folder, from the repo root. */
  static final String CORE_DIR = "packages/core";

  /** The core package's name, which the apps import. */
  static final String CORE_PACKAGE = "@app/core";

  private static final Pattern RELATIVE = Pattern.compile("(['\"])(\\.{1,2}/[^'\"\\n]+)\\1");
  private static final Pattern CORE_PATH =
      Pattern.compile(
          "src/(types|labels|format)(\\.test)?\\.ts|src/api/.+\\.ts|src/test/samples\\.ts");

  /**
   * Templated files split between the core and the app.
   *
   * @param core the core's files, paths relative to {@link #CORE_DIR}
   * @param app the app's files, paths relative to its folder, imports rewritten
   */
  record Split(Map<String, String> core, Map<String, String> app) {}

  private Workspace() {}

  /**
   * Whether an app of this type lives in the frontend workspace.
   *
   * @param type the app type
   * @return whether it is a frontend
   */
  static boolean isFrontend(AppType type) {
    return type != AppType.BACKEND;
  }

  /**
   * A frontend's folder in the repo.
   *
   * @param type the app type
   * @return {@code apps/web}, {@code apps/mobile}, or {@code ""} for the API (its own repo)
   */
  static String appDir(AppType type) {
    return switch (type) {
      case REACT -> "apps/web";
      case REACT_NATIVE -> "apps/mobile";
      case BACKEND -> "";
    };
  }

  /**
   * A planned path as a path in the app's folder: {@code apps/web/src/A.tsx} → {@code src/A.tsx};
   * the core's files and another app's are not this app's to write.
   *
   * @param type the app being planned
   * @param path the planned path, relative to the app's folder or to the repo root
   * @return the path in the app's folder, or {@code null} when it isn't this app's
   */
  static @Nullable String inApp(AppType type, String path) {
    if (!isFrontend(type)) {
      return path;
    }
    String own = appDir(type) + "/";
    if (path.startsWith(own)) {
      return path.substring(own.length());
    }
    return path.startsWith("packages/") || path.startsWith("apps/") ? null : path;
  }

  /**
   * Whether a templated path is the core's: types, labels, formatting, the API modules, samples.
   *
   * @param path a path as the templates write it, such as {@code src/api/tasks.ts}
   * @return whether it belongs in the core
   */
  static boolean inCore(String path) {
    return CORE_PATH.matcher(path).matches();
  }

  /**
   * Splits templated files between the core and the app.
   *
   * @param files the templates' files, written as for a single app
   * @return the split
   */
  static Split split(Map<String, String> files) {
    Map<String, String> core = new LinkedHashMap<>();
    Map<String, String> app = new LinkedHashMap<>();
    files.forEach(
        (path, text) -> {
          if (inCore(path)) {
            core.put(path, text);
          }
        });
    files.forEach(
        (path, text) -> {
          if (!inCore(path)) {
            app.put(path, coreImports(path, text, core.keySet()));
          }
        });
    return new Split(core, app);
  }

  /**
   * An app file with its relative imports of core modules ({@code '../api/tasks'}, {@code
   * vi.mock('../types')}) rewritten to {@code '@app/core/api/tasks'}.
   *
   * @param path the file's path in the app, such as {@code src/pages/TaskListPage.tsx}
   * @param text its content
   * @param core the core's files ({@code src/api/tasks.ts}, …): only imports of these move
   * @return the content, rewritten
   */
  static String coreImports(String path, String text, java.util.Set<String> core) {
    if (!path.matches(".*\\.[cm]?[jt]sx?") || !path.startsWith("src/")) {
      return text;
    }
    Path dir = Objects.requireNonNull(Path.of(path).getParent(), "a path under src/");
    Matcher m = RELATIVE.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String target = dir.resolve(m.group(2)).normalize().toString().replace('\\', '/');
      String module = target.replaceFirst("\\.[cm]?[jt]sx?$", "");
      String replacement =
          core.contains(module + ".ts")
              ? m.group(1) + CORE_PACKAGE + "/" + module.substring("src/".length()) + m.group(1)
              : m.group();
      m.appendReplacement(out, Matcher.quoteReplacement(replacement));
    }
    m.appendTail(out);
    return out.toString();
  }

  // request<T>('/api/…' — the core client's path argument, starting with the base it already adds.
  private static final Pattern DOUBLED_API =
      Pattern.compile("(\\brequest\\s*(?:<[^()]*>)?\\s*\\(\\s*)(['\"`])/api(?=[/'\"`?])");

  /**
   * A file that calls the core client with paths starting with {@code /api} gets them without it:
   * the client already puts its base ({@code /api}, or a URL ending in {@code /api} on a phone) in
   * front, so {@code request('/api/resumes')} went to {@code /api/api/resumes} (git-agent#29; run
   * 83's tailor call 404'd and its tests, which mock the client, never saw it).
   *
   * @param path the file's path in the app
   * @param text its content
   * @return the content with each such path's {@code /api} removed
   */
  static String undoubledApiPaths(String path, String text) {
    if (!path.matches(".*\\.[cm]?[jt]sx?") || !text.contains(CORE_PACKAGE + "/api/client")) {
      return text;
    }
    return DOUBLED_API.matcher(text).replaceAll("$1$2");
  }

  /**
   * What the planner and coder are told about the core: where the app's logic is, how to import it,
   * and the declarations of each of its modules (tests and samples left out).
   *
   * @param core the core's files, paths relative to {@link #CORE_DIR}
   * @return the note, or {@code ""} without a core
   */
  static String notes(Map<String, String> core) {
    return notes(core, AppType.REACT);
  }

  /**
   * What the planner and coder of one app are told about the core.
   *
   * @param core the core's files, paths relative to {@link #CORE_DIR}
   * @param type the app: its tests mock with {@code vi.mock} (web) or {@code jest.mock} (mobile)
   * @return the note, or {@code ""} without a core
   */
  static String notes(Map<String, String> core, AppType type) {
    if (core.isEmpty()) {
      return "";
    }
    String mock = type == AppType.REACT_NATIVE ? "jest.mock" : "vi.mock";
    String intro =
        "This app is one folder of an npm workspace. Its logic is the package "
            + CORE_PACKAGE
            + " ("
            + CORE_DIR
            + ", already written, with its tests): do not list or rewrite it, and write no"
            + " src/types.ts, src/labels.ts, src/format.ts or CRUD module in src/api/ of your"
            + " own. Import it by module: '@app/core/types', '@app/core/labels',"
            + " '@app/core/format', '@app/core/api/client', '@app/core/api/<plural>'. Tests"
            + " take sample rows from '@app/core/test/samples' and mock an API module with"
            + " "
            + mock
            + "('@app/core/api/<plural>'). A new API call goes in a new module in this"
            + " app's src/api/ that imports request from '@app/core/api/client'. request's path"
            + " is relative to the API base, which already ends in /api: request('/items/1'),"
            + " never request('/api/items/1'). What "
            + CORE_PACKAGE
            + " exports:\n";
    StringBuilder note = new StringBuilder(intro);
    core.forEach(
        (path, text) -> {
          if (!path.contains(".test.") && !path.startsWith("src/test/")) {
            String module =
                CORE_PACKAGE + "/" + path.substring("src/".length()).replaceFirst("\\.ts$", "");
            note.append("- ").append(module).append(": ");
            note.append(String.join("; ", FileOutlines.scriptOutline(text)));
            note.append('\n');
          }
        });
    return note.toString();
  }

  /**
   * The workspace's own files: the root {@code package.json} (npm workspaces), {@code .gitignore},
   * and the core package's {@code package.json}, {@code tsconfig.json} and Vitest config.
   *
   * @param repoName the repo's name
   * @param coverageMinimum the core's line-coverage gate, 0 for none
   * @return path from the repo root → content
   */
  static Map<String, String> rootFiles(String repoName, double coverageMinimum) {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "package.json",
        """
        {
          "name": "%s",
          "private": true,
          "workspaces": ["packages/*", "apps/*"],
          "dependencies": {
            "@types/react": "19.3.3",
            "@types/react-dom": "19.3.0",
            "react": "19.3.0",
            "react-dom": "19.3.0"
          }
        }
        """
            .formatted(repoName));
    files.put(".gitignore", "node_modules/\ndist/\ncoverage/\n.expo/\n.DS_Store\n");
    files.put(
        "README.md",
        """
        # %1$s

        An npm workspace (git-agent's create_app):

        - `packages/core` (`@app/core`): the app's logic in plain TypeScript, with no UI: types,
          labels, formatting, the API client and its modules, test samples. Its own tests:
          `npm test -w @app/core`.
        - `apps/web`: the web app (React + Vite), importing `@app/core/…`. How to run it:
          `apps/web/README.md`.
        - `apps/mobile`, when there is one: the mobile app (Expo), importing the same core.

        `npm install` here (or in an app's folder) installs every package.
        """
            .formatted(repoName));
    files.put(
        "CLAUDE.md",
        """
        # %1$s

        An npm workspace. The logic lives once, in `packages/core` (`@app/core`, plain TypeScript:
        no React, no DOM); each app in `apps/` imports it by module (`@app/core/types`,
        `@app/core/api/<plural>`) and holds only its views. Change logic in the core, with its tests,
        so every app gets it; each app's own `CLAUDE.md` has its commands and conventions.
        """
            .formatted(repoName));
    files.put(
        CORE_DIR + "/package.json",
        """
        {
          "name": "%s",
          "version": "0.1.0",
          "private": true,
          "type": "module",
          "exports": { "./*": "./src/*.ts" },
          "scripts": { "test": "vitest run", "typecheck": "tsc --noEmit -p ." }
        }
        """
            .formatted(CORE_PACKAGE));
    files.put(
        CORE_DIR + "/tsconfig.json",
        """
        {
          "compilerOptions": {
            "target": "ES2020",
            "lib": ["ES2020", "DOM", "DOM.Iterable"],
            "module": "ESNext",
            "moduleResolution": "bundler",
            "strict": true,
            "noEmit": true,
            "skipLibCheck": true,
            "isolatedModules": true,
            "esModuleInterop": true,
            "types": ["vitest/globals"]
          },
          "include": ["src"]
        }
        """);
    files.put(CORE_DIR + "/vitest.config.ts", coreVitest(coverageMinimum));
    return files;
  }

  /**
   * The command that checks the core from an app's folder, before the app's own build.
   *
   * @return the shell fragment
   */
  static String coreCheck() {
    return "npx --no-install tsc --noEmit -p ../../"
        + CORE_DIR
        + " && NO_COLOR=1 npx --no-install vitest run --passWithNoTests --root ../../"
        + CORE_DIR;
  }

  /**
   * An app's build or layer-check command as it runs in a workspace: its {@code npm install} runs
   * at the workspace root (an install inside an app folder installs only that app, which leaves the
   * root's pinned React to chance), then, for a build, the core is checked before the app.
   *
   * @param command the app's command
   * @param checkCore whether to check the core after the install
   * @return the command for the workspace
   */
  static String inWorkspace(String command, boolean checkCore) {
    java.util.List<String> steps = new java.util.ArrayList<>();
    boolean installed = false;
    for (String step : command.split(" && ")) {
      if (!installed && step.strip().startsWith("npm install")) {
        steps.add("(cd ../.. && " + step.strip() + ")");
        if (checkCore) {
          steps.add(coreCheck());
        }
        installed = true;
      } else {
        steps.add(step);
      }
    }
    if (!installed && checkCore) {
      steps.add(0, coreCheck());
    }
    return String.join(" && ", steps);
  }

  private static String coreVitest(double minimum) {
    String coverage =
        minimum > 0
            ? """

                coverage: {
                  enabled: true,
                  provider: 'v8',
                  include: ['src/**/*.ts'],
                  exclude: ['src/**/*.test.ts', 'src/test/**'],
                  thresholds: { lines: %s },
                },"""
                .formatted(
                    BigDecimal.valueOf(minimum)
                        .movePointRight(2)
                        .stripTrailingZeros()
                        .toPlainString())
            : "";
    return """
        import { defineConfig } from 'vitest/config';

        export default defineConfig({
          test: {
            environment: 'node',
            globals: true,%s
          },
        });
        """
        .formatted(coverage);
  }
}
