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

/** Runs one job from an issue with its write-back tool, answering the tool's report. */
@FunctionalInterface
interface JobRunner {

  /**
   * Runs the job.
   *
   * @param job the job
   * @return the tool's report, naming its proposal branch when it made one
   * @throws Exception when the tool fails
   */
  String run(IssueForm.Job job) throws Exception;
}
