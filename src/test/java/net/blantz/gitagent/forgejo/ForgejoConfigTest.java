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
package net.blantz.gitagent.forgejo;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ForgejoConfigTest {

  @TempDir Path tmp;

  private HttpServer server;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final GitAgentProperties props = new GitAgentProperties();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.add(
              exchange.getRequestURI().getPath()
                  + " "
                  + exchange.getRequestHeaders().getFirst("Authorization"));
          byte[] out = "[]".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, out.length);
          exchange.getResponseBody().write(out);
          exchange.close();
        });
    server.start();
    Path token = Files.writeString(tmp.resolve("token"), "sekret\n");
    props.getForgejo().setUrl("http://127.0.0.1:" + server.getAddress().getPort());
    props.getForgejo().setTokenFile(token.toString());
    props.getForgejo().setOrg("ai");
    props.getApps().setOrg("apps");
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  void theClientIsOfTheOrgAndReadsTheTokenFile() {
    ForgejoClient client = new ForgejoConfig().forgejoClient(props);

    assertThat(client.configured()).isTrue();
    assertThat(client.orgRepos()).isEmpty();
    assertThat(requests).containsExactly("/api/v1/orgs/ai/repos token sekret");
  }

  @Test
  void theAppsClientIsOfTheAppsOrgWithTheSameToken() {
    ForgejoClient client = new ForgejoConfig().appsForgejoClient(props);

    assertThat(client.configured()).isTrue();
    assertThat(client.orgRepos()).isEmpty();
    assertThat(requests).containsExactly("/api/v1/orgs/apps/repos token sekret");
  }
}
