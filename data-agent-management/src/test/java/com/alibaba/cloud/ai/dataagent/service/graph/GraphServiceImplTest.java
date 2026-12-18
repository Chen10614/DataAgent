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
package com.alibaba.cloud.ai.dataagent.service.graph;

import com.alibaba.cloud.ai.dataagent.dto.GraphRequest;
import com.alibaba.cloud.ai.dataagent.service.graph.Context.MultiTurnContextManager;
import com.alibaba.cloud.ai.dataagent.service.langfuse.LangfuseService;
import com.alibaba.cloud.ai.dataagent.vo.GraphNodeResponse;
import com.alibaba.cloud.ai.graph.CompiledGraph;
import com.alibaba.cloud.ai.graph.KeyStrategy;
import com.alibaba.cloud.ai.graph.OverAllState;
import com.alibaba.cloud.ai.graph.RunnableConfig;
import com.alibaba.cloud.ai.graph.StateGraph;
import com.alibaba.cloud.ai.graph.action.AsyncNodeActionWithConfig;
import com.alibaba.cloud.ai.graph.checkpoint.savers.MemorySaver;
import com.alibaba.cloud.ai.graph.exception.GraphRunnerException;
import com.alibaba.cloud.ai.graph.exception.GraphStateException;
import io.opentelemetry.api.trace.Span;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.alibaba.cloud.ai.dataagent.constant.Constant.*;
import static com.alibaba.cloud.ai.graph.StateGraph.END;
import static com.alibaba.cloud.ai.graph.StateGraph.START;
import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GraphServiceImplTest {

	@Mock
	private CompiledGraph compiledGraph;

	@Mock
	private CompiledGraph nl2sqlGraph;

	@Mock
	private MultiTurnContextManager multiTurnContextManager;

	@Mock
	private LangfuseService langfuseReporter;

	@Mock
	private Span mockSpan;

	private GraphServiceImpl graphService;

	private ExecutorService executor;

	@BeforeEach
	void setUp() throws Exception {
		executor = Executors.newFixedThreadPool(2);

		StateGraph mockStateGraph = mock(StateGraph.class);
		when(mockStateGraph.compile(any())).thenReturn(compiledGraph, nl2sqlGraph);

		graphService = new GraphServiceImpl(mockStateGraph, executor, multiTurnContextManager, langfuseReporter);

		setField(graphService, "compiledGraph", compiledGraph);

		when(langfuseReporter.startLLMSpan(anyString(), any())).thenReturn(mockSpan);
		when(mockSpan.isRecording()).thenReturn(true);
		when(multiTurnContextManager.buildContext(anyString())).thenReturn("(无)");
	}

	@AfterEach
	void tearDown() throws InterruptedException {
		executor.shutdownNow();
		assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
	}

	private void setField(Object target, String fieldName, Object value) throws Exception {
		Field field = target.getClass().getDeclaredField(fieldName);
		field.setAccessible(true);
		field.set(target, value);
	}

	@Test
	void nl2sql_validQuery_returnsResult() throws GraphRunnerException {
		OverAllState mockState = mock(OverAllState.class);
		when(mockState.value(eq("SQL_GENERATE_OUTPUT"), eq(""))).thenReturn("SELECT * FROM users");
		when(nl2sqlGraph.invoke(anyMap(), any(RunnableConfig.class))).thenReturn(Optional.of(mockState));

		String result = graphService.nl2sql("show all users", "1");

		assertEquals("SELECT * FROM users", result);
		verify(nl2sqlGraph).invoke(anyMap(), any(RunnableConfig.class));
		verifyNoInteractions(compiledGraph);
	}

	@Test
	void nl2sql_emptyResult_returnsEmptyString() throws GraphRunnerException {
		OverAllState mockState = mock(OverAllState.class);
		when(mockState.value(eq("SQL_GENERATE_OUTPUT"), eq(""))).thenReturn("");
		when(nl2sqlGraph.invoke(anyMap(), any(RunnableConfig.class))).thenReturn(Optional.of(mockState));

		String result = graphService.nl2sql("invalid query", "1");

		assertEquals("", result);
	}

	@Test
	void graphStreamProcess_newProcess_setsThreadIdIfMissing() {
		GraphRequest request = GraphRequest.builder().agentId("1").query("test query").build();

		Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink = Sinks.many().multicast().onBackpressureBuffer();

		when(compiledGraph.stream(anyMap(), any(RunnableConfig.class))).thenReturn(Flux.empty());

		graphService.graphStreamProcess(sink, request);

		assertNotNull(request.getThreadId());
		assertFalse(request.getThreadId().isEmpty());
	}

	@Test
	void graphStreamProcess_withThreadId_usesExistingThreadId() {
		GraphRequest request = GraphRequest.builder()
			.agentId("1")
			.threadId("existing-thread")
			.query("test query")
			.build();

		Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink = Sinks.many().multicast().onBackpressureBuffer();

		when(compiledGraph.stream(anyMap(), any(RunnableConfig.class))).thenReturn(Flux.empty());

		graphService.graphStreamProcess(sink, request);

		assertEquals("existing-thread", request.getThreadId());
	}

	@Test
	void stopStreamProcessing_nullThreadId_doesNothing() {
		assertDoesNotThrow(() -> graphService.stopStreamProcessing(null));
		assertDoesNotThrow(() -> graphService.stopStreamProcessing(""));
	}

	@Test
	void stopStreamProcessing_unknownThread_doesNothing() {
		assertDoesNotThrow(() -> graphService.stopStreamProcessing("unknown-thread"));
		verify(multiTurnContextManager).discardPending("unknown-thread");
	}

	@Test
	void stopStreamProcessing_existingThread_cleansUp() {
		GraphRequest request = GraphRequest.builder()
			.agentId("1")
			.threadId("thread-to-stop")
			.query("test query")
			.build();

		Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink = Sinks.many().multicast().onBackpressureBuffer();
		when(compiledGraph.stream(anyMap(), any(RunnableConfig.class))).thenReturn(Flux.never());

		graphService.graphStreamProcess(sink, request);

		try {
			Thread.sleep(100);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}

		graphService.stopStreamProcessing("thread-to-stop");
		verify(multiTurnContextManager).discardPending("thread-to-stop");
	}

	@Test
	void nl2sql_graphRunnerException_throwsException() {
		when(nl2sqlGraph.invoke(anyMap(), any(RunnableConfig.class)))
			.thenThrow(new RuntimeException("Graph execution failed"));

		assertThrows(RuntimeException.class, () -> graphService.nl2sql("test", "1"));
	}

	@Test
	void nl2sql_emptyOptional_returnsEmpty() throws GraphRunnerException {
		when(nl2sqlGraph.invoke(anyMap(), any(RunnableConfig.class))).thenReturn(Optional.empty());

		assertThrows(Exception.class, () -> graphService.nl2sql("test", "1"));
	}

	@Test
	void nl2sql_realGraph_earlyEndDoesNotReuseSql() throws Exception {
		GraphServiceImpl service = createRealGraphService();
		CompiledGraph defaultGraph = getCompiledGraph(service, "nl2sqlGraph").stateGraph.compile();

		// 对照旧调用方式：真实默认 Saver 会在无 threadId 时恢复上一题的 SQL。
		assertInstanceOf(MemorySaver.class, defaultGraph.compileConfig.checkpointSaver().orElseThrow());
		assertEquals("SELECT '1:e10'",
				defaultGraph.invoke(queryInput("e10", "1"), RunnableConfig.builder().build())
					.orElseThrow()
					.value(SQL_GENERATE_OUTPUT, ""));
		assertEquals("SELECT '1:e10'",
				defaultGraph.invoke(queryInput("early-end", "1"), RunnableConfig.builder().build())
					.orElseThrow()
					.value(SQL_GENERATE_OUTPUT, ""));

		assertEquals("SELECT '1:e10'", service.nl2sql("e10", "1"));
		assertEquals("", service.nl2sql("early-end", "1"));
	}

	@Test
	void nl2sql_realGraph_differentAgentsAreIsolated() throws Exception {
		GraphServiceImpl service = createRealGraphService();

		assertEquals("SELECT '1:e10'", service.nl2sql("e10", "1"));
		assertEquals("", service.nl2sql("early-end", "2"));
		assertEquals("SELECT '2:e11'", service.nl2sql("e11", "2"));
		assertEquals("", service.nl2sql("early-end", "1"));
	}

	@Test
	void nl2sql_realGraph_failureDoesNotContaminateNextCall() throws Exception {
		GraphServiceImpl service = createRealGraphService();

		Exception failure = assertThrows(Exception.class, () -> service.nl2sql("fail-after-sql", "1"));
		Throwable cause = failure;
		while (cause.getCause() != null) {
			cause = cause.getCause();
		}
		assertInstanceOf(IllegalStateException.class, cause);
		assertEquals("Simulated failure after SQL generation", cause.getMessage());
		assertEquals("", service.nl2sql("early-end", "1"));
		assertEquals("SELECT '1:recovered'", service.nl2sql("recovered", "1"));
		assertEquals("", service.nl2sql("early-end", "2"));
	}

	@Test
	void realGraphs_onlyStreamRetainsCheckpointsAndHumanInterrupt() throws Exception {
		GraphServiceImpl service = createRealGraphService();
		CompiledGraph streamGraph = getCompiledGraph(service, "compiledGraph");
		CompiledGraph independentGraph = getCompiledGraph(service, "nl2sqlGraph");

		assertNotSame(streamGraph, independentGraph);
		assertSame(streamGraph.stateGraph, independentGraph.stateGraph);
		assertInstanceOf(MemorySaver.class, streamGraph.compileConfig.checkpointSaver().orElseThrow());
		assertEquals(Set.of(HUMAN_FEEDBACK_NODE), streamGraph.compileConfig.interruptsBefore());
		assertTrue(independentGraph.compileConfig.checkpointSaver().isEmpty());
		assertTrue(independentGraph.compileConfig.interruptsBefore().isEmpty());
		assertTrue(independentGraph.compileConfig.interruptsAfter().isEmpty());

		RunnableConfig streamConfig = RunnableConfig.builder().threadId("stream-thread").build();
		assertEquals("",
				streamGraph.invoke(queryInput("e10", "1"), streamConfig).orElseThrow().value(SQL_GENERATE_OUTPUT, ""));
		assertTrue(streamGraph.compileConfig.checkpointSaver().orElseThrow().get(streamConfig).isPresent());
		// SQL 在人工反馈节点之后生成，独立调用必须通过该节点而不是暂停。
		assertEquals("SELECT '1:e10'", service.nl2sql("e10", "1"));
	}

	@Test
	void nl2sql_realGraph_assignsUniqueUuidThreadIds() throws Exception {
		List<String> threadIds = new CopyOnWriteArrayList<>();
		GraphServiceImpl service = createRealGraphService((state, config) -> {
			threadIds.add(config.threadId().orElseThrow());
			return CompletableFuture.completedFuture(Map.of());
		});

		assertEquals("SELECT '1:e10'", service.nl2sql("e10", "1"));
		assertEquals("", service.nl2sql("early-end", "1"));
		assertEquals("", service.nl2sql("early-end", "2"));
		assertEquals(3, threadIds.size());
		assertEquals(3, new HashSet<>(threadIds).size());
		threadIds.forEach(threadId -> assertEquals(threadId, UUID.fromString(threadId).toString()));
	}

	@Test
	void nl2sql_realGraph_concurrentCallsAreIsolated() throws Exception {
		CountDownLatch entered = new CountDownLatch(2);
		CompletableFuture<Map<String, Object>> release = new CompletableFuture<>();
		GraphServiceImpl service = createRealGraphService((state, config) -> {
			entered.countDown();
			return release;
		});
		Future<String> first = executor.submit(() -> service.nl2sql("e10", "1"));
		Future<String> second = executor.submit(() -> service.nl2sql("e11", "2"));
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS), "Both invocations must enter before either continues");
		}
		finally {
			release.complete(Map.of());
		}

		assertEquals("SELECT '1:e10'", first.get(5, TimeUnit.SECONDS));
		assertEquals("SELECT '2:e11'", second.get(5, TimeUnit.SECONDS));
		assertEquals("", service.nl2sql("early-end", "1"));
		assertEquals("", service.nl2sql("early-end", "2"));
	}

	private GraphServiceImpl createRealGraphService() throws GraphStateException {
		return createRealGraphService((state, config) -> CompletableFuture.completedFuture(Map.of()));
	}

	private GraphServiceImpl createRealGraphService(AsyncNodeActionWithConfig entryAction) throws GraphStateException {
		StateGraph stateGraph = new StateGraph(() -> new HashMap<>(Map.of(INPUT_KEY, KeyStrategy.REPLACE, AGENT_ID,
				KeyStrategy.REPLACE, IS_ONLY_NL2SQL, KeyStrategy.REPLACE, SQL_GENERATE_OUTPUT, KeyStrategy.REPLACE)))
			.addNode("entry", entryAction)
			.addNode(HUMAN_FEEDBACK_NODE, node_async(state -> Map.of()))
			.addNode(SQL_GENERATE_NODE,
					node_async(state -> Map.of(SQL_GENERATE_OUTPUT,
							"SELECT '" + state.value(AGENT_ID, "") + ":" + state.value(INPUT_KEY, "") + "'")))
			.addNode("finish", node_async(state -> {
				if ("fail-after-sql".equals(state.value(INPUT_KEY, ""))) {
					throw new IllegalStateException("Simulated failure after SQL generation");
				}
				return Map.of();
			}))
			.addEdge(START, "entry")
			.addConditionalEdges("entry",
					edge_async(state -> "early-end".equals(state.value(INPUT_KEY, "")) ? END : HUMAN_FEEDBACK_NODE),
					Map.of(END, END, HUMAN_FEEDBACK_NODE, HUMAN_FEEDBACK_NODE))
			.addEdge(HUMAN_FEEDBACK_NODE, SQL_GENERATE_NODE)
			.addEdge(SQL_GENERATE_NODE, "finish")
			.addEdge("finish", END);
		return new GraphServiceImpl(stateGraph, executor, multiTurnContextManager, langfuseReporter);
	}

	private Map<String, Object> queryInput(String query, String agentId) {
		return Map.of(IS_ONLY_NL2SQL, true, INPUT_KEY, query, AGENT_ID, agentId);
	}

	private CompiledGraph getCompiledGraph(GraphServiceImpl service, String fieldName) throws Exception {
		Field field = GraphServiceImpl.class.getDeclaredField(fieldName);
		field.setAccessible(true);
		return (CompiledGraph) field.get(service);
	}

}
