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
