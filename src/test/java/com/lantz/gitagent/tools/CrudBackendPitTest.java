package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** {@link CrudBackend.Imports}: which classes take a taken simple name, and the import block. */
class CrudBackendPitTest {

  @Test
  void onlyTheAppsOwnClassesTakeATakenName() {
    for (String layer : new String[] {"model", "dto", "repository", "service", "controller"}) {
      CrudBackend.Imports im = new CrudBackend.Imports(Set.of("Column"));
      assertThat(im.use("com.ex." + layer + ".Column")).as(layer).isEqualTo("Column");
    }
    CrudBackend.Imports im = new CrudBackend.Imports(Set.of("Column"));
    assertThat(im.use("jakarta.persistence.Column")).isEqualTo("jakarta.persistence.Column");
  }

  @Test
  void staticImportsAloneHaveNoBlankLineAfterThem() {
    CrudBackend.Imports im = new CrudBackend.Imports(Set.of());
    im.statik("org.junit.Assert.assertTrue");
    im.use("com.ex.service.Same");
    assertThat(im.block("com.ex.service"))
        .isEqualTo("import static org.junit.Assert.assertTrue;\n");
  }
}
