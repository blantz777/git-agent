package com.lantz.gitagent.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Binds {@code git-agent.protected-paths.*} (git-agent#12): files that run code at build time or in
 * CI, which git-agent's planners may not change in an existing repo. A planned change to one sends
 * the job back to you ({@code needs-you}) with the reason. create_app's new repos are exempt.
 */
public class ProtectedPathSettings {

  /** Creates the settings with defaults; Spring binds overrides after construction. */
  public ProtectedPathSettings() {}

  /** The default patterns. */
  public static final List<String> DEFAULT_PATTERNS =
      List.of(
          "**/build.gradle",
          "**/build.gradle.kts",
          "**/settings.gradle",
          "**/settings.gradle.kts",
          "**/gradlew",
          "**/gradlew.bat",
          "**/gradle/wrapper/**",
          ".forgejo/workflows/**");

  private boolean allowChanges;
  private List<String> patterns = new ArrayList<>(DEFAULT_PATTERNS);

  /**
   * Returns whether changes to protected paths are allowed after all (the guard is off).
   *
   * @return whether they are
   */
  public boolean isAllowChanges() {
    return allowChanges;
  }

  /**
   * Sets whether changes to protected paths are allowed.
   *
   * @param allowChanges whether they are
   */
  public void setAllowChanges(boolean allowChanges) {
    this.allowChanges = allowChanges;
  }

  /**
   * Returns the protected paths, repo-relative globs: {@code **}{@code /} matches any folders (none
   * too), {@code /**} anything below, {@code *} within one name.
   *
   * @return the patterns
   */
  public List<String> getPatterns() {
    return patterns;
  }

  /**
   * Sets the protected paths.
   *
   * @param patterns repo-relative globs
   */
  public void setPatterns(List<String> patterns) {
    this.patterns = patterns;
  }
}
