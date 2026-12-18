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

import com.alibaba.cloud.ai.dataagent.constant.DocumentMetadataConstant;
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
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@AllArgsConstructor
public class RetrievalEvaluationService {

	private static final String DATASET_RESOURCE = "evaluation/schema-retrieval-product-db.json";

	private final SchemaService schemaService;

	private final AgentVectorStoreService vectorStoreService;

	private final AgentDatasourceMapper agentDatasourceMapper;

	private final DataAgentProperties properties;

	public RetrievalDataset loadGoldenSet() {
		try (InputStream in = getClass().getClassLoader().getResourceAsStream(DATASET_RESOURCE)) {
			if (in == null) {
				throw new IllegalStateException("Retrieval dataset not found: " + DATASET_RESOURCE);
			}
			return JsonUtil.getObjectMapper().readValue(in, RetrievalDataset.class);
		}
		catch (IOException e) {
			throw new IllegalStateException("Failed to load retrieval dataset", e);
		}
	}

	public RetrievalEvaluationReport run(RetrievalEvaluationRequest request) {
		long start = System.nanoTime();
		boolean schema = request.target() == Target.SCHEMA_TABLE;
		List<String> warnings = new ArrayList<>();
		warnings.add("仅评测给定查询的检索服务，不执行查询重写、SQL生成或SQL查询，不代表完整工作流效果。");
		warnings.add("recallAtK为逐题召回率的平均值；microRecallAtK为总命中数/总相关项数；失败题按0计入且complete=false。");
		List<RetrievalCase> cases = request.cases();
		String annotationSource = "caller-supplied-unverified";
		if (cases == null) {
			if (!schema) {
				throw badRequest("知识召回必须提供cases，relevantIds为实际相关片段的Document ID，不能使用知识主记录ID。");
			}
			RetrievalDataset dataset = loadGoldenSet();
			cases = dataset.cases();
			annotationSource = dataset.datasetId() + ":" + dataset.annotationStatus();
			warnings.add(dataset.annotationBasis());
			warnings.add("内置标注仅适用于product_db的6张示例表；K覆盖全库时高召回率不能证明排序或混合检索更好。");
		}
		else {
			warnings.add("使用调用方提供的相关性标注，评测程序不自动保证标注正确或完整。");
		}
		validateCases(cases);

		Integer datasourceId = null;
		Double threshold = null;
		if (schema) {
			int configuredTopK = properties.getVectorStore().getTableTopkLimit();
			if (request.topK() > configuredTopK) {
				throw badRequest("topK不能超过当前表召回上限 " + configuredTopK + "，否则无法评测真实Top-K结果。");
			}
			datasourceId = agentDatasourceMapper.selectActiveDatasourceIdByAgentId(request.agentId());
			if (datasourceId == null) {
				throw badRequest("该智能体没有激活的数据源。");
			}
			warnings.add("复用当前表召回返回顺序并截取前K项；现有实现仅按元数据过滤，未使用输入query做相关性排序。");
		}
		else {
			threshold = properties.getVectorStore().getDefaultSimilarityThreshold();
			warnings.add("知识以Document ID按片段计分；索引重建后需核对标注ID，不把命中同一文档的任意片段视为全部命中。");
			warnings.add("topK传入现有知识检索服务，沿用当前阈值及召回开关；hybridSearchConfigured只表示配置开关，不证明两路检索均成功。");
		}

		List<RetrievalCaseResult> results = new ArrayList<>();
		for (RetrievalCase item : cases) {
			results.add(runCase(request, item, datasourceId, threshold));
		}
		int failed = (int) results.stream().filter(item -> item.errorMessage() != null).count();
		long matched = results.stream().mapToLong(item -> item.matchedIds().size()).sum();
		long relevant = results.stream().mapToLong(item -> item.relevantIds().size()).sum();
		double recall = results.stream()
			.mapToDouble(item -> (double) item.matchedIds().size() / item.relevantIds().size())
			.average()
			.orElseThrow();
		double latency = results.stream().mapToLong(RetrievalCaseResult::latencyMs).average().orElseThrow();
		return new RetrievalEvaluationReport(request.agentId(), datasourceId, request.target(), request.topK(),
				"RETRIEVAL_ONLY_WITHOUT_QUERY_REWRITE", schema ? "TABLE_NAME" : "DOCUMENT_ID", annotationSource,
				threshold, !schema && properties.getVectorStore().isEnableHybridSearch(), results.size(), failed,
				failed == 0, round(recall), round((double) matched / relevant), round(latency), elapsedMs(start),
				List.copyOf(warnings), List.copyOf(results));
	}

	private RetrievalCaseResult runCase(RetrievalEvaluationRequest request, RetrievalCase item, Integer datasourceId,
			Double threshold) {
		long start = System.nanoTime();
		List<String> relevant = item.relevantIds().stream().map(String::trim).toList();
		List<String> retrieved = List.of();
		String error = null;
		try {
			List<Document> documents;
			if (request.target() == Target.SCHEMA_TABLE) {
				documents = schemaService.getTableDocumentsByDatasource(datasourceId, item.query());
			}
			else {
				String type = request.target() == Target.BUSINESS_TERM ? DocumentMetadataConstant.BUSINESS_TERM
						: DocumentMetadataConstant.AGENT_KNOWLEDGE;
				documents = vectorStoreService.getDocumentsForAgent(request.agentId().toString(), item.query(), type,
						request.topK(), threshold);
			}
			// Duplicates still occupy retrieval slots; they must not pull hits from
			// beyond K.
			retrieved = documents.stream()
				.limit(request.topK())
				.map(document -> documentId(document, request.target()))
				.toList();
		}
		catch (Exception e) {
			log.warn("Retrieval evaluation case {} failed for agent {}", item.id(), request.agentId(), e);
			error = "检索失败: " + e.getClass().getSimpleName();
		}
		Set<String> retrievedSet = new HashSet<>(retrieved);
		List<String> matched = relevant.stream().filter(retrievedSet::contains).toList();
		List<String> missing = relevant.stream().filter(id -> !retrievedSet.contains(id)).toList();
		return new RetrievalCaseResult(item.id(), item.query(), relevant, retrieved, matched, missing,
				round((double) matched.size() / relevant.size()), elapsedMs(start), error);
	}

	private static String documentId(Document document, Target target) {
		Object id = target == Target.SCHEMA_TABLE ? document.getMetadata().get(DocumentMetadataConstant.NAME)
				: document.getId();
		if (id == null || id.toString().isBlank()) {
			throw new IllegalStateException("Retrieved document has no evaluation identifier");
		}
		return id.toString().trim();
	}

	private static void validateCases(List<RetrievalCase> cases) {
		if (cases.isEmpty()) {
			throw badRequest("评测集不能为空。");
		}
		Set<String> ids = new HashSet<>();
		for (RetrievalCase item : cases) {
			if (!ids.add(item.id().trim())) {
				throw badRequest("评测题ID重复: " + item.id());
			}
			List<String> relevant = item.relevantIds().stream().map(String::trim).toList();
			if (relevant.isEmpty() || relevant.stream().anyMatch(String::isBlank)
					|| new HashSet<>(relevant).size() != relevant.size()) {
				throw badRequest("相关项标注不能为空或重复: " + item.id());
			}
		}
	}

	private static ResponseStatusException badRequest(String message) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
	}

	private static double round(double value) {
		return Math.round(value * 10000.0) / 10000.0;
	}

	private static long elapsedMs(long start) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
	}

}
