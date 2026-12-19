# miku-rdb-select-java

A Java CLI for querying relational databases through JDBC. It writes the request, JSON Lines results, result-column metadata and completion status to a Git-ignored working directory.

This is an early implementation. Oracle is the first intended production target and has not yet been verified. The automated integration test uses H2.

## Build

Build with Maven and a JDK. The code targets Java 8 bytecode and has been tested on Java 17.

```sh
mvn test
mvn package
java -jar target/miku-rdb-select-0.4.1.jar --help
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
  "passwordEnv": "MIKU_RDB_PASSWORD"
}
```

`id` is a stable identifier for the connection, `displayName` is its human-readable name, and `description` can explain its purpose or usage notes. These three fields are optional metadata; the CLI currently selects the configuration by file path and does not use the metadata to connect.

`passwordEnv` names an environment variable. It is optional for drivers that do not require a password. Use a dedicated database account with read-only privileges restricted to approved objects. Review function execution privileges too.

## Query

Pass one UTF-8 JSON request through standard input or supply a file path via `--input`.

```sh
java -jar target/miku-rdb-select-0.4.1.jar query \
  --project-root /path/to/project \
  --config miku-rdb-select-config-sv001.json \
  --input - <<'JSON'
{"sql":"SELECT order_id FROM orders WHERE customer_id = ?","parameters":[{"type":"INTEGER","value":42}],"metadata":{"database":true}}
JSON
```

Add `"metadata":{"database":true}` to the request to opt in to `-database-metadata.json`. Without that field, no database metadata lookup is performed.

Supported parameter types are `INTEGER`, `BIGINT`, `DECIMAL`, `VARCHAR`, `DATE`, and `TIMESTAMP`. Supply decimals as strings and use a typed `null` for SQL NULL. Dates use `YYYY-MM-DD`; timestamps use a local date and time such as `2026-12-19T12:30:00`. Duplicate result labels and unsupported result types are rejected. Oracle DATE results are retrieved with their time component, and TIMESTAMP results use the standard JDBC timestamp getter. Oracle-specific time-zone types and LOBs are not supported yet. Oracle JDBC behavior remains unverified against an actual database.

Each invocation uses a new date and sequence under `workplace/YYYYMMDD/miku-rdb-query/`. The input and output paths must be ignored and untracked in the target Git repository. Before putting sensitive data in any query, confirm the target repository's exclusion rules. Standard output returns a JSON object with absolute paths to the saved input, status and, when present, rows, result metadata, database metadata, and connection metadata. Read the status before using rows. A missing status means completion is unknown.

Result columns use JDBC type-specific getters. Character values become JSON strings, integer values and finite floating-point values become JSON numbers, booleans become JSON booleans, and SQL NULL becomes JSON null. DECIMAL and NUMERIC values are strings to preserve decimal precision. DATE, TIME and TIMESTAMP values are strings. Unsupported JDBC types, including LOBs, binary values and time-zone-aware columns, are rejected. Non-finite floating-point values are rejected.

`rows.jsonl` contains one object per row and no diagnostic output. The actual filenames use the input stem followed by `-rows.jsonl`, `-status.json`, and `-metadata.json`; when `metadata.database` is `true`, `-database-metadata.json` is also written. When the connection config contains any of `id`, `displayName`, or `description`, the CLI also saves those fields in `-connection.json` and returns its absolute path as `connection` in the standard-output JSON object. This snapshot does not contain JDBC URLs, usernames, or credentials. Both `-connection.json` and `-status.json` are pretty-printed as multi-line JSON. `resultComplete` applies to the submitted SQL including any SQL row limit.

## Result-column metadata

After a result set is opened, the CLI saves `-metadata.json` before reading rows. It can be available for a zero-row or incomplete result. Each result column is one JSON object on its own line. For example: `  {"index":1,"columnLabel":"ORDER_ID","columnName":"ORDER_ID","catalogName":null,"schemaName":null,"tableName":null,"columnType":4,"columnTypeName":"INTEGER","precision":32,"scale":0,"nullable":"no"}`. Metadata does not establish that the query completed. Check `status.json` for completion.

The object uses `schemaVersion: 2` and contains `queryId` and an ordered `columns` array. Each column records its one-based `index`, `columnLabel`, `columnName`, `catalogName`, `schemaName`, `tableName`, JDBC `columnType`, database `columnTypeName`, `precision`, `scale`, and `nullable` as `yes`, `no`, or `unknown`. The precision and scale are reported by the driver and may not represent useful values for every type. When the driver reports those operations unsupported, the corresponding field is JSON null. Metadata may reveal column names, schema names, table names, and database type information, so keep it in the same Git-ignored area as query results.

When requested, `-database-metadata.json` contains one entry for each result column, using `DatabaseMetaData.getColumns()` fields such as `tableCatalog`, `tableSchema`, `tableName`, `columnName`, `dataType`, `typeName`, `columnSize`, `decimalDigits`, `nullable`, `remarks`, `columnDef`, `ordinalPosition`, `isAutoIncrement`, and `isGeneratedColumn`, plus `resultColumnIndex` and `sourceStatus`. Each column object is one JSON line. Source metadata is matched only when the driver reports the source table and column; expressions or unavailable source names are marked instead of guessed. For Oracle, this request enables `remarksReporting` to include comments; Oracle documents a performance cost for enabling remarks reporting.

## Limits and safety

The CLI sets JDBC query timeout to 180 seconds and limits emitted output to 10,000 rows and 64 MiB of UTF-8 JSONL, counting line breaks. A row is emitted in full or not at all. It checks for another row to distinguish an exact row limit from a truncated result.

The CLI performs no SQL syntax or SELECT validation in this version. Send one SELECT per request. Database permissions are the access control boundary. The CLI uses `PreparedStatement` and `executeQuery()`, which alone do not guarantee read-only behavior. Restrict privileges and avoid side-effecting functions.

Timeout behavior, including result fetching and cancellation, depends on the JDBC driver. A timeout does not establish that server-side work has stopped. The CLI does not coordinate concurrent processes. Agents should execute queries sequentially and avoid automatic retries after timeouts.

Status values include `success`, `rejected`, `row_limit`, `byte_limit`, `timeout`, `sql_error`, and `internal_error`. Exit codes are 0 for complete results, 2 for rejected input, 3 for an output limit, 4 for timeout, 5 for SQL errors and 6 for internal or file errors.

Oracle-specific plans and Resource Manager integration are not implemented. See [TODO.md](TODO.md) for remaining work and test coverage.

## Repository operation

`workplace/` is local scratch space and only `workplace/.gitkeep` is tracked. Maven `target/`, bytecode, local settings and `.codex/skills/` are ignored.

## GitHub Releases

Publish a GitHub Release with a `vMAJOR.MINOR.PATCH` tag matching the version in `pom.xml` to run the `Release` workflow. It checks out the tag, runs `mvn --batch-mode --no-transfer-progress verify`, checks both JARs and the executable's `--version` output, and attaches the executable shaded JAR and the source JAR to the Release. Create and publish the Release and its tag through GitHub.

To retry an incomplete upload, run the `Release` workflow manually from the default branch and provide the existing Release's tag. The workflow uploads missing JARs, skips matching existing assets, and stops if an existing asset differs from the newly built file.

## License

[Apache License 2.0](LICENSE)
