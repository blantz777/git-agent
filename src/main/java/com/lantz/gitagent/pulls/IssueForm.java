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
package com.lantz.gitagent.pulls;

import com.lantz.gitagent.forgejo.ForgejoClient.Issue;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The job an issue asks git-agent to do, written as {@code ### Tool}, {@code ### Ref} and {@code
 * ### Description} sections: the form a write-back tool call files, and what Forgejo's issue forms
 * write (the form is {@code .forgejo/issue_template/git-agent.yaml} in each repo, git-agent#7). A
 * hand-written issue needs at least the tool and the ref; its title and text describe the work when
 * there is no Description section.
 */
final class IssueForm {

  /** The tools an issue can ask for: the write-back tools that end in a proposal branch. */
  static final List<String> TOOLS =
      List.of("fix_issue", "document_file", "add_unit_tests", "generate_with_plan");

  /**
   * One job.
   *
   * @param tool the tool, one of {@link #TOOLS}
   * @param ref {@code repo:branch[:path]}
   * @param description what to do, or {@code ""}
   */
  record Job(String tool, String ref, String description) {}

  /** What Forgejo's issue form writes for a field left empty. */
  static final String NO_RESPONSE = "_No response_";

  private static final Pattern HEADING = Pattern.compile("(?m)^###\\s+(.+?)\\s*$");

  private IssueForm() {}

  /**
   * The issue text for a job.
   *
   * @param job the job
   * @return the body
   */
  static String body(Job job) {
    StringBuilder md = new StringBuilder();
    md.append("### Tool\n\n").append(job.tool()).append("\n\n");
    md.append("### Ref\n\n").append(job.ref()).append("\n\n");
    if (!job.description().isBlank()) {
      md.append("### Description\n\n").append(job.description().strip()).append('\n');
    }
    return md.toString();
  }

  /**
   * The issue title for a job: the tool and the description's first line, else the ref.
   *
   * @param job the job
   * @return the title
   */
  static String title(Job job) {
    String what =
        job.description().isBlank()
            ? job.ref()
            : job.description().strip().lines().findFirst().get();
    String title = job.tool() + ": " + what;
    return title.length() > 100 ? title.substring(0, 99) + "…" : title;
  }

  /**
   * The job an issue asks for.
   *
   * @param issue the issue
   * @param repo git-agent's name for the issue's repo
   * @return the job
   * @throws IllegalArgumentException with what to change, when it can't be run
   */
  static Job parse(Issue issue, String repo) {
    Map<String, String> sections = new LinkedHashMap<>();
    String body = issue.body();
    Matcher m = HEADING.matcher(body);
    int start = -1;
    String name = null;
    StringBuilder rest = new StringBuilder(body.substring(0, m.find() ? m.start() : body.length()));
    m.reset();
    while (m.find()) {
      if (name != null) {
        sections.put(name, body.substring(start, m.start()));
      }
      name = m.group(1).toLowerCase(Locale.ROOT);
      start = m.end();
    }
    if (name != null) {
      sections.put(name, body.substring(start));
    }
    String tool = firstLine(sections.get("tool"));
    if (tool.isEmpty()) {
      throw new IllegalArgumentException(
          "Say which tool to run in a `### Tool` section (one of "
              + String.join(", ", TOOLS)
              + "), and what it works on in a `### Ref` section (`branch:path`).");
    }
    if (!TOOLS.contains(tool)) {
      throw new IllegalArgumentException(
          "git-agent can't run `"
              + tool
              + "` from an issue; use one of "
              + String.join(", ", TOOLS));
    }
    String ref = firstLine(sections.get("ref"));
    if (ref.isEmpty()) {
      throw new IllegalArgumentException(
          "Say what `" + tool + "` works on in a `### Ref` section: `branch:path`.");
    }
    ref = inRepo(ref, repo);
    String description =
        sections.containsKey("description") ? sections.get("description").strip() : "";
    if (NO_RESPONSE.equals(description)) {
      // An issue form's empty field (git-agent#7).
      description = "";
    }
    if (description.isEmpty()) {
      // A hand-written issue: its title, then what's left of its text, describe the work.
      String text = rest.toString().strip();
      String after = afterFirstLine(sections.get("ref"));
      description =
          (issue.title().strip() + "\n\n" + text + (text.isEmpty() ? "" : "\n\n") + after).strip();
    }
    return new Job(tool, ref, description);
  }

  // The issue's repo is the ref's: "master:src/A.java" → "spock:master:src/A.java".
  private static String inRepo(String ref, String repo) {
    if (ref.startsWith(repo + ":")) {
      return ref;
    }
    String[] parts = ref.split(":", -1);
    if (parts.length == 3) {
      throw new IllegalArgumentException(
          "The ref names the repo "
              + parts[0]
              + ": file the issue in "
              + parts[0]
              + ", or give the ref as `branch:path`.");
    }
    return repo + ":" + ref;
  }

  private static String firstLine(@Nullable String section) {
    if (section == null) {
      return "";
    }
    return section.strip().lines().findFirst().orElse("").replace("`", "").strip();
  }

  private static String afterFirstLine(@Nullable String section) {
    if (section == null) {
      return "";
    }
    List<String> lines = section.strip().lines().toList();
    return lines.size() < 2 ? "" : String.join("\n", lines.subList(1, lines.size())).strip();
  }
}
