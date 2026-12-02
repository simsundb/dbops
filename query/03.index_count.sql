SELECT
    i.schemaname          AS "模式名",
    i.tablename           AS "表名",
    COUNT(*)              AS "索引数量",
    LISTAGG(i.indexname, ', ') WITHIN GROUP (ORDER BY i.indexname) AS "索引列表",
    obj_description(c.oid, 'pg_class') AS "表备注"
FROM pg_indexes i
JOIN pg_class c ON c.relname = i.tablename
JOIN pg_namespace n ON n.nspname = i.schemaname AND n.oid = c.relnamespace
WHERE i.schemaname IN (
  select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
)
GROUP BY i.schemaname, i.tablename, c.oid
HAVING COUNT(*) > 7
ORDER BY COUNT(*) DESC, i.tablename