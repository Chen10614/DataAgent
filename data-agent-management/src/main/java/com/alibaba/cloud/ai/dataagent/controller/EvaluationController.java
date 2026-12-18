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

import com.alibaba.cloud.ai.dataagent.dto.evaluation.EvaluationReport;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.GoldenCase;
import com.alibaba.cloud.ai.dataagent.service.evaluation.EvaluationService;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationRequest.RetrievalDataset;
import com.alibaba.cloud.ai.dataagent.dto.evaluation.RetrievalEvaluationReport;
import com.alibaba.cloud.ai.dataagent.service.evaluation.RetrievalEvaluationService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import com.alibaba.cloud.ai.dataagent.vo.ApiResponse;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;

/**
 * Golden-set evaluation endpoints. A full run invokes the workflow once per case, so it
 * is synchronous and can take several minutes with a real LLM; use limit to smoke test.
 */
@Slf4j
@RestController
@AllArgsConstructor
@CrossOrigin(origins = "*")
@RequestMapping("/api/evaluation")
public class EvaluationController {

	private final EvaluationService evaluationService;

	private final RetrievalEvaluationService retrievalEvaluationService;

	@GetMapping("/retrieval/golden-set")
	public RetrievalDataset retrievalGoldenSet() {
		return retrievalEvaluationService.loadGoldenSet();
	}

	@PostMapping("/retrieval/run")
	public Mono<RetrievalEvaluationReport> runRetrieval(@Valid @RequestBody RetrievalEvaluationRequest request) {
		return Mono.fromCallable(() -> retrievalEvaluationService.run(request))
			.subscribeOn(Schedulers.boundedElastic());
	}

	@ExceptionHandler(ResponseStatusException.class)
	public ResponseEntity<ApiResponse<Object>> handleRequestError(ResponseStatusException exception) {
		return ResponseEntity.status(exception.getStatusCode()).body(ApiResponse.error(exception.getReason()));
	}

	@GetMapping("/golden-set")
	public List<GoldenCase> goldenSet() {
		return evaluationService.loadGoldenSet();
	}

	@PostMapping("/run")
	public Mono<EvaluationReport> run(@RequestParam("agentId") Long agentId,
			@RequestParam(value = "limit", required = false) Integer limit) {
		log.info("Evaluation run requested, agentId: {}, limit: {}", agentId, limit);
		return Mono.fromCallable(() -> evaluationService.run(agentId, limit)).subscribeOn(Schedulers.boundedElastic());
	}

}
