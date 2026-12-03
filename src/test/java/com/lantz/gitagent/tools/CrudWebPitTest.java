package com.lantz.gitagent.tools;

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
  }
}
