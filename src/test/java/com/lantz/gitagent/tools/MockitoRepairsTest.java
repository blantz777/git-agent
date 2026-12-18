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
package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MockitoRepairsTest {

  private static final String SERVICE_TEST = "src/test/java/p/FooServiceTest.java";

  @Test
  void unstubbedLookupLines() {
    Map<String, String> files = new LinkedHashMap<>();
    files.put(
        "src/main/java/p/FooServiceImpl.java",
        "class FooServiceImpl {\n" // 1
            + "  Foo get(Long id) {\n" // 2
            + "    return repo.findById(id)\n" // 3
            + "        .orElseThrow(() -> nf());\n" // 4
            + "  }\n" // 5
            + "  Foo held(Long id) {\n" // 6
            + "    Optional<Role> roleOpt = roles.findById(owner.getRole().getId());\n" // 7
            + "    Role role = roleOpt.orElseThrow(() -> nf());\n" // 8
            + "    return x;\n" // 9
            + "  }\n" // 10
            + "  Foo none() { return other.orElseThrow(() -> nf()); }\n" // 11
            + "}\n");
    files.put(SERVICE_TEST, "class FooServiceTest {\n  @Mock Repo repo;\n  @Mock Roles roles;\n}");
    files.put("src/test/java/p/NoMocksTest.java", "class NoMocksTest { Repo repo; }");
    files.put("src/test/java/p/FooServiceImpl.java", "test copy");
    String fail =
        "FAILED %s FooServiceTest.%s(): org.springframework.web.server.ResponseStatusException:"
            + " 404 NOT_FOUND \"x\" (at p.FooServiceImpl.lambda$get$0(%s:%d))\n";
    String out =
        String.format(fail, SERVICE_TEST, "gets", "FooServiceImpl.java", 4)
            + String.format(fail, SERVICE_TEST, "getsAgain", "FooServiceImpl.java", 4)
            + String.format(fail, SERVICE_TEST, "gets", "FooServiceImpl.java", 4)
            + String.format(fail, SERVICE_TEST, "held", "FooServiceImpl.java", 8)
            + String.format(fail, SERVICE_TEST, "none", "FooServiceImpl.java", 11)
            + String.format(fail, SERVICE_TEST, "past", "FooServiceImpl.java", 99)
            + String.format(fail, SERVICE_TEST, "unknownMain", "Gone.java", 4)
            + String.format(fail, "src/test/java/p/Gone.java", "t", "FooServiceImpl.java", 4)
            + String.format(
                fail, "src/test/java/p/NoMocksTest.java", "t", "FooServiceImpl.java", 4);
    String lines = MockitoRepairs.unstubbedLookupLines(out, files);
    assertThat(lines)
        .startsWith("\n960. " + SERVICE_TEST + " — these tests get a 404")
        .contains(
            "gets (repo.findById(id), FooServiceImpl.java:4); getsAgain (repo.findById(id),"
                + " FooServiceImpl.java:4); held (roles.findById(owner.getRole().getId()),"
                + " FooServiceImpl.java:8). Stub exactly that call")
        .doesNotContain("none (")
        .doesNotContain("961.");
    assertThat(MockitoRepairs.unstubbedLookupLines(null, files)).isEmpty();
  }
}
