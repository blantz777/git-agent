package com.lantz.gitagent.forgejo;

import org.jspecify.annotations.Nullable;

/** A Forgejo API call that failed: the server answered an error, or couldn't be reached. */
public class ForgejoException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final int status;

  /**
   * Creates the exception.
   *
   * @param message what was called and what came back
   * @param status the HTTP status, or 0 when there was no answer
   * @param cause the underlying failure, or null
   */
  public ForgejoException(String message, int status, @Nullable Throwable cause) {
    super(message, cause);
    this.status = status;
  }

  /**
   * The HTTP status the server answered.
   *
   * @return the status, or 0 when the server wasn't reached
   */
  public int status() {
    return status;
  }
}
