select a.part_type_type,a.part_type,a.dist_type ,a.* from gk_sjdb.v_szh_tables_old a where part_type='RANGE'
and part_type_type not in ('int4','timestamp');