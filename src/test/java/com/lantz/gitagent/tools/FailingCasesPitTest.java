package com.lantz.gitagent.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link FailingCases} names a Java test as {@code Class#method}, never {@code #method}. */
class FailingCasesPitTest {

  @Test
  void aNameWithoutAClassDropsNothing() {
    String test = "class X {\n  @Test\n  void m() {}\n}\n";
    assertThat(FailingCases.drop(".java", test, List.of("#m"))).isEqualTo(test);
  }
}
