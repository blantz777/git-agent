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
package net.blantz.gitagent.pulls;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.function.Predicate;
import net.blantz.gitagent.config.GitAgentProperties;
import org.junit.jupiter.api.Test;

class AllowedTest {

  private static Predicate<String> users(String forkOwner, String... allowed) {
    GitAgentProperties props = new GitAgentProperties();
    props.getForgejo().setForkOwner(forkOwner);
    props.getPulls().setAllowedUsers(List.of(allowed));
    return Allowed.users(props);
  }

  @Test
  void theListedUsersAndTheForkOwnerAreAllowedWithoutCase() {
    Predicate<String> allowed = users("Git-Agent", " Alice ", "bob");

    assertThat(allowed.test("alice")).isTrue();
    assertThat(allowed.test("BOB")).isTrue();
    assertThat(allowed.test("git-agent")).isTrue();
    assertThat(allowed.test("carol")).isFalse();
  }

  @Test
  void aNullUserIsNotAllowed() {
    assertThat(users("git-agent", "alice").test(null)).isFalse();
  }

  @Test
  void aBlankEntryInTheListAllowsNobody() {
    Predicate<String> allowed = users("git-agent", "  ", "", "alice");

    assertThat(allowed.test("")).isFalse();
    assertThat(allowed.test("alice")).isTrue();
  }

  @Test
  void theRefusalNamesTheUser() {
    assertThat(Allowed.refusal("carol"))
        .isEqualTo(
            "git-agent ignored this: it takes requests only from the users in"
                + " `git-agent.pulls.allowed-users`, and `carol` isn't one of them.");
  }

  @Test
  void theRefusalCallsANullOrBlankUserUnknown() {
    assertThat(Allowed.refusal(null)).contains("`unknown`");
    assertThat(Allowed.refusal("  ")).contains("`unknown`");
  }
}
