--AUTHID CURRENT_USER
SELECT n.nspname AS schema_name,
       p.proname AS object_name,
       CASE WHEN p.prokind = 'p' THEN 'PROCEDURE'
            WHEN p.prokind = 'f' THEN 'FUNCTION'
            WHEN p.prokind = 'a' THEN 'AGGREGATE'
            ELSE 'OTHER' END AS object_type,
       CASE WHEN p.prosecdef THEN 'AUTHID DEFINER'
            ELSE 'AUTHID CURRENT_USER (INVOKER)' END AS authid_mode,
       CASE WHEN p.prosecdef THEN '是'
            ELSE '否' END AS is_definer,
       pg_get_userbyid(p.proowner) AS owner,
       p.pronargs AS arg_count,
       l.lanname AS language
FROM pg_proc p
JOIN pg_namespace n ON n.oid = p.pronamespace
JOIN pg_language l ON l.oid = p.prolang
WHERE n.nspname in(select username
from gk_sjdb.yth_users where env in('kf_high','jc_high'))
  AND p.prokind IN ('p', 'f')
  AND p.proname NOT LIKE 'gs_%'
  AND p.proname NOT LIKE 'dbe_%'
ORDER BY is_definer DESC, n.nspname, p.proname;