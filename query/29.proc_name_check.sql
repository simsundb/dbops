WITH module_abbr AS (
    SELECT unnest(ARRAY['yk','df','kf','td','jl','schjy','gd','xs','yxjc','yj','xt','xqc','ydlw','jc','rpt','bz']) AS abbr
),
base AS (
    SELECT
        n.nspname AS schema_name,
        p.proname AS routine_name,
        p.prokind::text AS prokind,
        split_part(p.proname, '_', 1) AS seg1,
        split_part(p.proname, '_', 2) AS seg2,
        CASE
            WHEN split_part(p.proname, '_', 1) IN ('p','f') THEN substring(p.proname from 3)
            WHEN split_part(p.proname, '_', 1) IN (SELECT abbr FROM module_abbr)
             AND split_part(p.proname, '_', 2) IN ('p','f')
                THEN substring(p.proname from length(split_part(p.proname, '_', 1)) + length(split_part(p.proname, '_', 2)) + 3)
        END AS func_part,
        CASE
            WHEN split_part(p.proname, '_', 1) IN ('p','f') THEN split_part(p.proname, '_', 1)
            WHEN split_part(p.proname, '_', 1) IN (SELECT abbr FROM module_abbr)
             AND split_part(p.proname, '_', 2) IN ('p','f')
                THEN split_part(p.proname, '_', 2)
        END AS name_flag,
        (p.proname = lower(p.proname)) AS is_lower
    FROM pg_proc p
    JOIN pg_namespace n ON p.pronamespace = n.oid
    WHERE p.prokind IN ('p','f')
      AND n.nspname NOT IN ('pg_catalog','information_schema','pg_toast','dbms_sql')
      AND n.nspname IN (SELECT u.username FROM gk_sjdb.yth_users u WHERE u.env IN ('kf_high','jc_high'))
      AND n.nspname !~ '^pg_toast'
      AND n.nspname !~ '^pg_temp'
      AND p.proname !~ '^pg_'
),
issue_calc AS (
    SELECT
        b.*,
        (NOT is_lower) AS e_upper,
        (seg1 NOT IN ('p','f') AND seg1 NOT IN (SELECT abbr FROM module_abbr)) AS e_seg1,
        (seg1 IN (SELECT abbr FROM module_abbr) AND seg2 NOT IN ('p','f')) AS e_seg2,
        (func_part IS NOT NULL AND (func_part = '' OR func_part !~ '^[a-z]([a-z_]*[a-z])?$')) AS e_func,
        (name_flag IS NOT NULL AND ((prokind = 'p' AND name_flag <> 'p') OR (prokind = 'f' AND name_flag <> 'f'))) AS e_type,
        (routine_name ~ 'pkg|package') AS e_pkg
    FROM base b
),
judged AS (
    SELECT
        c.*,
        (
            is_lower
            AND (
                (seg1 IN ('p','f') AND func_part ~ '^[a-z]([a-z_]*[a-z])?$')
                OR (seg1 IN (SELECT abbr FROM module_abbr) AND seg2 IN ('p','f') AND func_part ~ '^[a-z]([a-z_]*[a-z])?$')
            )
            AND name_flag IS NOT NULL
            AND ((prokind = 'p' AND name_flag = 'p') OR (prokind = 'f' AND name_flag = 'f'))
        ) AS is_compliant,
        (e_upper::int + e_seg1::int + e_seg2::int + e_func::int + e_type::int + e_pkg::int) AS issue_cnt
    FROM issue_calc c
)
SELECT
    '❌ 不合规' AS check_status,
    issue_cnt,
    schema_name,
    routine_name,
    CASE prokind WHEN 'p' THEN 'PROCEDURE' WHEN 'f' THEN 'FUNCTION' ELSE prokind END AS routine_type,
    name_flag,
    '⚠ ' || concat_ws('；',
        CASE WHEN e_upper THEN '含大写字母[' || regexp_replace(routine_name, '[^A-Z]', '', 'g') || ']，建议改为：' || lower(routine_name) END,
        CASE WHEN e_seg1 THEN '首段[' || seg1 || ']既不是p/f，也不在模块缩写清单' END,
        CASE WHEN e_seg2 THEN '存储过程/函数标识[' || seg2 || ']应为p或f' END,
        CASE WHEN e_func THEN '功能部分[' || func_part || ']应为非空的小写字母/下划线组合（拼音缩写）' END,
        CASE WHEN e_type THEN '名称标识[' || name_flag || ']与实际类型[' || CASE prokind WHEN 'p' THEN 'PROCEDURE' WHEN 'f' THEN 'FUNCTION' END || ']不一致' END,
        CASE WHEN e_pkg THEN '名称含package相关字样，规范要求不再使用package' END
    ) AS violation_reason
FROM judged
WHERE is_compliant = false
ORDER BY
    issue_cnt DESC,
    schema_name,
    routine_name;