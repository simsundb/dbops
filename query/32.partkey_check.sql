WITH part_keys AS (
    SELECT
        k.owner,
        k.name AS table_name,
        LISTAGG(k.column_name || '(' || c.data_type || ')', ', ')
            WITHIN GROUP (ORDER BY k.column_position) AS part_key_columns
    FROM db_part_key_columns k
    JOIN db_tab_columns c
      ON c.owner       = k.owner
     AND c.table_name  = k.name
     AND c.column_name = k.column_name
    WHERE k.object_type = 'table'
      AND k.owner IN (
select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
      )
    GROUP BY k.owner, k.name
)
SELECT
    d.table_owner,
    d.table_name,
    d.high_value_length,
    COUNT(1)                             AS part_cnt,
    COUNT(DISTINCT d.high_value_length)  AS distinct_hvl,
    MAX(d.high_value)                    AS max_keyvalue,
    pk.part_key_columns,
    CASE
        WHEN MAX(d.high_value) = 'DEFAULT' THEN '⚠️ 有 DEFAULT 分区'
        WHEN MAX(d.high_value) = 'MAXVALUE' THEN '⚠️ 有 MAXVALUE 分区'
        ELSE '正常'
    END AS partition_type_check
FROM db_tab_partitions d
LEFT JOIN part_keys pk
       ON pk.owner      = d.table_owner
      AND pk.table_name = d.table_name
WHERE d."schema" IN (
select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
)
GROUP BY
    d.table_owner, d.table_name, d.high_value_length, pk.part_key_columns
HAVING
    -- ✅ 检查 DEFAULT / MAXVALUE 分区
    MAX(d.high_value) IN ('DEFAULT', 'MAXVALUE')
    OR d.high_value_length IN (4, 7)
    OR pk.part_key_columns LIKE 'area_code%'
    OR pk.part_key_columns LIKE '%varchar%'
ORDER BY
    d.table_owner, d.table_name;