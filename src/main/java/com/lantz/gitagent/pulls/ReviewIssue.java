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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The text of a review issue (git-agent#9): a review's findings in the current files as a numbered
 * checklist grouped by file, the full report folded away under it, and a marker naming the repo and
 * branch reviewed. Each item's line carries its own marker ({@code <!-- finding=N file=PATH job=J
 * -->}) and, once picked, the state of its fix job; the issue's text is the only state.
 */
public final class ReviewIssue {

  /**
   * One file's findings in its current version, as the critics listed them.
   *
   * @param path the repo-relative path
   * @param correctness critic 1's findings, one line each
   * @param design critic 2's findings, one line each
   */
  public record FileFindings(String path, List<String> correctness, List<String> design) {}

  /**
   * A checklist item as it stands in the issue.
   *
   * @param number its number
   * @param ticked whether its box is ticked
   * @param what the critic and the finding, as shown
   * @param state the fix job's state shown after it, or {@code ""}
   * @param path the file it is about
   * @param job the fix job's issue number, or 0 before it is picked
   */
  record Item(int number, boolean ticked, String what, String state, String path, int job) {}

  /**
   * What was reviewed.
   *
   * @param repo git-agent's name for the repo
   * @param branch the branch
   */
  record Target(String repo, String branch) {}

  /** The longest the folded full report is, in characters (Forgejo keeps issue text to 64 KB). */
  static final int MAX_REPORT = 50_000;

  private static final String STATE = " — **git-agent:** ";
  private static final Pattern ITEM =
      Pattern.compile(
          "^- \\[([ xX])\\] \\*\\*(\\d+)\\*\\* · (.+?)(?:"
              + Pattern.quote(STATE)
              + "(.*?))? <!-- finding=\\d+ file=(\\S+)(?: job=(\\d+))? -->\\s*$");
  private static final Pattern TARGET =
      Pattern.compile("<!-- git-agent review repo=(\\S+) branch=(\\S+) -->");
  private static final Pattern CITED = Pattern.compile("(?i)\\b(?:lines?\\s+|L)(\\d+)\\b");

  private ReviewIssue() {}

  /**
   * The issue's text.
   *
   * @param tool the review tool
   * @param ref what was reviewed, {@code repo:branch[:path]}
   * @param target the repo and branch, for the fix jobs
   * @param files each reviewed file's findings
   * @param report the review's full report
   * @param trigger the comment prefix that asks git-agent for something
   * @return the Markdown
   */
  static String body(
      String tool,
      String ref,
      Target target,
      List<FileFindings> files,
      String report,
      String trigger) {
    StringBuilder md = new StringBuilder();
    md.append("git-agent's `")
        .append(tool)
        .append("` of `")
        .append(ref)
        .append("`: what the critics found in the code as it is now, one numbered item each.")
        .append(" The coder's proposed rewrite and the critics' review of it are in the full")
        .append(" report at the end.\n\n**To fix some:** tick them, or comment `")
        .append(trigger)
        .append(" fix 1, 4`. Each file's picked findings become one `fix_issue` job and then a")
        .append(" pull request of its own, with you as reviewer; its state shows next to them.\n");
    int n = 0;
    for (FileFindings file : files) {
      md.append("\n### `").append(file.path()).append("`\n\n");
      Set<String> sharedLines = shared(file);
      List<String[]> items = new ArrayList<>();
      file.correctness().forEach(f -> items.add(new String[] {"correctness", f}));
      file.design().forEach(f -> items.add(new String[] {"design", f}));
      if (items.isEmpty()) {
        md.append("_Nothing found in the current file._\n");
      }
      for (String[] item : items) {
        n++;
        boolean both = !java.util.Collections.disjoint(cited(item[1]), sharedLines);
        md.append("- [ ] **")
            .append(n)
            .append("** · ")
            .append(item[0])
            .append(both ? " (both critics)" : "")
            .append(" · ")
            .append(item[1])
            .append(" <!-- finding=")
            .append(n)
            .append(" file=")
            .append(file.path())
            .append(" -->\n");
      }
    }
    String full =
        report.length() > MAX_REPORT
            ? report.substring(0, MAX_REPORT)
                + "\n\n_(Cut here; the tool's answer has the whole report.)_"
            : report;
    md.append("\n<details>\n<summary>Full report</summary>\n\n")
        .append(full.strip())
        .append("\n\n</details>\n\n<!-- git-agent review repo=")
        .append(target.repo())
        .append(" branch=")
        .append(target.branch())
        .append(" -->\n");
    return md.toString();
  }

  // Line numbers both critics cite in this file.
  private static Set<String> shared(FileFindings file) {
    Set<String> one = new HashSet<>();
    file.correctness().forEach(f -> one.addAll(cited(f)));
    Set<String> both = new HashSet<>();
    file.design().forEach(f -> cited(f).stream().filter(one::contains).forEach(both::add));
    return both;
  }

  private static Set<String> cited(String finding) {
    Set<String> lines = new LinkedHashSet<>();
    Matcher m = CITED.matcher(finding);
    while (m.find()) {
      lines.add(m.group(1));
    }
    return lines;
  }

  /**
   * What a review issue reviewed, from its marker.
   *
   * @param body the issue's text
   * @return the target, or null if it isn't a review issue git-agent wrote
   */
  static @Nullable Target target(String body) {
    Matcher m = TARGET.matcher(body);
    return m.find() ? new Target(m.group(1), m.group(2)) : null;
  }

  /**
   * The checklist items in an issue's text, in order.
   *
   * @param body the issue's text
   * @return the items
   */
  static List<Item> items(String body) {
    List<Item> items = new ArrayList<>();
    body.lines()
        .forEach(
            line -> {
              Matcher m = ITEM.matcher(line);
              if (m.matches()) {
                items.add(
                    new Item(
                        Integer.parseInt(m.group(2)),
                        !" ".equals(m.group(1)),
                        m.group(3),
                        m.group(4) == null ? "" : m.group(4),
                        m.group(5),
                        m.group(6) == null ? 0 : Integer.parseInt(m.group(6))));
              }
            });
    return items;
  }

  /**
   * The text with one item's fix job and state set, its tick and finding kept.
   *
   * @param body the issue's text
   * @param number the item
   * @param job the fix job's issue number
   * @param state what to show, such as "queued: #12"
   * @return the new text
   */
  static String withState(String body, int number, int job, String state) {
    StringBuilder out = new StringBuilder();
    for (String original : body.split("\n", -1)) {
      String line = original;
      Matcher m = ITEM.matcher(original);
      if (m.matches() && Integer.parseInt(m.group(2)) == number) {
        line =
            "- ["
                + m.group(1)
                + "] **"
                + number
                + "** · "
                + m.group(3)
                + STATE
                + state
                + " <!-- finding="
                + number
                + " file="
                + m.group(5)
                + " job="
                + job
                + " -->";
      }
      out.append(line).append('\n');
    }
    return out.substring(0, out.length() - 1);
  }

  /**
   * The findings a comment asks to fix: {@code /git-agent fix 1, 4, 7} (ranges such as {@code 2-5}
   * too).
   *
   * @param comment the comment
   * @param trigger the prefix, such as {@code /git-agent}
   * @return the numbers, in order; empty if it doesn't ask
   */
  static List<Integer> picked(String comment, String trigger) {
    Matcher m =
        Pattern.compile("(?im)^\\s*" + Pattern.quote(trigger) + "\\s+fix\\s+([\\d,\\s-]+)$")
            .matcher(comment);
    if (!m.find()) {
      return List.of();
    }
    Set<Integer> numbers = new LinkedHashSet<>();
    for (String part : m.group(1).split("[,\\s]+")) {
      String[] range = part.split("-");
      if (range.length == 2 && !range[0].isEmpty() && !range[1].isEmpty()) {
        int from = Integer.parseInt(range[0]);
        int to = Integer.parseInt(range[1]);
        for (int i = from; i <= to && i - from < 200; i++) {
          numbers.add(i);
        }
      } else if (part.matches("\\d+")) {
        numbers.add(Integer.parseInt(part));
      }
    }
    return List.copyOf(numbers);
  }
}
