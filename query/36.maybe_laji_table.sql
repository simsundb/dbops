SELECT
    a.owner,
    a.table_name
FROM db_tables a
WHERE a.owner IN (
        SELECT yu.username
        FROM gk_sjdb.yth_users yu
        WHERE yu.env IN ('kf_high', 'jc_high')
    )
  AND NOT EXISTS (
        SELECT 1
        FROM db_tables b
        WHERE b.owner = 'yth_yx_meta'
          AND a.table_name = b.table_name
    )
ORDER BY a.owner, a.table_name;