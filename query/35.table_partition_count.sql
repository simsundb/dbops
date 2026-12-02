SELECT 
    table_owner,
    table_name,
    partitioning_type,
    partition_count
FROM DB_PART_TABLES where table_owner in (
  select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
)
ORDER BY partition_count DESC
limit 20;