SELECT d."owner",
       d.table_name,
       d.data_type,
       d.column_name,
       d."comments",
       d."nullable",
       d.data_default
  FROM db_Tab_columns d
 WHERE d.data_type IN ('datea',
                       'float8',
                       'bpchar',
                       'time',
                       'jsonb',
                       'blob',
                       'bool',
                       'bytea')
   AND "owner" IN (select username from gk_sjdb.yth_users where env in('kf_high','jc_high'))
   AND d.table_name NOT LIKE 'pg_toast_%'
 ORDER BY d."owner", d.table_name, d.data_type
