with idx_cols as (
    select
        n.nspname as schema_name,
        t.relname as table_name,
        i.relname as index_name,
        -- 按索引内真实顺序拼接（判断“完全一致”用）
        string_agg(a.attname, ',' order by s.ord)     as col_list,
        -- 按列名排序拼接（判断“列相同”用）
        string_agg(a.attname, ',' order by a.attname) as col_set,
        max(case when idx.indisprimary then '是' else '否' end) as is_pk
    from pg_index idx
    join pg_class i     on i.oid = idx.indexrelid
    join pg_class t     on t.oid = idx.indrelid
    join pg_namespace n on n.oid = t.relnamespace
    -- 生成 0~31 的序号，只保留该索引实际拥有的列位置
    join generate_series(0, 31) as s(ord) on s.ord < idx.indnatts
    join pg_attribute a on a.attrelid = t.oid
                       and a.attnum   = idx.indkey[s.ord]
    where t.relkind = 'r'
      and i.relkind = 'i'
      and n.nspname in (
            select username from gk_sjdb.yth_users u
            where u.env in ('kf_high','jc_high'))
      and a.attnum > 0
      and not a.attisdropped
    group by n.nspname, t.relname, i.relname
)
select
    a.schema_name as "模式名",
    a.table_name  as "表名",
    a.index_name  as "索引1",
 
    a.is_pk       as "索引1是否主键",
    'drop index ' || a.schema_name || '.' || a.index_name || ';' as "删除索引1语句",

    b.index_name  as "索引2",
    b.col_list    as "索引2列",
    b.is_pk       as "索引2是否主键",
    'drop index ' || b.schema_name || '.' || b.index_name || ';' as "删除索引2语句",
    a.col_list    as "索引1列",
    b.col_list    as "索引2列",
    case
        when a.col_list = b.col_list then '1-完全一致（列名+顺序）'
        else '2-列相同但顺序不同'
    end as "列比对结论",

    case
        when a.is_pk = '是' and b.is_pk = '否' then '🚫 索引1是主键，应删除索引2'
        when a.is_pk = '否' and b.is_pk = '是' then '🚫 索引2是主键，应删除索引1'
        when a.col_list <> b.col_list then '⚠ 顺序不同'
        else '⚠ 均非主键（或均为主键），需结合执行计划人工评估保留哪个'
    end as "人工判断建议"
from idx_cols a
join idx_cols b
  on  a.schema_name = b.schema_name
  and a.table_name  = b.table_name
  and a.col_set     = b.col_set
  and a.index_name  < b.index_name
order by 3 desc, a.schema_name, a.table_name;