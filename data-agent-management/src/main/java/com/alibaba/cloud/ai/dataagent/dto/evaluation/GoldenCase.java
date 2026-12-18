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
 * A single golden evaluation case: a natural language question paired with the
 * reference SQL whose result set defines the correct answer.
 *
 * @param id unique case id
 * @param question natural language query
 * @param expectedSql reference SQL executed against the same datasource
 * @param difficulty easy / medium / hard
 * @param tags capability tags for filtering and analysis
 */
public record GoldenCase(String id, String question, String expectedSql, String difficulty, List<String> tags) {

}
