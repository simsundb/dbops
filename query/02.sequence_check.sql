SELECT
    cs.sequence_owner AS "模式名",
    cs.sequence_name  AS "序列名",
    TRIM(BOTH '; ' FROM
        CASE WHEN cs.cache_size < 1000 THEN '⚠️ 缓存值过小;' ELSE '' END ||
        CASE WHEN cs.cycle_flag = 'y' THEN '⚠️ 循环序列; ' ELSE '' END ||
        CASE WHEN cs.increment_by <> 1 THEN '⚠️ 步长异常（建议1）; ' ELSE '' END ||
        CASE WHEN (pg_sequence_parameters(c.oid)).order_option
             THEN '⚠️ 有序序列; ' ELSE '' END
    ) AS "检查状态",
    cs.cache_size AS "缓存大小",
    cs.cycle_flag AS "循环标志",
    cs.max_value  AS "最大值",
    cs.last_number AS "当前值",
    cs.increment_by AS "步长",
    round(100.0 * cs.last_number / nullif(cs.max_value, 0), 2) AS "使用百分比",
    CASE
        WHEN (pg_sequence_parameters(c.oid)).order_option THEN 'y'::character(1)
        ELSE 'n'::character(1)
    END AS order_flag
FROM db_sequences cs
JOIN pg_class c
  ON c.relname = cs.sequence_name
 AND c.relkind = 'S'
JOIN pg_namespace n
  ON n.oid = c.relnamespace
 AND n.nspname = cs.sequence_owner
WHERE
    (cs.cache_size < 1000
     OR cs.cycle_flag = 'y'
     OR cs.increment_by <> 1
     OR (pg_sequence_parameters(c.oid)).order_option
    )
    AND cs.sequence_owner IN ( select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
    )
ORDER BY cs.sequence_owner, cs.sequence_name;