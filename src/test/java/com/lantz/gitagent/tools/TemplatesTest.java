package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TemplatesTest {

  @Test
  void readsATemplateAndRefusesAMissingOne() {
    assertThat(Templates.text("web/client.ts")).contains("export");
    assertThatThrownBy(() -> Templates.text("web/none.ts"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("web/none.ts");
  }
}
