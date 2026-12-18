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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.alibaba.cloud.ai.dataagent.bo.DbConfigBO;
import com.alibaba.cloud.ai.dataagent.bo.schema.ResultSetBO;
import com.alibaba.cloud.ai.dataagent.connector.DbQueryParameter;
import com.alibaba.cloud.ai.dataagent.connector.accessor.Accessor;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.CaseResult;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.EvaluationReport;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.GoldenCase;
import com.alibaba.cloud.ai.dataagent.service.graph.GraphService;
import com.alibaba.cloud.ai.dataagent.util.DatabaseUtil;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EvaluationServiceTest {

	private static final Long AGENT_ID = 7L;

	@Mock
	private GraphService graphService;

	@Mock
	private DatabaseUtil databaseUtil;

	@Mock
	private Accessor accessor;

	private EvaluationService evaluationService;

	private DbConfigBO dbConfig;

	@BeforeEach
	void setUp() {
		dbConfig = DbConfigBO.builder().schema("product_db").build();
		when(databaseUtil.getAgentDbConfig(AGENT_ID)).thenReturn(dbConfig);
		when(databaseUtil.getAgentAccessor(AGENT_ID)).thenReturn(accessor);
		evaluationService = new EvaluationService(graphService, databaseUtil);
	}

	private static ResultSetBO rs(List<String> columns, List<Map<String, String>> data) {
		return ResultSetBO.builder().column(columns).data(data).build();
	}

	private static Map<String, String> row(String key, String value) {
		Map<String, String> map = new HashMap<>();
		map.put(key, value);
		return map;
	}

	@Test
	void blocksUnsafeGeneratedSqlBeforeDatabaseExecution() throws Exception {
		when(accessor.executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class)))
			.thenReturn(rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10"))));
		when(graphService.nl2sql(anyString(), anyString())).thenReturn("DELETE FROM orders");

		EvaluationReport report = evaluationService.run(AGENT_ID, 1);

		assertEquals(0, report.validCount());
		assertTrue(report.cases().get(0).errorMessage().contains("SQL安全校验失败"));
		verify(accessor, times(1)).executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class));
	}

	@Test
	void blocksUnsafeReferenceSqlBeforeDatabaseExecution() throws Exception {
		when(accessor.executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class)))
			.thenReturn(rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10"))));
		when(graphService.nl2sql(anyString(), anyString())).thenReturn("SELECT COUNT(*) FROM orders");

		EvaluationReport report = evaluationService.runCases(
				List.of(new GoldenCase("unsafe", "订单数", "DROP TABLE orders", "easy", List.of("测试"))), AGENT_ID);

		assertEquals(0, report.exactMatchCount());
		assertTrue(report.cases().get(0).errorMessage().contains("SQL安全校验失败"));
		verify(accessor, times(1)).executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class));
	}

	@Test
	void loadGoldenSetLoadsThirtyWellFormedCases() {
		List<GoldenCase> cases = evaluationService.loadGoldenSet();

		assertEquals(30, cases.size());
		Set<String> ids = cases.stream().map(GoldenCase::id).collect(java.util.stream.Collectors.toSet());
		assertEquals(30, ids.size());
		for (GoldenCase goldenCase : cases) {
			assertFalse(goldenCase.question().isBlank());
			assertFalse(goldenCase.expectedSql().isBlank());
			assertFalse(goldenCase.difficulty().isBlank());
			assertFalse(goldenCase.tags().isEmpty());
		}
	}

	@Test
	void resultSetsMatchIgnoresColumnNamesRowOrderAndNumericScale() {
		ResultSetBO expected = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10")));
		ResultSetBO actual = rs(List.of("total"), List.of(row("total", "10.0")));
		assertTrue(EvaluationService.resultSetsMatch(expected, actual));

		ResultSetBO expectedMulti = rs(List.of("name", "qty"),
				List.of(row("name", "牛奶"), row("qty", "8"), row("name", "巧克力"), row("qty", "7")));
		ResultSetBO actualMulti = rs(List.of("product_name", "sales_total"), List.of(row("product_name", "巧克力"),
				row("sales_total", "7.00"), row("product_name", "牛奶"), row("sales_total", "8.0")));
		assertTrue(EvaluationService.resultSetsMatch(expectedMulti, actualMulti));

		ResultSetBO fewerRows = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "9")));
		assertFalse(EvaluationService.resultSetsMatch(expected, fewerRows));

		ResultSetBO differentValue = rs(List.of("total"), List.of(row("total", "11")));
		assertFalse(EvaluationService.resultSetsMatch(expected, differentValue));
	}

	@Test
	void resultSetsMatchChecksColumnCountEvenForEmptyResults() {
		ResultSetBO expected = rs(List.of("name"), List.of());
		assertTrue(EvaluationService.resultSetsMatch(expected, rs(List.of("product_name"), List.of())));
		assertFalse(EvaluationService.resultSetsMatch(expected, rs(List.of("id", "name"), List.of())));
		assertFalse(EvaluationService.resultSetsMatch(expected, rs(List.of(), List.of())));
	}

	@Test
	void resultSetsMatchRejectsExtraColumnsRatherThanRelaxingScores() {
		ResultSetBO expected = rs(List.of("name"), List.of(row("name", "咖啡机")));
		ResultSetBO actual = rs(List.of("id", "name"), List.of(Map.of("id", "4", "name", "咖啡机")));
		assertFalse(EvaluationService.resultSetsMatch(expected, actual));
	}

	@Test
	void resultSetsMatchRejectsErrorResults() {
		ResultSetBO error = ResultSetBO.builder().column(List.of()).data(List.of()).errorMsg("boom").build();
		ResultSetBO normal = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10")));
		assertFalse(EvaluationService.resultSetsMatch(error, normal));
		assertFalse(EvaluationService.resultSetsMatch(normal, error));
		assertFalse(EvaluationService.resultSetsMatch(null, normal));
	}

	@Test
	void normalizeValueStripsNumericScaleButKeepsText() {
		assertEquals("3088", EvaluationService.normalizeValue("3088.00"));
		assertEquals("3088", EvaluationService.normalizeValue("3088"));
		assertEquals("0", EvaluationService.normalizeValue("0.00"));
		assertEquals("2025-06-01", EvaluationService.normalizeValue("2025-06-01"));
		assertEquals("", EvaluationService.normalizeValue(null));
		assertEquals("alice", EvaluationService.normalizeValue(" alice "));
	}

	@Test
	void runComputesMetricsOverLimitedCases() throws Exception {
		ResultSetBO countResult = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10")));
		when(accessor.executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class)))
			.thenAnswer(invocation -> {
				DbQueryParameter param = invocation.getArgument(1);
				if (param.getSql().contains("bogus")) {
					throw new SQLException("Unknown column 'bogus'");
				}
				return countResult;
			});
		when(graphService.nl2sql(eq("订单总共有多少条？"), eq(String.valueOf(AGENT_ID))))
			.thenReturn("SELECT COUNT(*) FROM orders");
		when(graphService.nl2sql(eq("已完成的订单有多少条？"), eq(String.valueOf(AGENT_ID))))
			.thenThrow(new RuntimeException("LLM timeout"));
		when(graphService.nl2sql(eq("各订单状态分别有多少条订单？"), eq(String.valueOf(AGENT_ID)))).thenReturn("SELECT bogus");

		EvaluationReport report = evaluationService.run(AGENT_ID, 3);

		assertEquals(3, report.totalCases());
		assertEquals(2, report.generatedCount());
		assertEquals(1, report.validCount());
		assertEquals(1, report.exactMatchCount());
		assertEquals(0.3333, report.executionAccuracy());
		assertEquals(0.3333, report.validityRate());
		assertTrue(report.avgLatencyMs() >= 0);
		assertTrue(report.p95LatencyMs() >= 0);
		assertTrue(report.totalDurationMs() >= 0);
		assertEquals(3, report.cases().size());

		CaseResult first = report.cases().get(0);
		assertTrue(first.generated());
		assertTrue(first.valid());
		assertTrue(first.exactMatch());
		assertEquals("SELECT COUNT(*) FROM orders", first.generatedSql());
		assertEquals(1, first.expectedRows());
		assertEquals(1, first.generatedRows());

		CaseResult second = report.cases().get(1);
		assertFalse(second.generated());
		assertFalse(second.valid());
		assertFalse(second.exactMatch());
		assertTrue(second.errorMessage().contains("工作流执行失败"));

		CaseResult third = report.cases().get(2);
		assertTrue(third.generated());
		assertFalse(third.valid());
		assertFalse(third.exactMatch());
		assertTrue(third.errorMessage().contains("生成SQL执行失败"));

		verify(graphService, times(3)).nl2sql(anyString(), eq(String.valueOf(AGENT_ID)));
	}

	@Test
	void runTreatsBlankGenerationAsFailure() throws Exception {
		ResultSetBO countResult = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10")));
		when(accessor.executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class)))
			.thenReturn(countResult);
		when(graphService.nl2sql(anyString(), anyString())).thenReturn("   ");

		EvaluationReport report = evaluationService.run(AGENT_ID, 1);

		assertEquals(1, report.totalCases());
		assertEquals(0, report.generatedCount());
		assertEquals(0, report.validCount());
		assertEquals(0, report.exactMatchCount());
		assertEquals(0.0, report.executionAccuracy());
		assertTrue(report.cases().get(0).errorMessage().contains("未生成有效SQL"));
	}

	@Test
	void generatedButWrongResultsCountAsInaccurateNotInvalid() throws Exception {
		ResultSetBO expected = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10")));
		ResultSetBO wrong = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "9")));
		when(accessor.executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class)))
			.thenReturn(expected, wrong);
		when(graphService.nl2sql(anyString(), anyString())).thenReturn("SELECT COUNT(*) FROM orders");

		EvaluationReport report = evaluationService.run(AGENT_ID, 1);

		CaseResult only = report.cases().get(0);
		assertTrue(only.valid());
		assertFalse(only.exactMatch());
		assertEquals(1, report.validCount());
		assertEquals(0, report.exactMatchCount());
	}

	@Test
	void expectedSqlFailureLeadsToInaccurateCase() throws Exception {
		ResultSetBO fine = rs(List.of("COUNT(*)"), List.of(row("COUNT(*)", "10")));
		when(accessor.executeSqlAndReturnObject(any(DbConfigBO.class), any(DbQueryParameter.class)))
			.thenAnswer(invocation -> {
				DbQueryParameter param = invocation.getArgument(1);
				if (param.getSql().contains("expected_broken")) {
					throw new SQLException("Table doesn't exist");
				}
				return fine;
			});
		when(graphService.nl2sql(anyString(), anyString())).thenReturn("SELECT COUNT(*) FROM orders");

		List<GoldenCase> custom = List
			.of(new GoldenCase("x01", "测试题", "SELECT expected_broken FROM nothing", "easy", List.of("测试")));

		EvaluationReport report = evaluationService.runCases(custom, AGENT_ID);

		CaseResult only = report.cases().get(0);
		assertTrue(only.valid());
		assertFalse(only.exactMatch());
		assertTrue(only.errorMessage().contains("期望SQL执行失败"));
	}

}
