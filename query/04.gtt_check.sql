select
    owner AS "模式名",
    table_name AS "表名",
    tablespace_name AS "表空间名",
    temporary AS "临时标志",
    status AS "状态",
    num_rows AS "行数",
    sample_size AS "采样大小",
    avg_row_len AS "平均行长",
    last_analyzed AS "分析时间",
    partitioned AS "分区标志",
    compression AS "压缩标志"
FROM DB_TABLES 
WHERE temporary = 'y'
  AND owner   IN (
   select username from gk_sjdb.yth_users where env in('kf_high','jc_high')
  );