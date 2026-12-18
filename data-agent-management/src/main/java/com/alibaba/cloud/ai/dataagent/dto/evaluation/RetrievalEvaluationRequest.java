/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.cloud.ai.dataagent.dto.evaluation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record RetrievalEvaluationRequest(@NotNull @Positive Long agentId, @NotNull Target target,
		@NotNull @Min(1) @Max(100) Integer topK, @Size(min = 1, max = 200) List<@NotNull @Valid RetrievalCase> cases) {

	public enum Target {

		SCHEMA_TABLE, BUSINESS_TERM, AGENT_KNOWLEDGE

	}

	public record RetrievalDataset(String datasetId, String annotationStatus, String annotationBasis,
			List<String> tableUniverse, List<RetrievalCase> cases) {
	}

	public record RetrievalCase(@NotBlank @Size(max = 100) String id, @NotBlank @Size(max = 4000) String query,
			@NotEmpty @Size(max = 500) List<@NotBlank @Size(max = 256) String> relevantIds) {
	}

}
