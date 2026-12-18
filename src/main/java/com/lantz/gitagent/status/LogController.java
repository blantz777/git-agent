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
package com.lantz.gitagent.status;

import com.lantz.gitagent.config.GitAgentProperties;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/status/log?lines=N}: the end of git-agent's own log ({@code git-agent.log-file})
 * as plain text, for the status page's log viewer.
 */
@RestController
public class LogController {

  /** Lines returned when none are asked for. */
  static final int DEFAULT_LINES = 500;

  /** Most lines one request returns. */
  static final int MAX_LINES = 5000;

  /** Bytes read from the end of the file, at most. */
  static final int MAX_BYTES = 4 * 1024 * 1024;

  private final GitAgentProperties props;

  /**
   * Creates the controller.
   *
   * @param props {@code git-agent.*} settings, for the log file's path
   */
  public LogController(GitAgentProperties props) {
    this.props = props;
  }

  /**
   * Returns the last lines of the log.
   *
   * @param lines how many lines (1 to {@link #MAX_LINES})
   * @return the lines, or 404 with a note if the file can't be read
   */
  @GetMapping(value = "/api/status/log", produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> log(@RequestParam(defaultValue = "" + DEFAULT_LINES) int lines) {
    Path file = Path.of(props.getLogFile()).toAbsolutePath();
    try {
      return ResponseEntity.ok(tail(file, Math.clamp(lines, 1, MAX_LINES)));
    } catch (IOException e) {
      return ResponseEntity.status(404).body("Can't read " + file + ": " + e.getMessage());
    }
  }

  /**
   * Returns the last {@code lines} lines of a file, reading at most {@link #MAX_BYTES} from its
   * end.
   *
   * @param file the file
   * @param lines how many lines
   * @return the lines joined with {@code \n}
   * @throws IOException if the file can't be read
   */
  static String tail(Path file, int lines) throws IOException {
    long size = Files.size(file);
    int len = (int) Math.min(size, MAX_BYTES);
    byte[] buf = new byte[len];
    try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
      raf.seek(size - len);
      raf.readFully(buf);
    }
    List<String> all = new String(buf, StandardCharsets.UTF_8).lines().toList();
    if (len < size && !all.isEmpty()) {
      all = all.subList(1, all.size()); // the first line is cut
    }
    return String.join("\n", all.subList(Math.max(0, all.size() - lines), all.size()));
  }
}
