package com.lantz.gitagent.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RunRecordsConfigTest {

  @TempDir Path tmp;

  @Test
  void buildsTheRecords() {
    assertThat(new RunRecordsConfig().runRecords(tmp.toString(), 3)).isNotNull();
  }
}
