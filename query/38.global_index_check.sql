SELECT
    n.nspname  AS schema_name,
    r.relname  AS table_name,
    ci.relname AS index_name,
    ci.relkind AS index_relkind,
    i.indisusable,
    i.indisvalid,
    i.indisprimary,
    i.indisunique,
    pg_get_indexdef(i.indexrelid) AS index_def
FROM pg_index i
JOIN pg_class r  ON r.oid  = i.indrelid
JOIN pg_class ci ON ci.oid = i.indexrelid
JOIN pg_namespace n ON n.oid = r.relnamespace
WHERE ci.relkind = 'I'
  AND r.relkind = 'r'
  AND n.nspname   IN (select username
  from gk_sjdb.yth_users where env in('kf_high','jc_high'))
  and i.indisunique is false
ORDER BY n.nspname, r.relname, ci.relname;