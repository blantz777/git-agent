package com.lantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import com.lantz.gitagent.config.GitAgentProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;

class LogControllerTest {

  @TempDir Path tmp;

  private LogController controller(Path file) {
    GitAgentProperties props = new GitAgentProperties();
    props.setLogFile(file.toString());
    return new LogController(props);
  }

  @Test
  void lastLines_clamped() throws Exception {
    Path log = Files.writeString(tmp.resolve("a.log"), "one\ntwo\nthree\n");
    assertThat(controller(log).log(2).getBody()).isEqualTo("two\nthree");
    assertThat(controller(log).log(0).getBody()).isEqualTo("three");
    assertThat(controller(log).log(99_999).getBody()).isEqualTo("one\ntwo\nthree");
  }

  @Test
  void bigFile_firstPartialLineDropped() throws Exception {
    String line = "x".repeat(99) + "\n";
    Path log = tmp.resolve("big.log");
    Files.writeString(log, "partial-start\n" + line.repeat(LogController.MAX_BYTES / 100 + 10));
    String body = LogController.tail(log, LogController.MAX_LINES);
    assertThat(body.lines()).hasSize(LogController.MAX_LINES).allMatch(l -> l.length() == 99);
    String all = LogController.tail(log, Integer.MAX_VALUE);
    assertThat(all).doesNotContain("partial-start");
    assertThat(all.lines().findFirst().orElseThrow()).hasSize(99);
  }

  @Test
  void emptyFile() throws Exception {
    Path log = Files.writeString(tmp.resolve("empty.log"), "");
    assertThat(controller(log).log(10).getBody()).isEmpty();
  }

  @Test
  void missingFile_404() {
    ResponseEntity<String> r = controller(tmp.resolve("none.log")).log(10);
    assertThat(r.getStatusCode().value()).isEqualTo(404);
    assertThat(r.getBody()).startsWith("Can't read ");
    assertThat(new GitAgentProperties().getLogFile()).isEqualTo("logs/git-agent.log");
  }
}
