package com.lantz.gitagent.status;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.Semaphore;

/**
 * A line that some tools wait in: at most {@code slots} of their runs at once, the rest in order of
 * arrival. The tools of one lane share a scarce resource (create_app and enhance_app both keep
 * ultra64's planner and coder busy for half an hour or more).
 */
public final class RunLane {

  private final String name;
  private final int slots;
  private final List<String> tools;
  // Fair: runs leave the line in the order they joined it.
  private final Semaphore permits;

  /**
   * Creates a lane.
   *
   * @param name the lane's name, shown on the status page
   * @param slots how many of its runs may run at once (at least 1)
   * @param tools the MCP tool names that wait in it
   */
  public RunLane(String name, int slots, Collection<String> tools) {
    this.name = name;
    this.slots = Math.max(1, slots);
    this.tools = List.copyOf(tools);
    this.permits = new Semaphore(this.slots, true);
  }

  String name() {
    return name;
  }

  int slots() {
    return slots;
  }

  List<String> tools() {
    return tools;
  }

  Semaphore permits() {
    return permits;
  }

  int running() {
    return slots - permits.availablePermits();
  }
}
