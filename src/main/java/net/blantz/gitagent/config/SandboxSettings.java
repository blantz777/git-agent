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
package net.blantz.gitagent.config;

import java.time.Duration;

/**
 * Binds {@code git-agent.sandbox.*} (git-agent#12): run model-written builds in a throwaway Tart VM
 * instead of on the host. Each build clones {@link #getBaseImage() the base image}, shares only the
 * build's folder (and the sibling builds it includes, read-only) into it, runs the command, and
 * deletes the clone.
 */
// One field per setting, each with a getter and a setter.
@SuppressWarnings("PMD.TooManyFields")
public class SandboxSettings {

  /** Creates the settings with defaults; Spring binds overrides after construction. */
  public SandboxSettings() {}

  private boolean enabled;
  private String tart = "tart";
  private String baseImage = "git-agent-sandbox";
  private String vmPrefix = "git-agent-";
  private String user = "build";
  private int cpus = 4;
  private int memoryMb = 8192;
  private String allowCidrs = "";
  private String gradlePropertiesDir = "";
  private Duration cloneTimeout = Duration.ofMinutes(2);
  private Duration bootTimeout = Duration.ofMinutes(3);
  private Duration stopTimeout = Duration.ofSeconds(30);

  /**
   * Returns whether builds run in the sandbox. When on but Tart can't be run, builds fail (they
   * never fall back to the host); when off, they run on the host as before, with a warning.
   *
   * @return whether they do
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * Sets whether builds run in the sandbox.
   *
   * @param enabled whether they do
   */
  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  /**
   * Returns the Tart command (a name on the service's {@code PATH} or a full path).
   *
   * @return the command
   */
  public String getTart() {
    return tart;
  }

  /**
   * Sets the Tart command.
   *
   * @param tart the command
   */
  public void setTart(String tart) {
    this.tart = tart;
  }

  /**
   * Returns the local VM each build is cloned from ({@code deploy/sandbox/build-base-image.sh}
   * makes it).
   *
   * @return the VM name
   */
  public String getBaseImage() {
    return baseImage;
  }

  /**
   * Sets the base VM's name.
   *
   * @param baseImage the VM name
   */
  public void setBaseImage(String baseImage) {
    this.baseImage = baseImage;
  }

  /**
   * Returns the prefix of each build's VM name (a random suffix follows).
   *
   * @return the prefix
   */
  public String getVmPrefix() {
    return vmPrefix;
  }

  /**
   * Sets the prefix of each build's VM name.
   *
   * @param vmPrefix the prefix
   */
  public void setVmPrefix(String vmPrefix) {
    this.vmPrefix = vmPrefix;
  }

  /**
   * Returns the guest user the build runs as ({@code sudo -u}); it has the host user's uid so the
   * shared folder is writable. Blank runs as the guest agent's user.
   *
   * @return the user
   */
  public String getUser() {
    return user;
  }

  /**
   * Sets the guest user the build runs as.
   *
   * @param user the user, or blank
   */
  public void setUser(String user) {
    this.user = user;
  }

  /**
   * Returns the CPUs each build's VM gets; 0 keeps the base image's.
   *
   * @return the count
   */
  public int getCpus() {
    return cpus;
  }

  /**
   * Sets the CPUs each build's VM gets.
   *
   * @param cpus the count, or 0
   */
  public void setCpus(int cpus) {
    this.cpus = cpus;
  }

  /**
   * Returns the memory each build's VM gets, in MB; 0 keeps the base image's.
   *
   * @return the size
   */
  public int getMemoryMb() {
    return memoryMb;
  }

  /**
   * Sets the memory each build's VM gets, in MB.
   *
   * @param memoryMb the size, or 0
   */
  public void setMemoryMb(int memoryMb) {
    this.memoryMb = memoryMb;
  }

  /**
   * Returns private address ranges the VM may reach in spite of Softnet's block on private networks
   * ({@code --net-softnet-allow}), comma-separated CIDRs; blank allows none.
   *
   * @return the ranges
   */
  public String getAllowCidrs() {
    return allowCidrs;
  }

  /**
   * Sets the private address ranges the VM may reach.
   *
   * @param allowCidrs comma-separated CIDRs, or blank
   */
  public void setAllowCidrs(String allowCidrs) {
    this.allowCidrs = allowCidrs;
  }

  /**
   * Returns a host folder holding only a {@code gradle.properties} that the build's Gradle reads
   * (shared read-only): for a read-only package token when the cluster repos' {@code net.blantz}
   * snapshots must be resolved. Blank shares nothing; whatever it holds is readable by the build.
   *
   * @return the folder, or blank
   */
  public String getGradlePropertiesDir() {
    return gradlePropertiesDir;
  }

  /**
   * Sets the folder whose {@code gradle.properties} the build's Gradle reads.
   *
   * @param gradlePropertiesDir the folder, or blank
   */
  public void setGradlePropertiesDir(String gradlePropertiesDir) {
    this.gradlePropertiesDir = gradlePropertiesDir;
  }

  /**
   * Returns how long cloning the base image may take.
   *
   * @return the timeout
   */
  public Duration getCloneTimeout() {
    return cloneTimeout;
  }

  /**
   * Sets how long cloning the base image may take.
   *
   * @param cloneTimeout the timeout
   */
  public void setCloneTimeout(Duration cloneTimeout) {
    this.cloneTimeout = cloneTimeout;
  }

  /**
   * Returns how long the VM may take to boot and answer {@code tart exec}.
   *
   * @return the timeout
   */
  public Duration getBootTimeout() {
    return bootTimeout;
  }

  /**
   * Sets how long the VM may take to boot.
   *
   * @param bootTimeout the timeout
   */
  public void setBootTimeout(Duration bootTimeout) {
    this.bootTimeout = bootTimeout;
  }

  /**
   * Returns how long stopping and deleting the VM may take, each.
   *
   * @return the timeout
   */
  public Duration getStopTimeout() {
    return stopTimeout;
  }

  /**
   * Sets how long stopping and deleting the VM may take.
   *
   * @param stopTimeout the timeout
   */
  public void setStopTimeout(Duration stopTimeout) {
    this.stopTimeout = stopTimeout;
  }
}
