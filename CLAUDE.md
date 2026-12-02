# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

资源管控中心 · 数据库运维管理平台 (Resource Control Center · Database O&M Management Platform) — a Java 21 Swing desktop application for Oracle, GaussDB (Huawei's PostgreSQL-based database) and MySQL operations. Built with Maven, FlatLaf UI theme, and Apache POI for Excel export.

## Build & Run

```bash
# Build the project
mvn clean compile

# Run all tests
mvn test

# Run a single test class
mvn -Dtest=DataSourceTest test

# Package as executable JAR (includes all dependencies via maven-shade-plugin)
mvn clean package

# Run the packaged JAR from project root (required — DATASOURCE.JSON and config.yaml are read from user.dir)
java -jar target/db-project-1.0-SNAPSHOT.jar

# Entry point: com.sunzh.launcher.AppLauncher
```

## Architecture

### Package Layout

| Package | Role |
|---|---|
| `com.sunzh.launcher` | Entry point (`AppLauncher`), sets up FlatLaf theme then launches `MainFrame` |
| `com.sunzh.core` | Domain objects and infrastructure: `DataSource` (entity with Base64 password crypto), `DataSourceStore` (JSON persistence to `DATASOURCE.JSON`), `ConnectionManager` (JDBC connection testing for Oracle/GaussDB/MySQL) |
| `com.sunzh.ui` | Swing GUI. `MainFrame` is the hub with a menu bar launching feature dialogs. `BaseDialog` is the abstract modal dialog base (1200x800, auto-refresh on open). Dialogs live in `ui/dialogs/`, reusable components (`CustomButton`, `StatusBar`) in `ui/components/` |
| `com.sunzh.inspection` | Inspection feature: `InspectionService` (the inspection engine — loads tasks from `config.yaml`, executes SQL queries from `query/`, exports results as `.xlsx`), `InspectionTask` entity with `Status` enum (`PENDING/SUCCESS/NO_DATA/FAILED/SKIPPED`), `InspectionDialog` |
| `com.sunzh.datacheck` | Data check feature: `DataCheckConfig`/`DataCheckDetail` + DAOs, `ExecuteBatchDialog`/`ExecuteBatchPanel`, `GenerateScriptDialog`/`GenerateScriptPanel`, `RuleConfigDialog`/`RuleConfigPanel` |
| `com.sunzh.datasource` | `DataSourceDialog` — manage data source entries |
| `com.sunzh.scriptrunner` | `ScriptRunner` (SQL file migration with checkpoint/resume), `ScriptRunnerDialog` |
| `com.sunzh.ssh` | SSH backup: `SshBackupDialog`, `SshProfile`/`SshProfileStore` |
| `com.sunzh.stats` | Statistics: `StatsConfig`, `StatsQueryDialog`, `TableExportUtil` |
| `com.sunzh.sync` | Standalone data sync tools (`OracleToGaussDB`, `MySQLToGaussDB`, `GaussDBToOracle`, `ExcelToOracle`, `ExcelToGaussDB`). These are `main()` classes **spawned as subprocesses** by `DataSyncDialog` via `ProcessBuilder` — they don't run in-process |
| `com.sunzh.comparison` | Schema comparison feature: `ComparisonService` calls stored procedures (`sp_extract_source_data`, `sp_generate_all_compare`) and queries result tables (`gk_sjdb_*`) on GaussDB. `ComparisonDialog` has tabbed panels (`ExtractPanel`, `ComparePanel`, `DetailPanel`, `TaskConfigPanel`) in `comparison/panels/` |
| `com.sunzh.utils` | `CryptoUtils` (Base64 encode/decode for passwords — not real encryption, fallback to plaintext on decode failure), `ThemeUtils` (FlatLaf color/font constants), `SvgIconUtils`, `EncodingUtils`/`ConsoleEncoding` (UTF-8 normalization), `ExternalConfigUtils` |

### Key Design Decisions

- **Data sources** are persisted in `DATASOURCE.JSON` at the project root (`user.dir`). Passwords are Base64-encoded (not truly encrypted). The `DataSource.getPassword()` auto-decrypts, `setPassword()` auto-encrypts.
- **Config YAML** (`config.yaml`) defines inspection tasks — each task maps a `description` + `enabled` flag to a SQL file in the `query/` directory. `InspectionService.loadTasks()` resolves SQL files relative to a `queryDir` parameter.
- **Data sync runs as subprocesses** — `DataSyncDialog` spawns `java -cp <classpath> <sync-class> <args>` via `ProcessBuilder`. This means sync classes (`com.sunzh.sync.*`) use `System.out.println` for logging (captured by the dialog's log panel).
- **MySQL → GaussDB sync** (`MySQLToGaussDB`) mirrors `OracleToGaussDB`'s CLI contract (7 positional args + `--append`). Column metadata is read from MySQL `information_schema.columns`, mapped to GaussDB types (unsigned int widens one level, `BIT`/binary/blob → `bytea`, `json` → `json`, `text` family → `text`) and, in overwrite mode, the target table is dropped and rebuilt from the MySQL definition (including its primary key). The default overwrite behavior is: target table missing → create it; target table exists → drop, recreate and reload, so **MySQL is authoritative**. `--append` keeps the existing table and aligns columns by name. Large tables are streamed via MySQL's `fetchSize = Integer.MIN_VALUE`. All three sync tabs (Oracle→GaussDB, MySQL→GaussDB, GaussDB→Oracle) share the same layout and a persisted **daily sync table list** (`SyncTableStore`, one JSON per direction under `conf/sync/`: `oracle_to_gaussdb_tables.json`, `mysql_to_gaussdb_tables.json`, `gaussdb_to_oracle_tables.json`). Only MySQL→GaussDB ships defaults — `cloud_dev_cr_db_center_env`, `cloud_dev_cr_db_center`, `cloud_dev_cr_table_meta`, `cloud_dev_cr_ticket_sync_step`, `cloud_dev_cr_table_column_meta`, `cloud_dev_cr_column_meta_std`; the other two start empty. Each tab opens a manager dialog (JTable) where entries can be added, edited, deleted, saved from the current mapping, or loaded back into the mapping box.
- **Schema comparison** requires a GaussDB connection with pre-existing stored procedures (`sp_extract_source_data`, `sp_extract_target_data`, `sp_generate_all_compare`) and result tables (`gk_sjdb_task`, `gk_sjdb_task_config`, `gk_sjdb_table_jg`, `gk_sjdb_column_jg`, etc.).
- **ScriptRunner** supports checkpoint/resume — it stores SQL file content and parsed statements in `general_app_form` / `general_app_form_parsed` tables, tracking execution status per statement.
- **Excel import builds every column as a 4000-length character column** — `ExcelImportEngine.COLUMN_LEN = 4000`, applied via `fixedColumnLengths()`; Oracle gets `VARCHAR2(4000)`, GaussDB gets `VARCHAR(4000)` through the `Dialect.columnType()` hook. There is deliberately no sampling/type inference: an earlier version probed the first 50 rows, scaled the max length by 2.5× and clamped it to [255, 4000], which guessed wrong on long or sparse columns. Values are always written with `PreparedStatement.setString()`, so the all-character schema matches how data is bound.
- **Overlong values are truncated, not dropped** — `fitColumnsToLimit()` runs on each row before binding: anything over `COLUMN_LEN` is cut to fit (via `truncate()`) so the insert still succeeds, and the row counts as `success`. A warning is recorded in `SheetResult.truncations` and surfaces in `<文件名>_异常记录.xlsx` with type `超长截断`, carrying the *pre-truncation* value so the source cell can be found and fixed. `truncated` is tracked separately from `fail` — a truncated row is in the table, so counting it as failed would be wrong. The limit is measured in `Dialect.lengthInBytes()` units: Oracle `VARCHAR2` counts **bytes** (a Chinese char is 3 bytes in AL32UTF8, so 4000 bytes ≈ 1333 chars), GaussDB `VARCHAR` counts **characters**. `truncate()` walks code points so it never splits a multi-byte char or a surrogate pair. Oracle byte-truncation is also safe for GBK databases (GBK is never wider than UTF-8 for the same text).
- **Multi-database support**: JDBC URLs are built dynamically by `DataSource.buildUrl()` based on the `type` field (`ORACLE`, `GAUSSDB` or `MYSQL`). Oracle uses `serviceName`, GaussDB uses `database` + `schema`, MySQL uses `database` only (`schema` is unused because MySQL's schema == database). The MySQL driver is `com.mysql:mysql-connector-j:8.2.0` (8.x rather than 9.x so MySQL 5.7 servers stay supported), with the unused X DevAPI `protobuf-java` dependency excluded.

### Runtime Dependencies

- `config.yaml` and `DATASOURCE.JSON` must exist at the working directory (`user.dir`)
- GaussDB JDBC driver (`com.huaweicloud.gaussdb:gaussdbjdbc:506.0.0.b058`) — this artifact is from Huawei's Maven repository, may need manual installation
- Oracle JDBC driver (`com.oracle.database.jdbc:ojdbc8:21.9.0.0`) with i18n support (`orai18n`)
- MySQL JDBC driver (`com.mysql:mysql-connector-j:8.2.0`)
