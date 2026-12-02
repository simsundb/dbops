WITH funcs AS (
    -- 1. 基础数据准备
    SELECT
        n.nspname AS schema_name,
        p.proname AS routine_name,
        p.prokind,
        p.oid AS routine_oid,
        p.prosrc AS src_original,
        lower(p.prosrc) AS src_lower,
        pg_get_function_arguments(p.oid) AS arg_str,
        p.proargmodes
    FROM pg_proc p
    JOIN pg_namespace n ON p.pronamespace = n.oid
    WHERE p.prokind IN ('p', 'f')
      AND n.nspname NOT IN ('pg_catalog','information_schema','pg_toast','dbms_sql')
      AND n.nspname IN (SELECT u.username FROM gk_sjdb.yth_users u WHERE u.env IN ('kf_high', 'jc_high'))
      AND n.nspname !~ '^pg_toast'
      AND n.nspname !~ '^pg_temp'
      AND p.proname !~ '^pg_'
),
extracted AS (
    -- 2. 提取具体匹配到的错误文本片段
    SELECT
        f.*,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}refcursor.{0,40})', 'gis') m) AS ctx_cursor,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}(process_exec_log|insert\s+into\s+\w*error_log).{0,40})', 'gis') m) AS ctx_custom_log,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}truncate\s+table\s+tmp_.{0,40})', 'gis') m) AS ctx_truncate,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}set\s*\([^)]+\)\s*=\s*\(?\s*select.{0,40})', 'gis') m) AS ctx_oracle_update,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}(^|[^a-z0-9_])(commit|rollback)([^a-z0-9_]|$).{0,40})', 'gis') m) AS ctx_func_trans,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}exception.{0,40})', 'gis') m) AS ctx_exception,
        (SELECT string_agg(m[1], E'\n---\n') FROM regexp_matches(f.src_original, '(.{0,40}create\s+(global\s+)?(?:temp|temporary)\s+table\s+(?:if\s+not\s+exists\s+)?tmp_[a-z0-9_]+.{0,40})', 'gis') m) AS ctx_temp_table
    FROM funcs f
),
temp_table_matches AS (
    -- 3. 提取临时表创建语句（regexp_matches 放 SELECT 列表，避免集合返回函数依赖别名）
    SELECT
        f.routine_oid,
        f.schema_name,
        f.routine_name,
        f.src_lower,
        regexp_matches(f.src_lower, '(create\s+(?:global\s+)?(?:temp|temporary)\s+table\s+(?:if\s+not\s+exists\s+)?([a-z0-9_.]+))', 'g') AS m
    FROM funcs f
),
temp_table_creates AS (
    SELECT
        routine_oid,
        schema_name,
        routine_name,
        src_lower,
        m[1] AS create_stmt,
        m[2] AS table_name,
        strpos(src_lower, m[1]) AS create_pos
    FROM temp_table_matches
    WHERE m[2] ~ 'tmp'
),
temp_table_checks AS (
    -- 4. 检查临时表创建之前是否存在对应 DROP
    SELECT
        c.routine_oid,
        bool_or(
            NOT EXISTS (
                SELECT 1
                FROM regexp_matches(
                    substring(c.src_lower FROM 1 FOR c.create_pos),
                    'drop\s+table\s+(?:if\s+exists\s+)?' || replace(c.table_name, '.', E'\\.') || '([^a-z0-9_]|$)',
                    'g'
                ) AS d(m)
            )
        ) AS e_missing_drop
    FROM temp_table_creates c
    GROUP BY c.routine_oid
),
checks AS (
    -- 5. 逐项规则检查
    SELECT
        e.schema_name,
        e.routine_name,
        e.prokind,
        e.routine_oid,
        e.arg_str,
        e.src_original,
        e.src_lower,
        e.ctx_cursor,
        e.ctx_custom_log,
        e.ctx_truncate,
        e.ctx_oracle_update,
        e.ctx_func_trans,
        e.ctx_exception,
        e.ctx_temp_table,
        (e.src_lower ~ 'refcursor' OR e.arg_str ~* 'refcursor') AS e_cursor,
        (e.src_lower ~ 'exception' AND e.src_lower !~ 'p_pub_error_log') AS e_no_errlog,
        (e.src_lower ~ 'process_exec_log' OR e.src_lower ~ 'insert\s+into\s+\w*error_log') AS e_custom_errlog,
        (e.src_lower ~ 'truncate\s+table\s+tmp_') AS e_truncate,
        (e.src_lower ~ 'set\s*\([^)]+\)\s*=\s*\(?\s*select') AS e_oracle_update_multi,
        (e.src_lower ~ 'set\s+\w+\s*=\s*\(\s*select') AS e_oracle_update_single,
        (e.prokind = 'f' AND e.src_lower ~ '(^|[^a-z0-9_])(commit|rollback)([^a-z0-9_]|$)') AS e_func_transaction,
        (e.prokind = 'p' AND 'o' = ANY(e.proargmodes)) AS e_out_param,
        (e.src_lower !~ '对象\s*用途' OR e.src_lower !~ '参数\s*说明') AS e_no_comment,
        (e.src_lower ~ 'create\s+global\s+(?:temp|temporary)\s+table') AS e_global_temp,
        COALESCE(tc.e_missing_drop, FALSE) AS e_missing_drop
    FROM extracted e
    LEFT JOIN temp_table_checks tc ON tc.routine_oid = e.routine_oid
)
-- 6. 最终输出
SELECT
    schema_name,
    routine_name,
    CASE prokind WHEN 'p' THEN 'PROCEDURE' WHEN 'f' THEN 'FUNCTION' END AS routine_type,
    CASE
        WHEN (e_cursor OR e_no_errlog OR e_custom_errlog OR e_truncate OR e_oracle_update_multi
              OR e_oracle_update_single OR e_func_transaction OR e_out_param OR e_no_comment
              OR e_global_temp OR e_missing_drop)
        THEN '❌ 不合规'
        ELSE '✅ 合规'
    END AS check_status,
    concat_ws('；',
        CASE WHEN e_cursor THEN '使用游标返回' END,
        CASE WHEN e_no_errlog THEN '未调用公共异常日志' END,
        CASE WHEN e_custom_errlog THEN '使用自定义日志表' END,
        CASE WHEN e_truncate THEN '写TRUNCATE临时表' END,
        CASE WHEN e_oracle_update_multi THEN '多列子查询UPDATE' END,
        CASE WHEN e_oracle_update_single THEN '单列子查询UPDATE' END,
        CASE WHEN e_func_transaction THEN '函数含事务控制' END,
        CASE WHEN e_out_param THEN '过程含OUT参数' END,
        CASE WHEN e_no_comment THEN '缺少头部注释' END,
        CASE WHEN e_global_temp THEN '使用GLOBAL全局临时表' END,
        CASE WHEN e_missing_drop THEN '创建临时表前未DROP' END
    ) AS violation_reason,
    concat_ws(E'\n\n',
        CASE WHEN e_cursor THEN '【游标匹配】' || E'\n' || COALESCE(ctx_cursor, '参数/代码中发现 refcursor') END,
        CASE WHEN e_no_errlog THEN '【异常日志缺失】' || E'\n' || '发现异常块，但未找到 p_pub_error_log。异常块附近代码：' || E'\n' || COALESCE(ctx_exception, '(未提取到上下文)') END,
        CASE WHEN e_custom_errlog THEN '【自定义日志表】' || E'\n' || ctx_custom_log END,
        CASE WHEN e_truncate THEN '【TRUNCATE操作】' || E'\n' || ctx_truncate END,
        CASE WHEN e_oracle_update_multi THEN '【Oracle多列UPDATE】' || E'\n' || ctx_oracle_update END,
        CASE WHEN e_oracle_update_single THEN '【Oracle单列子查询UPDATE】' || E'\n' || ctx_oracle_update END,
        CASE WHEN e_func_transaction THEN '【函数内事务】' || E'\n' || ctx_func_trans END,
        CASE WHEN e_out_param THEN '【OUT参数】' || E'\n' || '参数定义：' || arg_str END,
        CASE WHEN e_no_comment THEN '【头部注释缺失】' || E'\n' || '未在源码中找到 "对象用途" 或 "参数说明" 字样' END,
        CASE WHEN e_global_temp OR e_missing_drop THEN '【临时表匹配】' || E'\n' || COALESCE(ctx_temp_table, '发现临时表操作异常') END
    ) AS violation_context,
    src_original AS full_source_code
FROM checks
WHERE (e_cursor OR e_no_errlog OR e_custom_errlog OR e_truncate OR e_oracle_update_multi
       OR e_oracle_update_single OR e_func_transaction OR e_out_param OR e_no_comment
       OR e_global_temp OR e_missing_drop)
ORDER BY violation_reason, schema_name, routine_name;