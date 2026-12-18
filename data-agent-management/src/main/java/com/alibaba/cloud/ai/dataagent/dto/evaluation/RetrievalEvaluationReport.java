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

import java.util.List;

import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.Target;

public record RetrievalEvaluationReport(Long agentId, Integer datasourceId, Target target, int topK,
		String evaluationScope, String idKind, String annotationSource, Double similarityThreshold,
		boolean hybridSearchConfigured, int totalCases, int failedCases, boolean complete, double recallAtK,
		double microRecallAtK, double avgLatencyMs, long totalDurationMs, List<String> warnings,
		List<RetrievalCaseResult> cases) {

	public record RetrievalCaseResult(String id, String query, List<String> relevantIds, List<String> retrievedIds,
			List<String> matchedIds, List<String> missingIds, double recallAtK, long latencyMs, String errorMessage) {
	}

}
