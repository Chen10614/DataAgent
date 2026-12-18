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
package com.alibaba.cloud.ai.dataagent.service.evaluation;

import com.alibaba.cloud.ai.dataagent.bo.DbConfigBO;
import com.alibaba.cloud.ai.dataagent.bo.schema.ResultSetBO;
import com.alibaba.cloud.ai.dataagent.connector.DbQueryParameter;
import com.alibaba.cloud.ai.dataagent.connector.accessor.Accessor;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.CaseResult;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.EvaluationReport;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.GoldenCase;
import com.alibaba.cloud.ai.dataagent.service.graph.GraphService;
import com.alibaba.cloud.ai.dataagent.util.DatabaseUtil;
import com.alibaba.cloud.ai.dataagent.util.JsonUtil;
import com.alibaba.cloud.ai.dataagent.util.SqlSafetyValidator;
import com.fasterxml.jackson.core.type.TypeReference;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the NL2SQL workflow against a golden question set and measures execution accuracy
 * (EX), SQL validity and latency.
 *
 * <p>
 * For each case the workflow is invoked through the non-streaming
 * {@link GraphService#nl2sql} entry; the generated SQL and the reference SQL are both
 * executed against the agent's datasource and their result sets are compared as an
 * order-insensitive multiset of rows, ignoring column names (alias tolerance) and numeric
 * scale.
 */
@Slf4j
@Service
@AllArgsConstructor
public class EvaluationService {

	private static final String GOLDEN_SET_RESOURCE = "evaluation/golden-set-product-db.json";

	private static final String ROW_SEPARATOR = "\u0001";

	private final GraphService graphService;

	private final DatabaseUtil databaseUtil;

	public List<GoldenCase> loadGoldenSet() {
		try (InputStream in = getClass().getClassLoader().getResourceAsStream(GOLDEN_SET_RESOURCE)) {
			if (in == null) {
				throw new IllegalStateException("Golden set resource not found: " + GOLDEN_SET_RESOURCE);
			}
			return JsonUtil.getObjectMapper().readValue(in, new TypeReference<List<GoldenCase>>() {
			});
		}
		catch (IOException e) {
			throw new IllegalStateException("Failed to load golden set: " + GOLDEN_SET_RESOURCE, e);
		}
	}

	public EvaluationReport run(Long agentId, Integer limit) {
		List<GoldenCase> goldenCases = loadGoldenSet();
		if (limit != null && limit > 0 && limit < goldenCases.size()) {
			goldenCases = goldenCases.subList(0, limit);
		}
		return runCases(goldenCases, agentId);
	}

	EvaluationReport runCases(List<GoldenCase> goldenCases, Long agentId) {
		log.info("Starting evaluation for agent {}, {} cases", agentId, goldenCases.size());
		DbConfigBO dbConfig = databaseUtil.getAgentDbConfig(agentId);
		Accessor accessor = databaseUtil.getAgentAccessor(agentId);

		Map<String, ResultSetBO> expectedResults = new HashMap<>();
		for (GoldenCase goldenCase : goldenCases) {
			expectedResults.put(goldenCase.id(), executeQuery(accessor, dbConfig, goldenCase.expectedSql()));
		}

		long start = System.currentTimeMillis();
		List<CaseResult> caseResults = new ArrayList<>();
		for (GoldenCase goldenCase : goldenCases) {
			caseResults.add(runCase(goldenCase, agentId, accessor, dbConfig, expectedResults.get(goldenCase.id())));
		}
		return buildReport(agentId, caseResults, System.currentTimeMillis() - start);
	}

	private CaseResult runCase(GoldenCase goldenCase, Long agentId, Accessor accessor, DbConfigBO dbConfig,
			ResultSetBO expectedResult) {
		long start = System.currentTimeMillis();
		String generatedSql = null;
		String errorMessage = null;
		try {
			generatedSql = graphService.nl2sql(goldenCase.question(), String.valueOf(agentId));
		}
		catch (Exception e) {
			log.warn("Evaluation case {} failed in workflow execution: {}", goldenCase.id(), e.getMessage());
			errorMessage = "工作流执行失败: " + e.getMessage();
		}

		boolean generated = StringUtils.isNotBlank(generatedSql);
		ResultSetBO generatedResult = null;
		boolean valid = false;
		if (generated) {
			generatedResult = executeQuery(accessor, dbConfig, generatedSql.trim());
			valid = !hasError(generatedResult);
			if (!valid) {
				errorMessage = "生成SQL执行失败: " + generatedResult.getErrorMsg();
			}
		}
		else if (errorMessage == null) {
			errorMessage = "未生成有效SQL";
		}

		boolean exactMatch = valid && resultSetsMatch(expectedResult, generatedResult);
		if (!exactMatch && valid && hasError(expectedResult)) {
			errorMessage = "期望SQL执行失败: " + expectedResult.getErrorMsg();
		}

		return new CaseResult(goldenCase.id(), goldenCase.question(), goldenCase.expectedSql(),
				generated ? generatedSql.trim() : generatedSql, generated, valid, exactMatch, rowCount(expectedResult),
				rowCount(generatedResult), System.currentTimeMillis() - start, errorMessage);
	}

	private ResultSetBO executeQuery(Accessor accessor, DbConfigBO dbConfig, String sql) {
		String violation = SqlSafetyValidator.validate(sql);
		if (violation != null) {
			return errorResult("SQL安全校验失败: " + violation);
		}
		DbQueryParameter param = new DbQueryParameter();
		param.setSql(sql);
		param.setSchema(dbConfig.getSchema());
		try {
			ResultSetBO resultSetBO = accessor.executeSqlAndReturnObject(dbConfig, param);
			if (hasError(resultSetBO)) {
				return errorResult(resultSetBO.getErrorMsg());
			}
			return resultSetBO;
		}
		catch (Exception e) {
			log.warn("SQL execution failed during evaluation: {}", e.getMessage());
			return errorResult(e.getMessage());
		}
	}

	private static ResultSetBO errorResult(String message) {
		return ResultSetBO.builder().column(List.of()).data(List.of()).errorMsg(message).build();
	}

	private static boolean hasError(ResultSetBO resultSetBO) {
		return resultSetBO == null || StringUtils.isNotBlank(resultSetBO.getErrorMsg());
	}

	private static int rowCount(ResultSetBO resultSetBO) {
		return resultSetBO == null || resultSetBO.getData() == null ? 0 : resultSetBO.getData().size();
	}

	/**
	 * Order-insensitive multiset comparison of rows. Row values are taken positionally
	 * according to each side's own column list, so column aliases do not matter.
	 */
	static boolean resultSetsMatch(ResultSetBO expected, ResultSetBO actual) {
		if (hasError(expected) || hasError(actual)) {
			return false;
		}
		int expectedColumns = expected.getColumn() == null ? 0 : expected.getColumn().size();
		int actualColumns = actual.getColumn() == null ? 0 : actual.getColumn().size();
		if (expectedColumns != actualColumns || rowCount(expected) != rowCount(actual)) {
			return false;
		}
		List<String> expectedRows = new ArrayList<>(normalizedRows(expected));
		List<String> actualRows = new ArrayList<>(normalizedRows(actual));
		expectedRows.sort(Comparator.naturalOrder());
		actualRows.sort(Comparator.naturalOrder());
		return expectedRows.equals(actualRows);
	}

	private static List<String> normalizedRows(ResultSetBO resultSetBO) {
		List<String> columns = resultSetBO.getColumn() == null ? List.of() : resultSetBO.getColumn();
		return resultSetBO.getData()
			.stream()
			.map(row -> columns.stream()
				.map(c -> normalizeValue(row.get(c)))
				.collect(java.util.stream.Collectors.joining(ROW_SEPARATOR)))
			.toList();
	}

	static String normalizeValue(String value) {
		if (value == null) {
			return "";
		}
		String trimmed = value.trim();
		try {
			return new BigDecimal(trimmed).stripTrailingZeros().toPlainString();
		}
		catch (NumberFormatException e) {
			return trimmed;
		}
	}

	private static EvaluationReport buildReport(Long agentId, List<CaseResult> caseResults, long totalDurationMs) {
		int total = caseResults.size();
		long generated = caseResults.stream().filter(CaseResult::generated).count();
		long valid = caseResults.stream().filter(CaseResult::valid).count();
		long exactMatch = caseResults.stream().filter(CaseResult::exactMatch).count();
		double avgLatency = caseResults.stream().mapToLong(CaseResult::latencyMs).average().orElse(0);
		long[] latencies = caseResults.stream().mapToLong(CaseResult::latencyMs).toArray();
		return new EvaluationReport(agentId, total, (int) generated, (int) valid, (int) exactMatch,
				ratio(exactMatch, total), ratio(valid, total), round(avgLatency), round(percentile(latencies, 0.95)),
				totalDurationMs, caseResults);
	}

	private static double ratio(long part, int total) {
		return total == 0 ? 0 : Math.round(part * 10000.0 / total) / 10000.0;
	}

	private static double round(double value) {
		return Math.round(value * 100.0) / 100.0;
	}

	private static double percentile(long[] values, double quantile) {
		if (values.length == 0) {
			return 0;
		}
		long[] sorted = values.clone();
		Arrays.sort(sorted);
		int index = (int) Math.ceil(sorted.length * quantile) - 1;
		return sorted[Math.min(Math.max(index, 0), sorted.length - 1)];
	}

}
