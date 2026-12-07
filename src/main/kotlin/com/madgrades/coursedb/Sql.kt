package com.madgrades.coursedb

import java.sql.Connection
import java.sql.ResultSet

internal fun Connection.execute(vararg sql: String) =
  createStatement().use { s -> sql.forEach { s.execute(it) } }

internal fun Connection.query(sql: String, row: (ResultSet) -> Unit) =
  createStatement().use { s -> s.executeQuery(sql).use { r -> while (r.next()) row(r) } }

internal fun <T> Connection.batch(sql: String, items: List<T>, values: (T) -> List<Any?>) =
  prepareStatement(sql).use { s ->
    for (item in items) {
      values(item).forEachIndexed { i, v -> s.setObject(i + 1, v) }
      s.addBatch()
    }
    s.executeBatch()
  }
