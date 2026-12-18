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
package com.alibaba.cloud.ai.dataagent.controller;

import com.alibaba.cloud.ai.dataagent.dto.evaluation.GoldenCase;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.RetrievalCase;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.Target;
import com.alibaba.cloud.ai.dataagent.mapper.AgentDatasourceMapper;
import com.alibaba.cloud.ai.dataagent.properties.DataAgentProperties;
import com.alibaba.cloud.ai.dataagent.service.evaluation.EvaluationService;
import com.alibaba.cloud.ai.dataagent.service.evaluation.RetrievalEvaluationService;
import com.alibaba.cloud.ai.dataagent.service.schema.SchemaService;
import com.alibaba.cloud.ai.dataagent.service.vectorstore.AgentVectorStoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class EvaluationControllerTest {

	private EvaluationService sqlEvaluation;

	private SchemaService schemaService;

	private AgentVectorStoreService vectorStoreService;

	private AgentDatasourceMapper datasourceMapper;

	private WebTestClient client;

	@BeforeEach
	void setUp() {
		sqlEvaluation = mock(EvaluationService.class);
		schemaService = mock(SchemaService.class);
		vectorStoreService = mock(AgentVectorStoreService.class);
		datasourceMapper = mock(AgentDatasourceMapper.class);
		RetrievalEvaluationService retrievalEvaluation = new RetrievalEvaluationService(schemaService,
				vectorStoreService, datasourceMapper, new DataAgentProperties());
		client = WebTestClient.bindToController(new EvaluationController(sqlEvaluation, retrievalEvaluation))
			.controllerAdvice(new GlobalExceptionHandler())
			.build();
	}

	@Test
	void returnsCandidateDatasetWithProvenance() {
		client.get()
			.uri("/api/evaluation/retrieval/golden-set")
			.exchange()
			.expectStatus()
			.isOk()
			.expectBody()
			.jsonPath("$.annotationStatus")
			.isEqualTo("candidate")
			.jsonPath("$.cases.length()")
			.isEqualTo(30)
			.jsonPath("$.cases[0].relevantIds[0]")
			.isEqualTo("orders");
		verifyNoInteractions(schemaService, vectorStoreService, datasourceMapper);
	}

	@Test
	void runsRetrievalAndSerializesScoresAndMissingTables() {
		when(datasourceMapper.selectActiveDatasourceIdByAgentId(1L)).thenReturn(2);
		when(schemaService.getTableDocumentsByDatasource(2, "用户订单"))
			.thenReturn(List.of(new Document("orders", Map.of("name", "orders"))));
		client.post().uri("/api/evaluation/retrieval/run").bodyValue(request(5)).exchange()
			.expectStatus().isOk().expectBody()
			.jsonPath("$.recallAtK").isEqualTo(0.5)
			.jsonPath("$.microRecallAtK").isEqualTo(0.5)
			.jsonPath("$.complete").isEqualTo(true)
			.jsonPath("$.idKind").isEqualTo("TABLE_NAME")
			.jsonPath("$.cases[0].missingIds[0]").isEqualTo("users");
		verifyNoInteractions(sqlEvaluation, vectorStoreService);
	}

	@Test
	void invalidTopKIsBadRequestEvenWithGlobalAdvice() {
		client.post()
			.uri("/api/evaluation/retrieval/run")
			.bodyValue(request(0))
			.exchange()
			.expectStatus()
			.isBadRequest();
		verifyNoInteractions(schemaService, vectorStoreService, datasourceMapper);
	}

	@Test
	void emptyLabelsAreBadRequestBeforeRetrieval() {
		RetrievalEvaluationRequest request = new RetrievalEvaluationRequest(1L, Target.SCHEMA_TABLE, 5,
				List.of(new RetrievalCase("q1", "用户订单", List.of())));
		client.post().uri("/api/evaluation/retrieval/run").bodyValue(request).exchange().expectStatus().isBadRequest();
		verifyNoInteractions(schemaService, vectorStoreService, datasourceMapper);
	}

	@Test
	void missingKnowledgeLabelsAndDatasourceAreBadRequest() {
		when(datasourceMapper.selectActiveDatasourceIdByAgentId(1L)).thenReturn(null);
		client.post().uri("/api/evaluation/retrieval/run")
			.bodyValue(new RetrievalEvaluationRequest(1L, Target.AGENT_KNOWLEDGE, 5, null))
			.exchange().expectStatus().isBadRequest();
		client.post().uri("/api/evaluation/retrieval/run").bodyValue(request(5))
			.exchange().expectStatus().isBadRequest();
		verifyNoInteractions(schemaService, vectorStoreService);
	}

	@Test
	void malformedTargetIsBadRequest() {
		client.post()
			.uri("/api/evaluation/retrieval/run")
			.contentType(MediaType.APPLICATION_JSON)
			.bodyValue("{\"agentId\":1,\"target\":\"UNKNOWN\",\"topK\":5}")
			.exchange()
			.expectStatus()
			.isBadRequest();
		verifyNoInteractions(schemaService, vectorStoreService, datasourceMapper);
	}

	@Test
	void defaultSchemaRunUsesAllThirtyCases() {
		when(datasourceMapper.selectActiveDatasourceIdByAgentId(1L)).thenReturn(2);
		when(schemaService.getTableDocumentsByDatasource(anyInt(), anyString())).thenReturn(List.of());
		client.post().uri("/api/evaluation/retrieval/run")
			.bodyValue(new RetrievalEvaluationRequest(1L, Target.SCHEMA_TABLE, 5, null))
			.exchange().expectStatus().isOk().expectBody()
			.jsonPath("$.totalCases").isEqualTo(30)
			.jsonPath("$.annotationSource").isEqualTo("product-db-schema-v2:candidate")
			.jsonPath("$.recallAtK").isEqualTo(0.0);
	}

	@Test
	void existingSqlEvaluationEndpointsRemainAvailable() {
		when(sqlEvaluation.loadGoldenSet()).thenReturn(List.of(
				new GoldenCase("e01", "订单数", "SELECT COUNT(*) FROM orders", "easy", List.of("聚合"))));
		client.get().uri("/api/evaluation/golden-set").exchange().expectStatus().isOk()
			.expectBody().jsonPath("$[0].expectedSql").isEqualTo("SELECT COUNT(*) FROM orders");
		client.post().uri("/api/evaluation/run?agentId=1&limit=2").exchange().expectStatus().isOk();
		verify(sqlEvaluation).run(1L, 2);
		verifyNoInteractions(schemaService, vectorStoreService, datasourceMapper);
	}

	@Test
	void sqlEvaluationRunsOutsideNonBlockingThreads() {
		when(sqlEvaluation.run(1L, 1)).thenAnswer(invocation -> {
			assertFalse(Schedulers.isInNonBlockingThread());
			assertEquals(Boolean.TRUE, Mono.just(true).hide().block());
			return null;
		});

		client.post().uri("/api/evaluation/run?agentId=1&limit=1").exchange().expectStatus().isOk();
		verify(sqlEvaluation).run(1L, 1);
	}

	@Test
	void retrievalEvaluationRunsOutsideNonBlockingThreads() {
		when(datasourceMapper.selectActiveDatasourceIdByAgentId(1L)).thenReturn(2);
		when(schemaService.getTableDocumentsByDatasource(2, "用户订单")).thenAnswer(invocation -> {
			assertFalse(Schedulers.isInNonBlockingThread());
			assertEquals(Boolean.TRUE, Mono.just(true).hide().block());
			return List.of();
		});

		client.post().uri("/api/evaluation/retrieval/run").bodyValue(request(5))
			.exchange().expectStatus().isOk();
		verify(schemaService).getTableDocumentsByDatasource(2, "用户订单");
	}

	private static RetrievalEvaluationRequest request(int topK) {
		return new RetrievalEvaluationRequest(1L, Target.SCHEMA_TABLE, topK,
				List.of(new RetrievalCase("q1", "用户订单", List.of("orders", "users"))));
	}

}
