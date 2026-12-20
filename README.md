# miku-rdb-select-java

A Java CLI for querying relational databases through JDBC. It writes the request, JSON Lines results, result-column metadata and completion status to a Git-ignored working directory.

This is an early implementation. Oracle is the first intended production target and has not yet been verified. The automated integration test uses H2.

## Build

Build with Maven and a JDK. The code targets Java 8 bytecode and has been tested on Java 17.

```sh
mvn test
mvn package
java -jar target/miku-rdb-select-0.4.6.jar --help
```

The JDBC driver is provided separately. Create a local configuration file, for example `miku-rdb-select-config-sv001.json` in the project root. Root-level files matching `miku-rdb-select-config-*.json` and `.miku-rdb-select-local.json` are ignored by this repository. Configuration files at other paths require their own Git exclusion. Each file describes one connection and is selected by `--config`. Relative configuration and driver JAR paths are resolved from the current working directory. Keep connection settings and credentials out of Git.

```json
{
  "id": "sv001",
  "displayName": "社内検証DB",
  "description": "受注データの動作確認用。読み取り専用。",
  "url": "jdbc:oracle:thin:@//localhost:1521/service",
  "driverClass": "oracle.jdbc.OracleDriver",
  "driverJar": "/path/to/ojdbc.jar",
  "user": "reader",
  "passwordEnv": "MIKU_RDB_PASSWORD",
  "queryTimeoutSeconds": 180
}
```

`id` is a stable identifier for the connection, `displayName` is its human-readable name, and `description` can explain its purpose or usage notes. These three fields are optional metadata; the CLI currently selects the configuration by file path and does not use the metadata to connect.

`queryTimeoutSeconds` is an optional 32-bit integer in seconds: omission defaults to 180, while zero or a negative value becomes 30. Non-integers and values above 1,073,741 seconds or outside the 32-bit integer range are rejected. The effective value determines the JDBC query, Oracle Thin read, and process watchdog timeouts.

`passwordEnv` names an environment variable. It is optional for drivers that do not require a password. Use a dedicated database account with read-only privileges restricted to approved objects. Review function execution privileges too.

## Query

Pass one JSON request encoded as UTF-8 through standard input or supply a UTF-8 JSON file via `--input`. Both input methods use the same encoding requirement.

```sh
java -jar target/miku-rdb-select-0.4.6.jar query \
  --project-root /path/to/project \
  --config miku-rdb-select-config-sv001.json \
  --input - <<'JSON'
{"sql":"SELECT order_id FROM orders WHERE customer_id = ?","parameters":[{"type":"INTEGER","value":42}],"metadata":{"database":true}}
JSON
```

Add `"metadata":{"database":true}` to the request to opt in to `-database-metadata.json`. Without that field, no database metadata lookup is performed.

The request object accepts only `sql`, `parameters`, and optional `metadata`. `sql` must be a non-empty string and `parameters` must be an array. Each parameter has exactly `type` and `value`. Integer parameters must fit their JDBC range, decimals are strings, and a typed `null` binds SQL NULL. Date and timestamp strings are passed to JDBC's value parsers. `metadata` must be an object containing only optional boolean `database`. Unknown fields and malformed JSON are rejected. The complete UTF-8 request is limited to 1 MiB.

Supported parameter types are `INTEGER`, `BIGINT`, `DECIMAL`, `VARCHAR`, `DATE`, and `TIMESTAMP`. Supply decimals as strings and use a typed `null` for SQL NULL. Dates use `YYYY-MM-DD`; timestamps use a local date and time such as `2026-12-19T12:30:00`. Duplicate result labels and unsupported result types are rejected. Oracle DATE results are retrieved with their time component, and TIMESTAMP results use the standard JDBC timestamp getter. Oracle-specific time-zone types and LOBs are not supported yet. Oracle JDBC behavior remains unverified against an actual database.

Each invocation uses the current Asia/Tokyo date and the first unused five-digit sequence under `workplace/YYYYMMDD/miku-rdb-query/`. The input and all possible output paths must be ignored and untracked in the target Git repository. Before putting sensitive data in any query, confirm the target repository's exclusion rules. Standard output returns a JSON object with absolute paths to the saved input and status, plus `rows` when the rows file exists, `metadata` when result metadata was written, `databaseMetadata` when requested metadata was written, and `connection` when a connection metadata snapshot was written. Read the status before using rows. A missing status means completion is unknown.

Result columns use JDBC type-specific getters. Character values become JSON strings, integer values and finite floating-point values become JSON numbers, booleans become JSON booleans, and SQL NULL becomes JSON null. DECIMAL and NUMERIC values are strings to preserve decimal precision. DATE, TIME and TIMESTAMP values are strings. Unsupported JDBC types, including LOBs, binary values and time-zone-aware columns, are rejected. Non-finite floating-point values are rejected.

`rows.jsonl` contains one object per row and no diagnostic output. The actual filenames use the input stem followed by `-rows.jsonl`, `-status.json`, and `-metadata.json`; when `metadata.database` is `true`, `-database-metadata.json` is also written. The CLI saves the configured `id`, `displayName`, and `description`, when present, and the effective `queryTimeoutSeconds`, `oracleReadTimeoutSeconds` (null for non-Oracle Thin connections), and `processTimeoutSeconds` in `-connection.json` and returns its absolute path as `connection` in the standard-output JSON object. This snapshot does not contain JDBC URLs, usernames, or credentials. Both `-connection.json` and `-status.json` are pretty-printed as multi-line JSON. `resultComplete` applies to the submitted SQL including any SQL row limit.

For a successful run with connection metadata and database metadata enabled, stdout has this shape. Paths are absolute and use the same run stem.

```json
{"input":"/project/workplace/20261219/miku-rdb-query/miku-rdb-query-20261219-00001.json","status":"/project/workplace/20261219/miku-rdb-query/miku-rdb-query-20261219-00001-status.json","rows":"/project/workplace/20261219/miku-rdb-query/miku-rdb-query-20261219-00001-rows.jsonl","metadata":"/project/workplace/20261219/miku-rdb-query/miku-rdb-query-20261219-00001-metadata.json","databaseMetadata":"/project/workplace/20261219/miku-rdb-query/miku-rdb-query-20261219-00001-database-metadata.json","connection":"/project/workplace/20261219/miku-rdb-query/miku-rdb-query-20261219-00001-connection.json"}
```

For the two-row example, `-rows.jsonl` contains one object per physical line.

```jsonl
{"ORDER_ID":101,"CUSTOMER_ID":42}
{"ORDER_ID":102,"CUSTOMER_ID":57}
```

The connection snapshot contains configured display metadata and effective timeout values.

```json
{
  "id" : "sv001",
  "displayName" : "Sales database",
  "description" : "Read-only reporting connection",
  "queryTimeoutSeconds" : 180,
  "oracleReadTimeoutSeconds" : 360,
  "processTimeoutSeconds" : 550
}
```

The examples in this document are illustrative. JDBC metadata values such as precision, remarks, generated-column flags, and even source names vary by driver. `bytesEmitted` is the exact UTF-8 byte count including line feeds for the example rows; with the compact JSON shown above it is 68.

## Result-column metadata

After a result set is opened, the CLI saves `-metadata.json` before reading rows. It can be available for a zero-row or incomplete result. Each result column is one JSON object on its own line. For example: `  {"index":1,"columnLabel":"ORDER_ID","columnName":"ORDER_ID","catalogName":null,"schemaName":null,"tableName":null,"columnType":4,"columnTypeName":"INTEGER","precision":32,"scale":0,"nullable":"no"}`. Metadata does not establish that the query completed. Check `status.json` for completion.

The object uses `schemaVersion: 2` and contains `queryId` and an ordered `columns` array. Each column records its one-based `index`, `columnLabel`, `columnName`, `catalogName`, `schemaName`, `tableName`, JDBC `columnType`, database `columnTypeName`, `precision`, `scale`, and `nullable` as `yes`, `no`, or `unknown`. The precision and scale are reported by the driver and may not represent useful values for every type. When the driver reports those operations unsupported, the corresponding field is JSON null. Metadata may reveal column names, schema names, table names, and database type information, so keep it in the same Git-ignored area as query results.

Complete example for a two-column query. The outer object is formatted across lines and every column object occupies one physical line.

```json
{
  "schemaVersion": 2,
  "queryId": "miku-rdb-query-20261219-00001",
  "columns": [
    {"index": 1, "columnLabel": "ORDER_ID", "columnName": "ORDER_ID", "catalogName": null, "schemaName": "SALES", "tableName": "ORDERS", "columnType": 4, "columnTypeName": "INTEGER", "precision": 32, "scale": 0, "nullable": "no"},
    {"index": 2, "columnLabel": "CUSTOMER_ID", "columnName": "CUSTOMER_ID", "catalogName": null, "schemaName": "SALES", "tableName": "ORDERS", "columnType": 4, "columnTypeName": "INTEGER", "precision": 32, "scale": 0, "nullable": "yes"}
  ]
}
```

When requested, `-database-metadata.json` contains one entry for each result column, using `DatabaseMetaData.getColumns()` fields. Output keys are camelCase forms of the JDBC column names: `tableCatalog`, `tableSchema`, `tableName`, `columnName`, `dataType`, `typeName`, `columnSize`, `decimalDigits`, `nullable`, `remarks`, `columnDef`, `ordinalPosition`, `isAutoIncrement`, and `isGeneratedColumn`, plus `resultColumnIndex` and `sourceStatus`. The result index is one-based. Text and numeric source values unavailable from the driver are JSON null. Each column object is one physical JSON line. `sourceStatus` is `matched` when exactly one source column was identified, `not_found` when no exact source match exists, `ambiguous` when multiple matches exist, and `unavailable` when the driver cannot provide source names or the lookup fails. Unmatched columns contain only `resultColumnIndex` and `sourceStatus`. Expressions are not guessed. For Oracle, this request enables `remarksReporting` to include comments; this can make metadata lookup slower.

```json
{
  "schemaVersion": 1,
  "queryId": "miku-rdb-query-20261219-00001",
  "columns": [
    {"resultColumnIndex": 1, "tableCatalog": null, "tableSchema": "SALES", "tableName": "ORDERS", "columnName": "ORDER_ID", "dataType": 4, "typeName": "INTEGER", "columnSize": 32, "decimalDigits": 0, "nullable": "no", "remarks": "Order identifier", "columnDef": null, "ordinalPosition": 1, "isAutoIncrement": "NO", "isGeneratedColumn": "NO", "sourceStatus": "matched"},
    {"resultColumnIndex": 2, "tableCatalog": null, "tableSchema": "SALES", "tableName": "ORDERS", "columnName": "CUSTOMER_ID", "dataType": 4, "typeName": "INTEGER", "columnSize": 32, "decimalDigits": 0, "nullable": "yes", "remarks": null, "columnDef": null, "ordinalPosition": 2, "isAutoIncrement": "NO", "isGeneratedColumn": "NO", "sourceStatus": "matched"}
  ]
}
```

The two output paths share the same `queryId`; each `columns` entry remains on one line in the saved file.

## Limits and safety

The CLI uses a forward-only, read-only `ResultSet` and requests a JDBC fetch size of 100 rows. Fetch size is a driver hint, not a memory or result-size limit; drivers may interpret or ignore it. The CLI sets JDBC query timeout to the configured effective value (180 seconds by default) and limits emitted output to 10,000 rows and 64 MiB of UTF-8 JSONL, counting line breaks. A row is emitted in full or not at all. It checks for another row to distinguish an exact row limit from a truncated result. When either output limit is reached, it requests statement cancellation and closes the `ResultSet`.

The CLI performs no SQL syntax or SELECT validation in this version. Send one SELECT per request. Database permissions are the access control boundary. The CLI uses `PreparedStatement` and `executeQuery()`, which alone do not guarantee read-only behavior. Restrict privileges and avoid side-effecting functions.

The CLI sets JDBC transaction isolation to `Connection.TRANSACTION_READ_COMMITTED` and disables auto-commit for each connection. After result processing, including successful queries, it rolls back the transaction rather than committing query-side effects. A driver that does not support this isolation level will fail the query. The effective query timeout is applied with `PreparedStatement.setQueryTimeout` to query execution. JDBC does not provide this CLI a portable deadline for driver connection, metadata calls, cancellation, rollback, or resource close. A driver may block in those operations, so the JDBC timeout alone does not bound the full process runtime.

For Oracle JDBC Thin URLs (`jdbc:oracle:thin:`), the CLI also sets the connection property `oracle.jdbc.ReadTimeout` to twice the JDBC query timeout (360,000 milliseconds, or 360 seconds, by default), without a compile-time Oracle driver dependency. This bounds an individual socket read wait, not total query or process duration. The driver may report a read timeout as an SQL error rather than `timeout`; behavior and cleanup remain subject to Oracle driver and database validation. This setting does not apply to Oracle OCI or other JDBC drivers.

The `query` process also has a last-resort deadline of three times the JDBC query timeout plus 10 seconds (550 seconds by default), measured from query command startup through shutdown. The default deadline applies until the configuration is read, after which the configured deadline is measured from the original startup time. On expiry a watchdog forcibly halts the JVM with exit code 7. Cleanup, rollback, status updates, and stdout path output may not finish; a `running` status or missing status means completion is unknown. Forced process termination does not prove that server-side work stopped. This deadline applies to all JDBC drivers and does not guarantee exact timing under JVM or operating-system stalls.

Fetch and cancellation behavior depends on the JDBC driver. On a row or byte limit, cancellation is best-effort; closing the cursor stops further application reads but does not establish that server-side work has stopped. A timeout likewise does not establish that server-side work has stopped. A single very large value can be materialized by the JDBC driver before the JSONL byte limit is evaluated. The CLI does not coordinate concurrent processes. Agents should execute queries sequentially and avoid automatic retries after timeouts.

Status values include `running`, `success`, `rejected`, `row_limit`, `byte_limit`, `timeout`, `sql_error`, and `internal_error`. A `running` status is created before JDBC work and replaced from a temporary file at processing-stage checkpoints and every 100 emitted rows; replacement is atomic when the filesystem supports it. If the CLI is still running, or was interrupted before its final update, `running` means completion is unknown; it is not safe to treat the rows as complete. A status file contains `schemaVersion`, `queryId`, `phase`, `subStatus`, `status`, `resultComplete`, `rowsEmitted`, and `bytesEmitted`. `subStatus` identifies the current operation, such as `connecting`, `executing_query`, `fetching_first_row`, `fetching_rows`, `closing_result_set`, `closing_statement`, `rolling_back`, or `closing_connection`; if execution stalls, it remains at the last operation entered. The first `ResultSet.next()` call uses `fetching_first_row`; the second and later calls use `fetching_rows`. This shows whether the initial fetch is stalled. Row and byte counts are checkpointed every 100 emitted rows. Leaving the fetch loop records `fetch_complete` or `fetch_limit_reached` before JDBC resources are closed. Successful and output-limit terminal statuses use `finished`; failures retain the last operation reached. On failures after reservation it also contains `diagnosticCode`. JDBC exceptions add `sqlState` (JSON null when the driver supplies none) and `vendorCode`, including 0 when that is the driver's code. `phase` is the last processing stage reached: `connect`, `prepare`, `execute`, `metadata`, `fetch`, or `complete`. It remains `complete` after a successful query even when a row or byte limit made `resultComplete` false. Diagnostic codes are `JDBC_TIMEOUT`, `JDBC_ERROR`, `INVALID_REQUEST`, and `INTERNAL_ERROR`. The tool's SQLState values are `MKR01` for duplicate result labels, `MKR02` for an unsupported Oracle time-zone type, and `MKR03` for an unsupported JDBC result type. Other SQLState and vendorCode values are supplied by the driver. Raw exception messages, SQL text, and credentials are omitted.

Successful status example:

```json
{
  "schemaVersion" : 1,
  "queryId" : "miku-rdb-query-20261219-00001",
  "phase" : "complete",
  "subStatus" : "finished",
  "status" : "success",
  "resultComplete" : true,
  "rowsEmitted" : 2,
  "bytesEmitted" : 68
}
```

Failure status example for a duplicate result label:

```json
{
  "schemaVersion" : 1,
  "queryId" : "miku-rdb-query-20261219-00002",
  "phase" : "metadata",
  "subStatus" : "validating_result_columns",
  "status" : "sql_error",
  "resultComplete" : false,
  "diagnosticCode" : "JDBC_ERROR",
  "sqlState" : "MKR01",
  "vendorCode" : 0,
  "rowsEmitted" : 0,
  "bytesEmitted" : 0
}
```

Exit codes are 0 for complete results, 2 for rejected input, 3 for an output limit, 4 for timeout, 5 for SQL errors, 6 for internal or file errors, and 7 for the process watchdog deadline. Failures before the request file is reserved have no status or stdout path object. If status writing fails after reservation, the CLI prints `Cannot write status` and returns 6 without the path object. Other post-reservation query failures still return the path object when status writing succeeds.

Oracle-specific plans and Resource Manager integration are not implemented. See [TODO.md](TODO.md) for remaining work and test coverage.

## Repository operation

`workplace/` is local scratch space and only `workplace/.gitkeep` is tracked. Maven `target/`, bytecode, local settings and `.codex/skills/` are ignored.

## GitHub Releases

Publish a GitHub Release with a `vMAJOR.MINOR.PATCH` tag matching the version in `pom.xml` to run the `Release` workflow. It checks out the tag, runs `mvn --batch-mode --no-transfer-progress verify`, checks both JARs and the executable's `--version` output, and attaches the executable shaded JAR and the source JAR to the Release. Create and publish the Release and its tag through GitHub.

To retry an incomplete upload, run the `Release` workflow manually from the default branch and provide the existing Release's tag. The workflow uploads missing JARs, skips matching existing assets, and stops if an existing asset differs from the newly built file.

## License

[Apache License 2.0](LICENSE)
