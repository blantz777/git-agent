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

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import net.blantz.appcommons.HomeNetwork;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Lets only this machine call the tools ({@code /mcp}).
 *
 * <p>The tools write to repositories, open and merge pull requests and start long jobs, and what a
 * job does passes as git-agent's own work. Their caller is the router, which runs on the same
 * machine; a request from anywhere else on the home network gets 403 (cluster-build#44). Other
 * machines that are to call the tools directly are named in {@code git-agent.mcp.callers}.
 *
 * <p>The status pages, {@code /actuator} and the alert webhook (which has a token of its own) are
 * not held here.
 */
@Component
public class McpGate extends OncePerRequestFilter {

  private final Set<String> callers;

  /**
   * Creates the gate.
   *
   * @param callers {@code git-agent.mcp.callers}: addresses of other machines that may call the
   *     tools, with commas between; empty for none
   */
  public McpGate(@Value("${git-agent.mcp.callers:}") final String callers) {
    super();
    this.callers =
        Arrays.stream(callers.split(","))
            .map(String::strip) // an empty entry matches no sender: an address is never empty
            .collect(Collectors.toUnmodifiableSet());
  }

  @Override
  protected boolean shouldNotFilter(final HttpServletRequest request) {
    final String path = request.getRequestURI().substring(request.getContextPath().length());
    return !"/mcp".equals(path) && !path.startsWith("/mcp/");
  }

  @Override
  protected void doFilterInternal(
      final HttpServletRequest request, final HttpServletResponse response, final FilterChain chain)
      throws ServletException, IOException {
    final String from = request.getRemoteAddr();
    if (HomeNetwork.local(from) || callers.contains(from)) {
      chain.doFilter(request, response);
      return;
    }
    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
    response.setContentType("text/plain;charset=UTF-8");
    response.getWriter().write("git-agent's tools answer the machine it runs on only.");
  }
}
