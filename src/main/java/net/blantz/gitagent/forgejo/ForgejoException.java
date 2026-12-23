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
package net.blantz.gitagent.forgejo;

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
