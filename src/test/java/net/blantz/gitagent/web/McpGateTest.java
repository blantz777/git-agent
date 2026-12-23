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
package net.blantz.gitagent.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class McpGateTest {

  private final McpGate gate = new McpGate("");

  private static MockHttpServletRequest request(final String path, final String from) {
    final MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
    request.setRemoteAddr(from);
    return request;
  }

  /** The status the gate leaves, and whether the request went on: "200 true", "403 false". */
  private static String ask(final McpGate gate, final MockHttpServletRequest request)
      throws Exception {
    final MockHttpServletResponse response = new MockHttpServletResponse();
    final MockFilterChain chain = new MockFilterChain();
    gate.doFilter(request, response, chain);
    return response.getStatus() + " " + (chain.getRequest() != null);
  }

  @Test
  void theMachineItselfCallsTheTools() throws Exception {
    assertThat(ask(gate, request("/mcp", "127.0.0.1"))).isEqualTo("200 true");
    assertThat(ask(gate, request("/mcp/sse", "::1"))).isEqualTo("200 true");
  }

  @Test
  void anotherMachineIsRefused() throws Exception {
    final MockHttpServletResponse response = new MockHttpServletResponse();
    final MockFilterChain chain = new MockFilterChain();
    gate.doFilter(request("/mcp", "192.0.2.77"), response, chain);
    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(chain.getRequest()).isNull();
    assertThat(response.getContentType()).isEqualTo("text/plain;charset=UTF-8");
    assertThat(response.getContentAsString())
        .isEqualTo("git-agent's tools answer the machine it runs on only.");
    assertThat(ask(gate, request("/mcp/sse", "192.0.2.77"))).isEqualTo("403 false");
  }

  @Test
  void onlyTheToolsAreHeld() throws Exception {
    for (final String path :
        new String[] {"/", "/api/status", "/api/alerts", "/actuator/health", "/mcpx", "/x/mcp"}) {
      assertThat(ask(gate, request(path, "192.0.2.77"))).as(path).isEqualTo("200 true");
    }
    final MockHttpServletRequest inside = request("/agent/mcp", "192.0.2.77");
    inside.setContextPath("/agent");
    assertThat(ask(gate, inside)).isEqualTo("403 false");
  }

  @Test
  void aMachineNamedAsACallerGetsIn() throws Exception {
    final McpGate open = new McpGate(" 192.0.2.77 , ,192.0.2.78");
    assertThat(ask(open, request("/mcp", "192.0.2.77"))).isEqualTo("200 true");
    assertThat(ask(open, request("/mcp", "192.0.2.78"))).isEqualTo("200 true");
    assertThat(ask(open, request("/mcp", "192.0.2.79"))).isEqualTo("403 false");
  }
}
