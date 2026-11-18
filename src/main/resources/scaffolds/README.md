# create_app scaffolds

Files git-agent writes for a new app instead of the coder: known-good build and config files, so the
model writes only the app's own code. `Scaffolds` reads `<stack>/files.txt` (one path per line) and
fills these placeholders:

| Placeholder | Value |
|---|---|
| `{{repoName}}` | the repo name |
| `{{port}}` | the backend port |
| `{{javaPackage}}` | the base Java package |
| `{{springBootVersion}}`, `{{dependencyManagementVersion}}`, `{{javaVersion}}` | `git-agent.create-app.*` |
| `{{jacocoPlugin}}`, `{{coverageGate}}` | the JaCoCo plugin and gate when `git-agent.create-app.coverage-minimum` > 0, else empty |
| `{{webCoverage}}` (React `vite.config.ts`) | Vitest v8 coverage with a line threshold when `git-agent.create-app.web-coverage-minimum` > 0, else empty |
| `__package__` (in paths) | the base package as a path |

Keep versions pinned: a generated app should build the same way every time.
