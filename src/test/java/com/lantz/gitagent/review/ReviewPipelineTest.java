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
package com.lantz.gitagent.review;

import static com.lantz.gitagent.GitFixture.FOO;
import static com.lantz.gitagent.GitFixture.FOO_PATH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.lantz.gitagent.GitFixture;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ollama.OllamaChatModel;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewPipelineTest {

  @Test
  void criticPromptsAreFilledIn() {
    assertThat(ReviewPipeline.CRITIC1_SYSTEM)
        .startsWith("You are a code reviewer focused on correctness.")
        .endsWith(ReviewReport.TWO_PARTS)
        .doesNotContain("{{");
    assertThat(ReviewPipeline.CRITIC2_SYSTEM).endsWith(ReviewReport.TWO_PARTS);
  }

  @TempDir Path tmp;

  @Test
  void blankCoderOutput_isNoChange_andCriticsAreNotCalled() throws Exception {
    GitFixture fx = GitFixture.create(tmp);
    OllamaChatModel critic1 = mock(OllamaChatModel.class);
    OllamaChatModel critic2 = mock(OllamaChatModel.class);
    OllamaChatModel coder = GitFixture.model("<think>hmm</think>");
    ReviewPipeline pipeline = new ReviewPipeline(fx.git, coder, critic1, critic2);
    File tree = fx.workspace.checkout("demo", "main", "pipeline/blank");
    try {
      File file = new File(tree, FOO_PATH);

      ReviewPipeline.FileReview review = pipeline.review(tree, file, FOO_PATH);

      assertThat(review.changed()).isFalse();
      assertThat(Files.readString(file.toPath())).isEqualTo(FOO);
      verify(coder).chat(any(UserMessage.class));
      verifyNoInteractions(critic1, critic2);
    } finally {
      fx.workspace.remove(tree);
    }
  }
}
