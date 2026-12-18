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
package com.alibaba.cloud.ai.dataagent.util;

import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.Select;

import java.util.regex.Pattern;

/**
 * Read-only safety gateway for LLM-generated SQL.
 *
 * <p>
 * Validates that a SQL statement is a single read-only SELECT before it reaches the
 * database, blocking write/DDL operations, file writes, locking reads and access to
 * the MySQL privilege schema. Pattern-based checks run first so that dangerous
 * constructs are caught even when the parser cannot handle a dialect variant; if the
 * statement cannot be parsed at all, it falls back to a conservative keyword check
 * instead of silently passing through.
 */
@Slf4j
public final class SqlSafetyValidator {

	private static final Pattern MULTI_STATEMENT = Pattern.compile(";\\s*\\S");

	private static final Pattern FILE_WRITE = Pattern.compile("(?i)\\bINTO\\s+(OUTFILE|DUMPFILE)\\b");

	private static final Pattern LOCKING_READ = Pattern.compile("(?i)\\bFOR\\s+(UPDATE|SHARE)\\b");

	private static final Pattern SYSTEM_SCHEMA = Pattern.compile("(?i)\\bmysql\\s*\\.");

	private static final Pattern SELECT_LEADING = Pattern.compile("(?is)^\\s*(SELECT|WITH|\\()");

	private static final Pattern WRITE_KEYWORD = Pattern.compile(
			"(?i)\\b(INSERT|UPDATE|DELETE|MERGE|REPLACE|UPSERT|DROP|ALTER|CREATE|TRUNCATE|RENAME|GRANT|REVOKE"
					+ "|CALL|EXEC|EXECUTE|EXECUTE\\s+IMMEDIATE|USE|SET|LOCK|UNLOCK|LOAD|HANDLER|KILL|SHUTDOWN"
					+ "|PREPARE|PURGE|RESET|OPTIMIZE|ANALYZE|CHECKSUM|FLUSH|DO)\\b");

	private SqlSafetyValidator() {
	}

	/**
	 * @param sql candidate SQL
	 * @return null if the statement is an allowed read-only query, otherwise a violation
	 * reason
	 */
	public static String validate(String sql) {
		if (sql == null || sql.isBlank()) {
			return "SQL语句为空";
		}
		String stripped = stripComments(sql);

		if (FILE_WRITE.matcher(stripped).find()) {
			return "禁止使用SELECT ... INTO OUTFILE/DUMPFILE";
		}
		if (LOCKING_READ.matcher(stripped).find()) {
			return "禁止使用FOR UPDATE/FOR SHARE锁定读";
		}
		if (SYSTEM_SCHEMA.matcher(stripped).find()) {
			return "禁止访问mysql系统库";
		}

		try {
			Statements statements = CCJSqlParserUtil.parseStatements(stripped);
			if (statements.size() > 1) {
				return "仅允许单条SQL语句";
			}
			Statement statement = statements.get(0);
			if (!(statement instanceof Select)) {
				return "仅允许SELECT查询语句";
			}
			return null;
		}
		catch (Exception e) {
			log.debug("JSqlParser could not parse SQL, falling back to keyword check: {}", stripped);
			if (!SELECT_LEADING.matcher(stripped).lookingAt()) {
				return "无法解析的SQL，且不是以SELECT开头的查询";
			}
			if (MULTI_STATEMENT.matcher(stripped).find()) {
				return "仅允许单条SQL语句";
			}
			java.util.regex.Matcher matcher = WRITE_KEYWORD.matcher(stripped);
			if (matcher.find()) {
				return "无法解析的SQL中检测到写操作关键字: " + matcher.group(1);
			}
			return null;
		}
	}

	private static String stripComments(String sql) {
		String noBlockComments = sql.replaceAll("(?s)/\\*.*?\\*/", " ");
		String noLineComments = noBlockComments.replaceAll("(?m)--.*$", " ").replaceAll("(?m)#.*$", " ");
		return noLineComments.trim();
	}

}
