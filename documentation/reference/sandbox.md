# Sandbox, protected paths and the npm allowlist

Reference for git-agent, moved out of `CLAUDE.md` (Ai-router#46). A section named in quotes
that isn't in this file is found through the table "Reference by topic" in `CLAUDE.md`.

## Sandbox (git-agent#12)

Every build git-agent runs is model-written code: a generated `build.gradle`, a test, a Vite
config, an npm package. Without the sandbox it runs as `sh -c` on defiant as the service's user,
with its environment, home folder (`~/.gradle/gradle.properties`, `~/.ssh`, the Forgejo token in
`~/ai-env/git-agent/forgejo-token`) and the whole LAN; only the timeout limits it. Three guards:

**1. Builds in a throwaway VM** (`sandbox/TartSandbox`, behind `BuildVerifier.run`, which every
build check and every create_app/enhance_app build goes through, the layer checks and the
classpath probe included). With `git-agent.sandbox.enabled=true` each build:

1. `tart clone git-agent-sandbox git-agent-<random>` (APFS clone, copy-on-write), `tart set` CPUs
   and memory;
2. `tart run … --no-graphics --net-softnet --dir=work:<root>` with only the build's folder shared
   (read-write) as `/mnt/shared/work`, plus each sibling build its settings file includes
   (`../build-logic`) read-only under its own name so `../build-logic` still resolves. `<root>` is
   the clone (or, for a create_app workspace app, the workspace root the build `cd`s up to); a
   home folder or anything above one is never shared;
3. waits for `tart exec <vm> true` (the guest agent), then `tart exec <vm> sudo -n -H -u build sh
   -c '<profile>; cd /mnt/shared/work/<dir>; export <env>; <command>'`. The host's `PATH` is not
   passed; the guest's profile sets the JDK, Node and the caches;
4. `tart stop` and `tart delete` in a `finally`, whatever happened.

Paths under `/mnt/shared/…` in the output are mapped back to the host's, so the repairs read the
same paths as before. The classpath probe for `ImportFixer` writes its init script into the app's
`build/git-agent-classpath/` and copies the jars there (the VM's Gradle cache is gone after the
run). It fails closed: a clone or boot that fails is a failed build; with the sandbox on but Tart
not runnable, every build fails ("Sandbox: Tart … can't be run"). With it off (the default until
you switch it on) builds run on the host as before and git-agent logs a warning once.

**What the VM has:** Ubuntu (arm64) from `ghcr.io/cirruslabs/ubuntu`, JDK 27 and 21 (Corretto,
`/opt/jdk-27`, `/opt/jdk-21`, registered as Gradle toolchains; Gradle runs on 27), Node 22
(`/opt/node`), git, and the user `build` with the host user's uid (virtiofs shows the shared folder
with the host owner, so only that uid can write it). Its `~/.gradle/gradle.properties` holds only
the toolchain paths. Each run starts from the image's caches (`--warm` fills them once) and its
downloads are thrown away with the clone.

**What is enforced:**
- *Secrets:* the VM has no host home folder, no SSH key, no Forgejo token, no
  `~/.gradle/gradle.properties`; it sees only the shared folders. A per-run clone has no
  credentials in it (git-agent pushes over SSH from the host, outside the VM).
- *Network:* Softnet blocks the private IPv4 ranges (10/8, 172.16/12, 192.168/16: the NAS and
  every cluster node) but always lets the VM reach its gateway, which is the host: the first
  `sandbox-check.sh` (2026-11-22) reached git-agent's `/actuator/health` there, and an explicit
  `--net-softnet-block` doesn't stop it (the gateway's subnet changes every boot). So the image
  also has a firewall (`provision.sh`, `git-agent-sandbox-firewall.service`, iptables owner
  match): every connection the `build` user opens to 10/8, 172.16/12, 192.168/16, 169.254/16,
  100.64/10, fc00::/7 or fe80::/10 is rejected, the gateway included; DNS goes through
  systemd-resolved, another user. `build` has no sudo (provision.sh checks). `allow-cidrs` opens
  its IPv4 ranges in both: Softnet's flag and, as root after boot, the guest firewall (a failure
  to open them fails the build). Everything else is let out: Maven Central, the Gradle plugin portal and npm work, but so does any other internet
  host. An exact registry allowlist is **not** enforced (Softnet filters by address range, not by
  name; a proxy would be the next step). `allow-cidrs` opens private ranges on purpose.
- *Process:* the build runs as an unprivileged guest user in a VM that is deleted afterwards;
  nothing it writes outside the shared folder survives. Inside the shared folder it can write
  anything, which is why the next guard checks what a revision commits.
- *The ai repos' builds* (since 2026-11-22): their `net.blantz:*` snapshots come from the Forgejo
  Maven registry on the NAS. `allow-cidrs=10.0.0.254/32:3000` opens only Forgejo's HTTP port on the
  NAS (the guest firewall takes the `:port`; Softnet the address), and
  `gradle-properties-dir=~/ai-env/git-agent/sandbox-gradle` holds a `gradle.properties` with a
  **read:package** token (`forgejoMavenUser`, `forgejoMavenToken`; the build can read it, so the
  token allows nothing else). Without the file the folder isn't shared and those builds fail to
  resolve. Sibling builds (`../build-logic`) are shared read-only, but Gradle must write in an
  included build and stops silently when it can't, so as root the guest copies each one to its
  own disk and bind-mounts the copy over the shared path (`readOnlyCopiesCommand`); the host's
  folder is never written. Checked: mcpsample built and passed its 39 tests in a VM (51 s).

**Setup (once, on defiant, as the user git-agent runs as):**
1. Install Tart. It moved from `cirruslabs/cli` to `openai/tools`, and Homebrew 7 needs a tap's
   formulas trusted first: `brew trust --formula openai/tools/softnet`, `brew trust --formula
   openai/tools/tart`, then `brew install openai/tools/tart` (Softnet comes with it; Tart 2.42.0
   installed 2026-11-22). Homebrew refuses to build while `/Library/Developer/CommandLineTools`
   is an old copy ("CLT: unknown" in `brew config`): replace it with the macOS 27 tools. Softnet needs root: let Tart run it
   with `sudo chown root "$(brew --prefix)/bin/softnet" && sudo chmod u+s
   "$(brew --prefix)/bin/softnet"` (Tart's docs; otherwise Tart asks `sudo softnet`). On the
   Cellar file, not the symlink, and again after every `brew upgrade softnet`.
2. `deploy/sandbox/build-base-image.sh [--warm <a generated app>]…` builds the VM
   `git-agent-sandbox` in `~/.tart` from `ghcr.io/cirruslabs/ubuntu:latest` with
   `deploy/sandbox/provision.sh` (runs inside the guest). Rebuild it when the toolchains change.
   `--warm` builds a project once inside so its Gradle and npm dependencies are in the image
   (2026-11-22: warmed with `CrudSampleTest`'s clinic-api on Boot 4.2.0 and run58's vet-clinic
   web app). It runs `sync` in the guest before stopping it; without that the warmed Gradle cache
   lost files and the first sandboxed build failed on a missing `descriptor.bin`.
3. `deploy/sandbox/sandbox-check.sh <dir> '<command>'` runs one build the way git-agent does and
   then checks the network and secrets from inside (expect Maven/Gradle/npm reached; the NAS,
   defiant and the VM's gateway blocked, ports 8080, 8082, 11434 and 22 on the gateway too; no
   host files). It prints clone, boot and build times. 2026-11-22: clone 0.1 s, boot 6 s, a
   generated Boot 4 API's `./gradlew build` 22 s.
4. `git-agent.sandbox.enabled=true` (on since 2026-11-22). At every start `SandboxSelfCheck`
   boots one VM from the running service (a launchd daemon) and runs `java -version` and
   `node --version` there; the result is `sandbox` in `/api/status` and a log line ("Sandbox
   self-check passed" or "FAILED"). A failed check means every build will fail (the sandbox fails
   closed): fix Tart or the image, or set it back to false.

**2. Protected paths** (`tools/ProtectedPaths`, `git-agent.protected-paths.*`). In an existing
repo the planners may not change `build.gradle(.kts)`, `settings.gradle(.kts)`, `gradlew(.bat)`,
`gradle/wrapper/**` or `.forgejo/workflows/**` (at any depth): they run code in the build and in
CI. A PR revision (`PullReviser`) whose planner lists one changes nothing and answers with the
reason, and the PR gets `needs-you`; after its build check a revision also refuses to commit a
protected file the build changed. `fix_issue` and `generate_with_plan` on a protected path throw,
so a queued issue goes back with `needs-you` and the reason. `allow-changes=true` turns the guard
off; `patterns` replaces the list. create_app and enhance_app work on git-agent's own new repos
and are exempt; Spock's Apply (`git_apply_files`) writes what you reviewed and is exempt too.

**3. npm packages from an allowlist** (`git-agent.create-app.npm-allowlist`, `name@version`,
comma-separated). The model-free repairs add a package tsc or Node can't find, the real name of a
misspelt one, or a version for one npm can't match only when it is on the list, at the pinned
version; any other is left out and the report says "did not add … not on
git-agent.create-app.npm-allowlist". Seeded with what the repairs added before: react-router (react-router-dom until git-agent#26),
axios, @tanstack/react-query, date-fns, react-icons, lucide-react, clsx, uuid,
@vitejs/plugin-react, the Testing Library packages, @types/node and @vitest/ui/coverage-v8, at
the scaffold's versions. A coder that writes `package.json` itself (a repair round may) is not
filtered; npm still runs with `--ignore-scripts`, and in the sandbox whatever it installs runs in
the VM.
