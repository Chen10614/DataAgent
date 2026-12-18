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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class SqlSafetyValidatorTest {

	@Test
	void allowsPlainSelect() {
		assertNull(SqlSafetyValidator.validate("SELECT * FROM orders"));
		assertNull(SqlSafetyValidator.validate("select id, name from products where price > 100"));
		assertNull(SqlSafetyValidator.validate("  SELECT COUNT(*) FROM orders;  "));
	}

	@Test
	void allowsJoinsAggregationsAndCte() {
		assertNull(SqlSafetyValidator.validate("""
				SELECT c.name, SUM(oi.quantity * oi.unit_price)
				FROM order_items oi
				JOIN products p ON oi.product_id = p.id
				JOIN product_categories pc ON pc.product_id = p.id
				JOIN categories c ON c.id = pc.category_id
				GROUP BY c.id, c.name
				ORDER BY 2 DESC
				"""));
		assertNull(SqlSafetyValidator.validate("""
				WITH daily AS (SELECT DATE(order_date) d, COUNT(*) c FROM orders GROUP BY DATE(order_date))
				SELECT * FROM daily WHERE c > 1
				"""));
	}

	@Test
	void blocksWriteAndDdlStatements() {
		assertNotNull(SqlSafetyValidator.validate("DELETE FROM orders WHERE id = 1"));
		assertNotNull(SqlSafetyValidator.validate("UPDATE products SET price = 1 WHERE id = 1"));
		assertNotNull(SqlSafetyValidator.validate("INSERT INTO users(username) VALUES('hacker')"));
		assertNotNull(SqlSafetyValidator.validate("DROP TABLE orders"));
		assertNotNull(SqlSafetyValidator.validate("TRUNCATE TABLE orders"));
		assertNotNull(SqlSafetyValidator.validate("ALTER TABLE users ADD COLUMN hacked INT"));
		assertNotNull(SqlSafetyValidator.validate("CREATE TABLE t(id INT)"));
		assertNotNull(SqlSafetyValidator.validate("GRANT ALL ON *.* TO 'x'@'%'"));
		assertNotNull(SqlSafetyValidator.validate("CALL some_procedure()"));
	}

	@Test
	void blocksMultiStatement() {
		assertNotNull(SqlSafetyValidator.validate("SELECT 1; DROP TABLE orders"));
		assertNotNull(SqlSafetyValidator.validate("SELECT 1;SELECT 2"));
	}

	@Test
	void blocksFileWriteAndLockingRead() {
		assertNotNull(SqlSafetyValidator.validate("SELECT * FROM users INTO OUTFILE '/tmp/data'"));
		assertNotNull(SqlSafetyValidator.validate("SELECT * FROM users INTO DUMPFILE '/tmp/data'"));
		assertNotNull(SqlSafetyValidator.validate("SELECT * FROM orders WHERE user_id = 1 FOR UPDATE"));
		assertNotNull(SqlSafetyValidator.validate("SELECT * FROM orders FOR SHARE"));
	}

	@Test
	void blocksSystemSchemaAccess() {
		assertNotNull(SqlSafetyValidator.validate("SELECT * FROM mysql.user"));
	}

	@Test
	void blocksBlankInput() {
		assertNotNull(SqlSafetyValidator.validate(null));
		assertNotNull(SqlSafetyValidator.validate("   "));
	}

	@Test
	void fallbackBlocksUnparseableNonSelect() {
		assertNotNull(SqlSafetyValidator.validate("DESCRIBE mysql.user"));
		assertNotNull(SqlSafetyValidator.validate("SHUTDOWN;"));
	}

	@Test
	void allowsSemicolonInsideStringLiteral() {
		assertNull(SqlSafetyValidator.validate("SELECT * FROM users WHERE username = 'a;b'"));
	}

	@Test
	void violationMessageIsNotEmpty() {
		assertEquals("仅允许SELECT查询语句", SqlSafetyValidator.validate("DELETE FROM orders WHERE id = 1"));
	}

}
