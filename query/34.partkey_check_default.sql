SELECT
    d.table_owner,
    d.table_name,
    d.high_value_length,
    COUNT(1)                             AS part_cnt,
    COUNT(DISTINCT d.high_value_length)  AS distinct_hvl,
    MAX(d.high_value)                    AS max_keyvalue,
    CASE
        WHEN MAX(d.high_value) = 'DEFAULT' THEN '⚠️ 有 DEFAULT 分区'
        WHEN MAX(d.high_value) = 'MAXVALUE' THEN '⚠️ 有 MAXVALUE 分区'
        ELSE '正常'
    END AS partition_type_check
FROM db_tab_partitions d
WHERE d."schema" IN (
select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
)
GROUP BY
    d.table_owner, d.table_name, d.high_value_length
HAVING
    -- ✅ 检查 DEFAULT / MAXVALUE 分区
    MAX(d.high_value) IN ('DEFAULT', 'MAXVALUE')
ORDER BY
    d.table_owner, d.table_name;