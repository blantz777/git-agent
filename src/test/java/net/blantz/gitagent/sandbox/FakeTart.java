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
package net.blantz.gitagent.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A fake {@code tart} command for tests: a shell script that logs each call and acts on marker
 * files in its folder ({@code failclone}, {@code failrun}, {@code noboot}, {@code faildelete},
 * {@code noversion}, {@code slow}, {@code exitcode}, {@code failfirewall}, {@code failcopy}).
 * {@code tart run} waits until {@code tart stop} is called; {@code tart exec} of the build prints a
 * path under the VM's shared folder.
 */
public final class FakeTart {

  /** The script's folder (markers and the call log). */
  public final Path dir;

  /** The script. */
  public final Path command;

  private FakeTart(Path dir, Path command) {
    this.dir = dir;
    this.command = command;
  }

  /**
   * Writes the fake into {@code dir}.
   *
   * @param dir an empty folder
   * @return the fake
   * @throws IOException if it can't be written
   */
  public static FakeTart in(Path dir) throws IOException {
    Path cmd = dir.resolve("tart");
    String d = dir.toString();
    Files.writeString(
        cmd,
        "#!/bin/sh\n"
            + "D='"
            + d
            + "'\n"
            + "echo \"$*\" >> \"$D/calls.log\"\n"
            + "case \"$1\" in\n"
            + "  --version) if [ -f \"$D/noversion\" ]; then exit 1; fi; echo 2.30.0 ;;\n"
            + "  clone) if [ -f \"$D/failclone\" ]; then echo 'no such VM' >&2; exit 1; fi ;;\n"
            + "  set) ;;\n"
            + "  run) if [ -f \"$D/failrun\" ]; then echo 'boom'; exit 1; fi\n"
            + "       while [ ! -f \"$D/stopped-$2\" ]; do sleep 0.05; done ;;\n"
            + "  stop) touch \"$D/stopped-$2\" ;;\n"
            + "  delete) if [ -f \"$D/faildelete\" ]; then echo 'busy' >&2; exit 1; fi ;;\n"
            + "  exec) if [ \"$3\" = true ]; then if [ -f \"$D/noboot\" ]; then exit 1; fi;"
            + " exit 0; fi\n"
            + "        if [ \"$3 $4 $5\" = 'sudo -n sh' ]; then\n"
            + "          case \"$7\" in *'mount --bind'*) if [ -f \"$D/failcopy\" ]; then"
            + " echo 'cp: no space' >&2; exit 1; fi; exit 0 ;; esac\n"
            + "          if [ -f \"$D/failfirewall\" ]; then"
            + " echo 'iptables: no chain' >&2; exit 1; fi; exit 0; fi\n"
            + "        if [ -f \"$D/slow\" ]; then sleep 5; fi\n"
            + "        echo '/mnt/shared/work/src/A.java:3: error: boom'\n"
            + "        echo '/mnt/shared/build-logic/x.gradle: warning' >&2\n"
            + "        if [ -f \"$D/exitcode\" ]; then exit \"$(cat \"$D/exitcode\")\"; fi ;;\n"
            + "esac\n"
            + "exit 0\n");
    if (!cmd.toFile().setExecutable(true)) {
      throw new IOException("can't make " + cmd + " executable");
    }
    return new FakeTart(dir, cmd);
  }

  /**
   * Creates a marker file.
   *
   * @param name the marker
   * @param content its content
   * @throws IOException if it can't be written
   */
  public void mark(String name, String content) throws IOException {
    Files.writeString(dir.resolve(name), content);
  }

  /**
   * The calls made so far, one line each.
   *
   * @return the calls
   * @throws IOException if the log can't be read
   */
  public List<String> calls() throws IOException {
    Path log = dir.resolve("calls.log");
    return Files.exists(log) ? Files.readAllLines(log) : List.of();
  }
}
