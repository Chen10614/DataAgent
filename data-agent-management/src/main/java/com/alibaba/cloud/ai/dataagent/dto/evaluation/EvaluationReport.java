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

/**
 * Aggregate metrics over a golden set run.
 *
 * <p>
 * executionAccuracy (EX) counts a case as correct only when the generated SQL result
 * set equals the reference result set; generation or execution failures count as
 * incorrect. validityRate measures how often the generated SQL was executable.
 *
 * @param agentId evaluated agent
 * @param totalCases number of evaluated cases
 * @param generatedCount cases that produced a non-empty SQL
 * @param validCount cases whose generated SQL executed without error
 * @param exactMatchCount cases whose result set matched the reference
 * @param executionAccuracy exactMatchCount / totalCases
 * @param validityRate validCount / totalCases
 * @param avgLatencyMs mean end-to-end latency per case
 * @param p95LatencyMs 95th percentile end-to-end latency per case
 * @param totalDurationMs wall time of the whole run
 * @param cases per-case detail
 */
public record EvaluationReport(Long agentId, int totalCases, int generatedCount, int validCount, int exactMatchCount,
		double executionAccuracy, double validityRate, double avgLatencyMs, double p95LatencyMs, long totalDurationMs,
		List<CaseResult> cases) {

}
