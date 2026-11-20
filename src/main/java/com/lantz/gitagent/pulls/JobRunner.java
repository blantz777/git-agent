package com.lantz.gitagent.pulls;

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
