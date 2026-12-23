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

import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link CrudWeb} for entities without own fields, without labels, referring to themselves. */
class CrudWebPitTest {

  private static final String LEAGUES =
      """
      ```json
      {"entities": [
        {"name": "League", "fields": [{"name": "name", "type": "string", "required": true}]},
        {"name": "Season", "fields": [
          {"name": "league", "type": "ref", "ref": "League", "required": true}]},
        {"name": "Game", "fields": [
          {"name": "title", "type": "string"},
          {"name": "season", "type": "ref", "ref": "Season"}]},
        {"name": "Venue", "fields": [
          {"name": "name", "type": "string", "required": true},
          {"name": "kind", "type": "enum", "values": ["INDOOR", "OUTDOOR"]}]},
        {"name": "Player", "fields": [
          {"name": "name", "type": "string", "required": true},
          {"name": "mentor", "type": "ref", "ref": "Player"},
          {"name": "league", "type": "ref", "ref": "League"}]}
      ]}
      ```
      """;

  private final Map<String, String> files = CrudWeb.files(DomainModel.parse(LEAGUES), "  ");

  private static int count(String text, String part) {
    return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
  }

  @Test
  void aBlankTitleGetsTheDefaultMark() {
    assertThat(files.get("src/App.tsx")).contains("<span className=\"brand-mark\">A</span>");
  }

  @Test
  void anEntityWithOnlyReferencesShowsNoDetails() {
    String detail = files.get("src/pages/SeasonDetailPage.tsx");
    assertThat(detail)
        .contains("import { message } from '../format';\n")
        .doesNotContain("details card");
  }

  @Test
  void aSelfReferenceIsImportedOnce() {
    String form = files.get("src/pages/PlayerFormPage.tsx");
    assertThat(count(form, "from '../api/players'")).isEqualTo(1);
    assertThat(form).contains("import { listLeagues } from '../api/leagues';\n");
  }

  @Test
  void aDashboardWithoutDatesNeedsNoShow() {
    assertThat(files.get("src/pages/DashboardPage.tsx"))
        .contains("import { message } from '../format';\n");
  }

  @Test
  void listHelpersFollowTheColumns() {
    assertThat(files.get("src/pages/SeasonListPage.tsx"))
        .contains("import { matches, message, nameOf } from '../format';\n");
    assertThat(files.get("src/pages/LeagueListPage.tsx"))
        .contains("import { matches, message } from '../format';\n");
    assertThat(files.get("src/pages/VenueListPage.tsx"))
        .contains("import { matches, message, words } from '../format';\n");
  }

  @Test
  void onlyRowsWithoutALabelColumnGetANumberColumn() {
    assertThat(files.get("src/pages/SeasonListPage.tsx")).contains("<th>#</th>");
    assertThat(files.get("src/pages/LeagueListPage.tsx")).doesNotContain("<th>#</th>");
    assertThat(files.get("src/pages/GameListPage.tsx")).doesNotContain("<th>#</th>");
  }

  @Test
  void onlyLongTextLabelsAreCut() {
    assertThat(files.get("src/labels.ts"))
        .doesNotContain("function cut(")
        .contains("return `#${row.id}`;")
        .contains("return row.title ?? `#${row.id}`;");
  }

  @Test
  void aDateNamesARowWithoutTextAndIsNotCut() {
    Map<String, String> matches =
        CrudWeb.files(
            DomainModel.parse(
                """
                ```json
                {"entities": [{"name": "Match", "fields": [{"name": "played", "type": "date"}]}]}
                ```
                """),
            "Matches");
    assertThat(matches.get("src/labels.ts")).doesNotContain("function cut(");
    assertThat(matches.get("src/pages/MatchListPage.tsx")).doesNotContain("<th>#</th>");
    // The date is a column of its own, so it is not added a second time as the row's name.
    assertThat(count(matches.get("src/pages/MatchListPage.tsx"), "<th>Played</th>")).isEqualTo(1);
  }
}
