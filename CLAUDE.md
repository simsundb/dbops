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

### Packaging as a desktop app (no Java required)

```bash
# macOS: dist/app-macos/DBOps.app + dist/DBOps-1.0.dmg (bundled JRE, .icns generated from app-icon.svg)
bash packaging/package-macos.sh

# Windows (must run on Windows): dist\\app-windows\DBOps\DBOps.exe, plus MSI when WiX Toolset 3 is installed
powershell -ExecutionPolicy Bypass -File packaging\package-windows.ps1
```

`jpackage` cannot cross-build, so the Windows package is produced by `packaging/package-windows.ps1` on Windows or by the `package` GitHub Actions workflow (`.github/workflows/package.yml`, manual dispatch, uploads both artifacts). Both scripts copy the project's current `conf/` (data sources, inspection config, sync lists) into the bundle and then overlay the inspection config and SQL over `conf/inspection/` — `config.yaml` comes from the project root if present, otherwise from `src/main/resources/config.yaml`, and `query/` is replaced wholesale so stale SQL cannot linger, so the installed app ships with working configuration — note that this embeds the Base64-encoded DB passwords, so such bundles are internal-only. Inside the bundle the config directory is `conf/` next to the jar (`Contents/app/conf` on macOS); `ExternalConfigUtils.resolveConfigDir()` prefers an existing `conf/`, then the current directory, then creates one next to the jar (needed because a Finder/Start-menu launch has `user.dir` = `/`).

## Architecture

### Package Layout

| Package | Role |
|---|---|
| `com.sunzh.launcher` | Entry point (`AppLauncher`), sets up FlatLaf theme then launches `MainFrame` |
| `com.sunzh.core` | Domain objects and infrastructure: `DataSource` (entity with Base64 password crypto), `DataSourceStore` (JSON persistence to `DATASOURCE.JSON`), `ConnectionManager` (JDBC connection testing for Oracle/GaussDB/MySQL) |
| `com.sunzh.ui` | Swing GUI. `MainFrame` is the hub: its home page is a pie-style feature ring (`ui/components/FeatureRingPanel`, sectors scale with the number of entries) and a menu bar, both launching feature dialogs. `BaseDialog` is the abstract modal dialog base (1200x800, auto-refresh on open). Dialogs live in `ui/dialogs/`, reusable components (`CustomButton`, `StatusBar`) in `ui/components/` |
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
- **Config YAML** (`config.yaml`) defines inspection tasks — each task maps a `description` + `enabled` flag to a SQL file in the `query/` directory. `InspectionService.loadTasks()` resolves SQL files relative to a `queryDir` parameter. Task `sqlFile` entries may be written either as `01.x.sql` or `query/01.x.sql` — the loader strips a leading `query/` before resolving against `conf/inspection/query/` and for the classpath fallback.
- **Data sync runs as subprocesses** — `DataSyncDialog` spawns `java -cp <classpath> <sync-class> <args>` via `ProcessBuilder`. This means sync classes (`com.sunzh.sync.*`) use `System.out.println` for logging (captured by the dialog's log panel).
- **MySQL → GaussDB sync** (`MySQLToGaussDB`) mirrors `OracleToGaussDB`'s CLI contract (7 positional args + `--append`). Column metadata is read from MySQL `information_schema.columns`, mapped to GaussDB types (unsigned int widens one level, `BIT`/binary/blob → `bytea`, `json` → `json`, `text` family → `text`) and, in overwrite mode, the target table is dropped and rebuilt from the MySQL definition (including its primary key). Three sync modes are supported across Oracle→GaussDB, MySQL→GaussDB and GaussDB→Oracle: **表重建** (default, `--rebuild`; drop and recreate the target from the source definition, MySQL is authoritative), **数据覆盖** (`--overwrite`; keep the table, `TRUNCATE` it, then load everything) and **数据追加** (`--append`; keep table and data, insert only rows whose target primary key does not exist). 数据覆盖/数据追加 require the target table to exist and align columns by name; 数据追加 preloads the target's primary keys once (`information_schema` / Oracle `user_constraints`) and filters rows client-side — equivalent to a per-row NOT EXISTS without the round trips — logging how many rows were skipped. `--truncate`/`--incremental` remain aliases. Large tables are streamed via MySQL's `fetchSize = Integer.MIN_VALUE`. Character columns are widened by the source charset because **GaussDB's `varchar(n)` / `char(n)` count bytes while MySQL counts characters**: `varchar(4000)` under `utf8mb4` becomes `varchar(16000)` (×4; utf8mb3 ×3, gbk ×2, latin1 ×1), MySQL `char` maps to a widened `varchar` to avoid byte-padding, and anything over the 10 MB GaussDB limit becomes `text`. This is what made `cloud_dev_cr_table_column_meta.column_comment` (4000 Chinese chars ≈ 7.7 KB) fail against `varchar(4000)`. Batch inserts are not all-or-nothing: if `executeBatch()` fails the transaction is rolled back and the batch is retried row by row, so good rows still land, bad rows are logged with row number, referenced column, value length/preview and primary key, and the table — then the remaining tables — keep going. A failed table also rolls back explicitly, otherwise the connection stays in an aborted transaction and every later table reports "current transaction is aborted". The dialog keeps the full log (the text area only shows the last 5000 lines) and the **导出日志** button writes it to a standalone UTF-8 `.log` file.

All three sync tabs (Oracle→GaussDB, MySQL→GaussDB, GaussDB→Oracle) share the same layout and a persisted **daily sync table list** (`SyncTableStore`, one JSON per direction under `conf/sync/`: `oracle_to_gaussdb_tables.json`, `mysql_to_gaussdb_tables.json`, `gaussdb_to_oracle_tables.json`). Only MySQL→GaussDB ships defaults — `cloud_dev_cr_db_center_env`, `cloud_dev_cr_db_center`, `cloud_dev_cr_table_meta`, `cloud_dev_cr_table_column_meta`, `cloud_dev_cr_column_meta_std`; the other two start empty. Each tab opens a manager dialog (JTable) where entries can be added, edited, deleted, saved from the current mapping, or loaded back into the mapping box.
- **Schema comparison** requires a GaussDB connection with pre-existing stored procedures (`sp_extract_source_data`, `sp_extract_target_data`, `sp_generate_all_compare`) and result tables (`gk_sjdb_task`, `gk_sjdb_task_config`, `gk_sjdb_table_jg`, `gk_sjdb_column_jg`, etc.).
- **ScriptRunner** supports checkpoint/resume — it stores SQL file content and parsed statements in `general_app_form` / `general_app_form_parsed` tables, tracking execution status per statement.
- **Excel import builds every column as a 4000-length character column** — `ExcelImportEngine.COLUMN_LEN = 4000`, applied via `fixedColumnLengths()`; Oracle gets `VARCHAR2(4000)`, GaussDB gets `VARCHAR(4000)` through the `Dialect.columnType()` hook. There is deliberately no sampling/type inference: an earlier version probed the first 50 rows, scaled the max length by 2.5× and clamped it to [255, 4000], which guessed wrong on long or sparse columns. Values are always written with `PreparedStatement.setString()`, so the all-character schema matches how data is bound.
- **Overlong values are truncated, not dropped** — `fitColumnsToLimit()` runs on each row before binding: anything over `COLUMN_LEN` is cut to fit (via `truncate()`) so the insert still succeeds, and the row counts as `success`. A warning is recorded in `SheetResult.truncations` and surfaces in `<文件名>_异常记录.xlsx` with type `超长截断`, carrying the *pre-truncation* value so the source cell can be found and fixed. `truncated` is tracked separately from `fail` — a truncated row is in the table, so counting it as failed would be wrong. The limit is measured in `Dialect.lengthInBytes()` units: Oracle `VARCHAR2` counts **bytes** (a Chinese char is 3 bytes in AL32UTF8, so 4000 bytes ≈ 1333 chars), GaussDB `VARCHAR` counts **characters**. `truncate()` walks code points so it never splits a multi-byte char or a surrogate pair. Oracle byte-truncation is also safe for GBK databases (GBK is never wider than UTF-8 for the same text).
- **Excel/CSV import** — `ExcelImportEngine` reads `.xlsx` (one table per sheet) and `.csv` / `.txt` / `.tsv` (the whole file is one table, so the table name is just the file-name prefix — no `_<sheet>` suffix). For CSV the encoding is auto-detected (UTF-8 BOM → valid UTF-8 → GB18030, which covers GBK/GB2312 exports from Chinese Windows; `-Dcsv.encoding=GBK` forces it) and the delimiter is chosen from the header line among `,` / tab / `;` / `|`. Parsing is RFC 4180: quoted fields may contain the delimiter, newlines (normalized to `\n`) and `""` escapes. A legacy `.xls` is rejected with an explicit message instead of POI's OOXML error. Both tabs and both entry classes also accept **multiple files** (`ExcelImportEngine.runMany`): each file is processed independently — its own connection, its own tables and its own `<file>_异常记录.xlsx` — and one file failing does not stop the rest; the process exits 1 if any file failed, and a warning is logged when two files parse to the same table-name prefix (the later import would overwrite the earlier table). The dialog's file chooser is multi-select.
- **Home features and menu visibility** — `HomeFeatures.ALL` is the single list of home-page features (icon/title/desc); both the home ring and the 「功能」menu are filtered by `HomeMenuSettings` (`conf/home_menus.json`, `{ "hidden": [...] }`). Defaults hide 对象查询 / 自定义查询 / 数据质量 from *both* places (`HomeFeatures.DEFAULT_HIDDEN`) while the implementations stay intact. 「文件 → 设置」lists every feature as a checkbox; on save `MainFrame.applyMenuSettings()` rebuilds the menu bar (dropping menu items and then calling `tidySeparators()` to remove separators left dangling by the hidden entries) and the home ring (which re-divides its sectors by the visible count). Loading never writes and always falls back to the defaults on a corrupt/unreadable file; saving returns false instead of throwing so the dialog can report it and stay open. If every feature is hidden the 功能 menu disappears and the home page shows a hint plus an "打开设置" button (a zero-sector ring would divide by zero).

- **Multi-database support**: JDBC URLs are built dynamically by `DataSource.buildUrl()` based on the `type` field (`ORACLE`, `GAUSSDB` or `MYSQL`). Oracle uses `serviceName`, GaussDB uses `database` + `schema`, MySQL uses `database` only (`schema` is unused because MySQL's schema == database). The MySQL driver is `com.mysql:mysql-connector-j:8.2.0` (8.x rather than 9.x so MySQL 5.7 servers stay supported), with the unused X DevAPI `protobuf-java` dependency excluded.

### Runtime Dependencies

- `config.yaml` and `DATASOURCE.JSON` must exist at the working directory (`user.dir`)
- GaussDB JDBC driver (`com.huaweicloud.gaussdb:gaussdbjdbc:506.0.0.b058`) — this artifact is from Huawei's Maven repository, may need manual installation
- Oracle JDBC driver (`com.oracle.database.jdbc:ojdbc8:21.9.0.0`) with i18n support (`orai18n`)
- MySQL JDBC driver (`com.mysql:mysql-connector-j:8.2.0`)
