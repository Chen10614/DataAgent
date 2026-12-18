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

/**
 * Result of a single evaluation case.
 *
 * @param id golden case id
 * @param question natural language query
 * @param expectedSql reference SQL
 * @param generatedSql SQL produced by the workflow (null/blank if generation failed)
 * @param generated whether the workflow produced a non-empty SQL
 * @param valid whether the generated SQL executed without error
 * @param exactMatch whether the generated SQL result set equals the expected result
 * set (execution accuracy)
 * @param expectedRows row count of the reference result set
 * @param generatedRows row count of the generated SQL result set
 * @param latencyMs end-to-end latency of the workflow call
 * @param errorMessage failure detail when generation or execution failed
 */
public record CaseResult(String id, String question, String expectedSql, String generatedSql, boolean generated,
		boolean valid, boolean exactMatch, int expectedRows, int generatedRows, long latencyMs, String errorMessage) {

}
