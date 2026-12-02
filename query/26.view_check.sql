SELECT 
    n.nspname AS schema_name,
    c.relname AS view_name,
    pg_get_viewdef(c.oid) AS view_definition
FROM pg_class c
JOIN pg_namespace n ON n.oid = c.relnamespace
WHERE c.relkind = 'v'          -- v = view
  AND n.nspname  IN (
select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
)
ORDER BY c.relname;