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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.alibaba.cloud.ai.dataagent.constant.DocumentMetadataConstant;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.GoldenCase;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationReport;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationReport.RetrievalCaseResult;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.RetrievalCase;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.RetrievalDataset;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.Target;
import com.alibaba.cloud.ai.dataagent.mapper.AgentDatasourceMapper;
import com.alibaba.cloud.ai.dataagent.properties.DataAgentProperties;
import com.alibaba.cloud.ai.dataagent.service.schema.SchemaService;
import com.alibaba.cloud.ai.dataagent.service.vectorstore.AgentVectorStoreService;
import com.alibaba.cloud.ai.dataagent.util.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;

@ExtendWith(MockitoExtension.class)
class RetrievalEvaluationServiceTest {

	private static final Long AGENT_ID = 7L;

	private static final Integer DATASOURCE_ID = 41;

	@Mock
	private SchemaService schemaService;

	@Mock
	private AgentVectorStoreService vectorStoreService;

	@Mock
	private AgentDatasourceMapper agentDatasourceMapper;

	private DataAgentProperties properties;

	private RetrievalEvaluationService evaluationService;

	@BeforeEach
	void setUp() {
		properties = new DataAgentProperties();
		properties.getVectorStore().setTableTopkLimit(6);
		evaluationService = new RetrievalEvaluationService(schemaService, vectorStoreService, agentDatasourceMapper,
				properties);
	}

	@Test
	void runComputesDifferentMacroAndMicroRecallAndPerCaseMatches() {
		activateDatasource();
		RetrievalCase first = item("one", "orders");
		RetrievalCase second = item("two", "users", "products", "categories");
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, first.query()))
			.thenReturn(List.of(table("orders")));
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, second.query()))
			.thenReturn(List.of(table("users"), table("orders")));

		RetrievalEvaluationReport report = evaluationService.run(request(Target.SCHEMA_TABLE, 2, first, second));

		assertEquals(0.6667, report.recallAtK());
		assertEquals(0.5, report.microRecallAtK());
		assertEquals(2, report.totalCases());
		assertEquals(0, report.failedCases());
		assertTrue(report.complete());
		RetrievalCaseResult firstResult = report.cases().get(0);
		assertEquals(first.id(), firstResult.id());
		assertEquals(first.query(), firstResult.query());
		assertEquals(first.relevantIds(), firstResult.relevantIds());
		assertEquals(List.of("orders"), firstResult.retrievedIds());
		assertEquals(List.of("orders"), firstResult.matchedIds());
		assertTrue(firstResult.missingIds().isEmpty());
		assertEquals(1.0, firstResult.recallAtK());
		RetrievalCaseResult secondResult = report.cases().get(1);
		assertEquals(List.of("users", "orders"), secondResult.retrievedIds());
		assertEquals(List.of("users"), secondResult.matchedIds());
		assertEquals(List.of("products", "categories"), secondResult.missingIds());
		assertEquals(0.3333, secondResult.recallAtK());
		assertTrue(
				report.cases().stream().allMatch(result -> result.errorMessage() == null && result.latencyMs() >= 0));
		assertTrue(report.avgLatencyMs() >= 0);
		assertTrue(report.totalDurationMs() >= 0);
	}

	@Test
	void runTruncatesBeforeDeduplicatingWithoutBackfillingHitsBeyondK() {
		activateDatasource();
		RetrievalCase item = item("duplicate-results", "orders", "users");
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, item.query()))
			.thenReturn(List.of(table("orders"), table("orders"), table("users")));

		RetrievalEvaluationReport report = evaluationService.run(request(Target.SCHEMA_TABLE, 2, item));

		RetrievalCaseResult result = report.cases().get(0);
		assertEquals(List.of("orders", "orders"), result.retrievedIds());
		assertEquals(List.of("orders"), result.matchedIds());
		assertEquals(List.of("users"), result.missingIds());
		assertEquals(0.5, result.recallAtK());
		assertEquals(0.5, report.recallAtK());
		assertEquals(0.5, report.microRecallAtK());
		assertTrue(report.complete());
	}

	@Test
	void runTreatsEmptyRetrievalAsZeroRecallNotFailure() {
		activateDatasource();
		RetrievalCase item = item("empty", "orders", "users");
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, item.query())).thenReturn(List.of());

		RetrievalEvaluationReport report = evaluationService.run(request(Target.SCHEMA_TABLE, 2, item));

		RetrievalCaseResult result = report.cases().get(0);
		assertTrue(result.retrievedIds().isEmpty());
		assertTrue(result.matchedIds().isEmpty());
		assertEquals(item.relevantIds(), result.missingIds());
		assertEquals(0.0, result.recallAtK());
		assertNull(result.errorMessage());
		assertEquals(0.0, report.recallAtK());
		assertEquals(0.0, report.microRecallAtK());
		assertEquals(0, report.failedCases());
		assertTrue(report.complete());
	}

	@Test
	void runCountsFailedCasesAsZeroAndContinuesEvaluating() {
		activateDatasource();
		RetrievalCase failed = item("failed", "users", "products", "categories");
		RetrievalCase successful = item("successful", "orders");
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, failed.query()))
			.thenThrow(new IllegalStateException("private backend detail"));
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, successful.query()))
			.thenReturn(List.of(table("orders")));

		RetrievalEvaluationReport report = evaluationService.run(request(Target.SCHEMA_TABLE, 2, failed, successful));

		assertEquals(2, report.totalCases());
		assertEquals(1, report.failedCases());
		assertFalse(report.complete());
		assertEquals(0.5, report.recallAtK());
		assertEquals(0.25, report.microRecallAtK());
		RetrievalCaseResult result = report.cases().get(0);
		assertEquals(0.0, result.recallAtK());
		assertTrue(result.retrievedIds().isEmpty());
		assertTrue(result.matchedIds().isEmpty());
		assertEquals(failed.relevantIds(), result.missingIds());
		assertNotNull(result.errorMessage());
		assertTrue(result.errorMessage().contains("IllegalStateException"));
		assertFalse(result.errorMessage().contains("private backend detail"));
		assertEquals(1.0, report.cases().get(1).recallAtK());
		assertNull(report.cases().get(1).errorMessage());
		verify(schemaService).getTableDocumentsByDatasource(DATASOURCE_ID, successful.query());
	}

	@Test
	void businessTermsUseFiveArgumentRetrievalAndScoreDocumentIds() {
		assertKnowledgeRetrieval(Target.BUSINESS_TERM, DocumentMetadataConstant.BUSINESS_TERM,
				DocumentMetadataConstant.DB_BUSINESS_TERM_ID, 0.67, true);
	}

	@Test
	void agentKnowledgeUsesFiveArgumentRetrievalAndScoresDocumentIds() {
		assertKnowledgeRetrieval(Target.AGENT_KNOWLEDGE, DocumentMetadataConstant.AGENT_KNOWLEDGE,
				DocumentMetadataConstant.DB_AGENT_KNOWLEDGE_ID, 0.73, false);
	}

	@Test
	void schemaDelegatesUnchangedQueryAndPreservesResultOrderAndConfiguration() {
		activateDatasource();
		properties.getVectorStore().setEnableHybridSearch(true);
		properties.getVectorStore().setTableSimilarityThreshold(0.21);
		properties.getVectorStore().setDefaultSimilarityThreshold(0.67);
		RetrievalCase item = new RetrievalCase("schema", "  original query  ", List.of("orders"));
		List<Document> documents = new ArrayList<>(List.of(table("users"), table("orders")));
		List<Document> original = List.copyOf(documents);
		when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, item.query())).thenReturn(documents);

		RetrievalEvaluationReport report = evaluationService.run(request(Target.SCHEMA_TABLE, 1, item));

		verify(agentDatasourceMapper).selectActiveDatasourceIdByAgentId(AGENT_ID);
		verify(schemaService).getTableDocumentsByDatasource(DATASOURCE_ID, "  original query  ");
		verifyNoMoreInteractions(agentDatasourceMapper, schemaService);
		verifyNoInteractions(vectorStoreService);
		assertEquals(original, documents);
		assertEquals(List.of("users"), report.cases().get(0).retrievedIds());
		assertEquals(List.of("orders"), report.cases().get(0).missingIds());
		assertEquals(0.0, report.recallAtK());
		assertEquals(AGENT_ID, report.agentId());
		assertEquals(DATASOURCE_ID, report.datasourceId());
		assertEquals(Target.SCHEMA_TABLE, report.target());
		assertEquals(1, report.topK());
		assertEquals("TABLE_NAME", report.idKind());
		assertEquals("RETRIEVAL_ONLY_WITHOUT_QUERY_REWRITE", report.evaluationScope());
		assertEquals("caller-supplied-unverified", report.annotationSource());
		assertNull(report.similarityThreshold());
		assertFalse(report.hybridSearchConfigured());
		assertEquals(6, properties.getVectorStore().getTableTopkLimit());
		assertEquals(0.21, properties.getVectorStore().getTableSimilarityThreshold());
		assertEquals(0.67, properties.getVectorStore().getDefaultSimilarityThreshold());
		assertTrue(properties.getVectorStore().isEnableHybridSearch());
	}

	@Test
	void schemaRejectsMissingActiveDatasource() {
		when(agentDatasourceMapper.selectActiveDatasourceIdByAgentId(AGENT_ID)).thenReturn(null);
		assertBadRequest(request(Target.SCHEMA_TABLE, 2, item("one", "orders")));

		verify(agentDatasourceMapper).selectActiveDatasourceIdByAgentId(AGENT_ID);
		verifyNoInteractions(schemaService, vectorStoreService);
	}

	@Test
	void schemaRejectsKAboveConfiguredLimitBeforeRetrieval() {
		assertBadRequest(request(Target.SCHEMA_TABLE, 7, item("one", "orders")));

		assertEquals(6, properties.getVectorStore().getTableTopkLimit());
		verifyNoInteractions(agentDatasourceMapper, schemaService, vectorStoreService);
	}

	@Test
	void knowledgeRejectsMissingCallerAnnotationsForBothTargets() {
		for (Target target : List.of(Target.BUSINESS_TERM, Target.AGENT_KNOWLEDGE)) {
			assertBadRequest(new RetrievalEvaluationRequest(AGENT_ID, target, 2, null));
		}

		verifyNoInteractions(agentDatasourceMapper, schemaService, vectorStoreService);
	}

	@Test
	void runRejectsDuplicateCaseIdsIncludingWhitespaceVariants() {
		for (String duplicate : List.of("same", " same ")) {
			assertBadRequest(request(Target.SCHEMA_TABLE, 2, item("same", "orders"), item(duplicate, "users")));
		}

		verifyNoInteractions(agentDatasourceMapper, schemaService, vectorStoreService);
	}

	@Test
	void runRejectsEmptyCasesAndDuplicateOrEmptyRelevantAnnotations() {
		assertBadRequest(request(Target.SCHEMA_TABLE, 2));
		List<List<String>> invalidLabels = List.of(List.of(), List.of(""), List.of(" \t "), List.of("orders", "orders"),
				List.of("orders", " orders "));
		for (List<String> labels : invalidLabels) {
			assertBadRequest(request(Target.SCHEMA_TABLE, 2, new RetrievalCase("invalid", "query", labels)));
		}

		verifyNoInteractions(agentDatasourceMapper, schemaService, vectorStoreService);
	}

	@Test
	void schemaMarksMissingOrBlankTableNameMetadataAsFailedWithoutPartialCredit() {
		activateDatasource();
		RetrievalCase item = item("missing-name", "orders");
		List<Document> invalidDocuments = List.of(new Document("orders", "table", Map.of()),
				new Document("orders", "table", Map.of(DocumentMetadataConstant.NAME, " \t ")));
		for (Document invalid : invalidDocuments) {
			when(schemaService.getTableDocumentsByDatasource(DATASOURCE_ID, item.query()))
				.thenReturn(List.of(table("orders"), invalid));

			RetrievalEvaluationReport report = evaluationService.run(request(Target.SCHEMA_TABLE, 2, item));

			assertEquals(1, report.failedCases());
			assertFalse(report.complete());
			assertEquals(0.0, report.recallAtK());
			assertEquals(0.0, report.microRecallAtK());
			RetrievalCaseResult result = report.cases().get(0);
			assertTrue(result.retrievedIds().isEmpty());
			assertTrue(result.matchedIds().isEmpty());
			assertEquals(List.of("orders"), result.missingIds());
			assertEquals(0.0, result.recallAtK());
			assertNotNull(result.errorMessage());
			assertTrue(result.errorMessage().contains("IllegalStateException"));
		}
	}

	@Test
	void loadGoldenSetMatchesExistingThirtyQuestionsAndCandidateTableLabels() throws Exception {
		RetrievalDataset dataset = evaluationService.loadGoldenSet();
		List<GoldenCase> goldenCases;
		try (InputStream in = getClass().getClassLoader()
			.getResourceAsStream("evaluation/golden-set-product-db.json")) {
			assertNotNull(in);
			goldenCases = JsonUtil.getObjectMapper().readValue(in, new TypeReference<List<GoldenCase>>() {
			});
		}

		assertEquals("product-db-schema-v2", dataset.datasetId());
		assertEquals("candidate", dataset.annotationStatus());
		assertFalse(dataset.annotationBasis().isBlank());
		assertEquals(30, dataset.cases().size());
		assertEquals(30, goldenCases.size());
		assertEquals(goldenCases.stream().map(GoldenCase::id).toList(),
				dataset.cases().stream().map(RetrievalCase::id).toList());
		assertEquals(goldenCases.stream().map(GoldenCase::question).toList(),
				dataset.cases().stream().map(RetrievalCase::query).toList());
		assertEquals(30, dataset.cases().stream().map(RetrievalCase::id).distinct().count());
		assertEquals(6, dataset.tableUniverse().size());
		assertEquals(Set.of("users", "products", "orders", "order_items", "categories", "product_categories"),
				Set.copyOf(dataset.tableUniverse()));
		for (RetrievalCase item : dataset.cases()) {
			assertFalse(item.id().isBlank());
			assertFalse(item.query().isBlank());
			assertFalse(item.relevantIds().isEmpty());
			assertEquals(item.relevantIds().size(), Set.copyOf(item.relevantIds()).size());
			assertTrue(dataset.tableUniverse().containsAll(item.relevantIds()), item.id());
		}
		Map<String, List<String>> labels = dataset.cases()
			.stream()
			.collect(Collectors.toMap(RetrievalCase::id, RetrievalCase::relevantIds));
		assertEquals(Set.of("order_items", "product_categories", "categories"), Set.copyOf(labels.get("e16")));
		assertEquals(Set.of("orders", "order_items", "product_categories", "categories"),
				Set.copyOf(labels.get("e28")));
		assertEquals(Set.of("users", "orders", "order_items", "product_categories", "categories"),
				Set.copyOf(labels.get("e29")));
		assertEquals(Set.of("orders", "order_items"), Set.copyOf(labels.get("e30")));
		verifyNoInteractions(agentDatasourceMapper, schemaService, vectorStoreService);
	}

	@Test
	void schemaUsesDefaultDatasetAndReportsCandidateAnnotationSource() {
		activateDatasource();
		RetrievalDataset dataset = evaluationService.loadGoldenSet();
		when(schemaService.getTableDocumentsByDatasource(eq(DATASOURCE_ID), anyString()))
			.thenReturn(dataset.tableUniverse().stream().map(RetrievalEvaluationServiceTest::table).toList());

		RetrievalEvaluationReport report = evaluationService
			.run(new RetrievalEvaluationRequest(AGENT_ID, Target.SCHEMA_TABLE, 6, null));

		assertEquals(30, report.totalCases());
		assertEquals(30, report.cases().size());
		assertEquals(0, report.failedCases());
		assertTrue(report.complete());
		assertEquals(1.0, report.recallAtK());
		assertEquals(1.0, report.microRecallAtK());
		assertEquals("product-db-schema-v2:candidate", report.annotationSource());
		assertTrue(report.warnings().contains(dataset.annotationBasis()));
		verify(agentDatasourceMapper).selectActiveDatasourceIdByAgentId(AGENT_ID);
		verify(schemaService, times(30)).getTableDocumentsByDatasource(eq(DATASOURCE_ID), anyString());
		verifyNoInteractions(vectorStoreService);
	}

	@Test
	void beanValidationRejectsInvalidAgentAndKAndAcceptsBoundaries() {
		try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
			Validator validator = factory.getValidator();
			for (Long agentId : Arrays.asList(null, -1L, 0L)) {
				assertInvalid(validator, new RetrievalEvaluationRequest(agentId, Target.SCHEMA_TABLE, 2, null),
						"agentId");
			}
			for (Integer topK : Arrays.asList(null, 0, 101)) {
				assertInvalid(validator, new RetrievalEvaluationRequest(AGENT_ID, Target.SCHEMA_TABLE, topK, null),
						"topK");
			}
			assertInvalid(validator, new RetrievalEvaluationRequest(AGENT_ID, null, 2, null), "target");
			for (int topK : List.of(1, 100)) {
				assertTrue(validator.validate(new RetrievalEvaluationRequest(AGENT_ID, Target.SCHEMA_TABLE, topK, null))
					.isEmpty());
			}
		}
	}

	@Test
	void beanValidationRejectsEmptyCasesAndNullCaseElements() {
		try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
			Validator validator = factory.getValidator();
			assertTrue(validator.validate(request(Target.SCHEMA_TABLE, 2, item("valid", "orders"))).isEmpty());
			assertInvalid(validator, request(Target.SCHEMA_TABLE, 2), "cases");
			assertInvalid(validator,
					new RetrievalEvaluationRequest(AGENT_ID, Target.SCHEMA_TABLE, 2, Collections.singletonList(null)),
					"cases[0]");
		}
	}

	@Test
	void beanValidationRejectsBlankQueriesAndMissingOrBlankLabels() {
		try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
			Validator validator = factory.getValidator();
			for (String query : Arrays.asList(null, "", " \t ")) {
				assertInvalid(validator,
						request(Target.SCHEMA_TABLE, 2, new RetrievalCase("invalid", query, List.of("orders"))),
						"cases[0].query");
			}
			assertInvalid(validator, request(Target.SCHEMA_TABLE, 2, new RetrievalCase("invalid", "query", null)),
					"cases[0].relevantIds");
			List<List<String>> invalidLabels = List.of(List.of(), List.of(""), List.of(" \t "),
					Collections.singletonList(null));
			for (List<String> labels : invalidLabels) {
				assertInvalid(validator, request(Target.SCHEMA_TABLE, 2, new RetrievalCase("invalid", "query", labels)),
						"cases[0].relevantIds");
			}
		}
	}

	private void assertKnowledgeRetrieval(Target target, String type, String metadataKey, double threshold,
			boolean hybrid) {
		properties.getVectorStore().setDefaultSimilarityThreshold(threshold);
		properties.getVectorStore().setEnableHybridSearch(hybrid);
		properties.getVectorStore().setTableTopkLimit(1);
		Map<String, Object> metadata = Map.of(metadataKey, "record-7", DocumentMetadataConstant.NAME, "not-a-chunk-id");
		RetrievalCase item = item("knowledge", "chunk-1", "chunk-2", "record-7");
		when(vectorStoreService.getDocumentsForAgent(AGENT_ID.toString(), item.query(), type, 2, threshold))
			.thenReturn(List.of(new Document("chunk-1", "first chunk", metadata),
					new Document("chunk-other", "another chunk", metadata),
					new Document("chunk-2", "outside K", metadata)));

		RetrievalEvaluationReport report = evaluationService.run(request(target, 2, item));

		verify(vectorStoreService).getDocumentsForAgent(AGENT_ID.toString(), item.query(), type, 2, threshold);
		verifyNoMoreInteractions(vectorStoreService);
		verifyNoInteractions(schemaService, agentDatasourceMapper);
		assertEquals(AGENT_ID, report.agentId());
		assertEquals(target, report.target());
		assertEquals(2, report.topK());
		assertNull(report.datasourceId());
		assertEquals("DOCUMENT_ID", report.idKind());
		assertEquals("caller-supplied-unverified", report.annotationSource());
		assertEquals(threshold, report.similarityThreshold().doubleValue());
		assertEquals(hybrid, report.hybridSearchConfigured());
		assertEquals(0, report.failedCases());
		assertTrue(report.complete());
		assertEquals(0.3333, report.recallAtK());
		assertEquals(0.3333, report.microRecallAtK());
		RetrievalCaseResult result = report.cases().get(0);
		assertEquals(List.of("chunk-1", "chunk-other"), result.retrievedIds());
		assertEquals(List.of("chunk-1"), result.matchedIds());
		assertEquals(List.of("chunk-2", "record-7"), result.missingIds());
		assertNull(result.errorMessage());
	}

	private void activateDatasource() {
		when(agentDatasourceMapper.selectActiveDatasourceIdByAgentId(AGENT_ID)).thenReturn(DATASOURCE_ID);
	}

	private void assertBadRequest(RetrievalEvaluationRequest request) {
		ResponseStatusException exception = assertThrows(ResponseStatusException.class,
				() -> evaluationService.run(request));
		assertEquals(HttpStatus.BAD_REQUEST, exception.getStatusCode());
	}

	private static void assertInvalid(Validator validator, RetrievalEvaluationRequest request, String property) {
		assertTrue(
				validator.validate(request)
					.stream()
					.anyMatch(violation -> violation.getPropertyPath().toString().startsWith(property)),
				"Expected constraint violation at " + property);
	}

	private static RetrievalCase item(String id, String... relevantIds) {
		return new RetrievalCase(id, "query-" + id, List.of(relevantIds));
	}

	private static RetrievalEvaluationRequest request(Target target, int topK, RetrievalCase... cases) {
		return new RetrievalEvaluationRequest(AGENT_ID, target, topK, List.of(cases));
	}

	private static Document table(String name) {
		return new Document("document-" + name, "table", Map.of(DocumentMetadataConstant.NAME, name));
	}

}
