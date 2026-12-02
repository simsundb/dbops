with sch as (
    -- 第1步：只取需要检查的模式，后面所有关联都基于这个小结果
    select n.oid, n.nspname
    from pg_namespace n
    where n.nspname in (select username from gk_sjdb.yth_users where env in ('kf_high','jc_high'))
),
idx_cols as (
    -- 第2步：直接查系统表，按索引内真实顺序拼列
    select
        s.nspname                                          as schema_name,
        t.relname                                          as table_name,
        t.oid                                              as tbl_oid,
        i.oid                                              as idx_oid,
        i.relname                                          as index_name,
        case when idx.indisprimary then '是' else '否' end  as is_pk,
        case when idx.indisunique  then '是' else '否' end  as is_unique,
        case when idx.indpred is null then 0 else 1 end    as has_where,
        string_agg(a.attname, ',' order by g.ord)          as idx_columns,
        max(case when g.ord = 0 then a.attname end)        as first_col,
        count(*)                                           as col_cnt
    from pg_index idx
    join pg_class t      on t.oid = idx.indrelid   and t.relkind = 'r'
    join sch s           on s.oid = t.relnamespace
    join pg_class i      on i.oid = idx.indexrelid
    join generate_series(0, 31) as g(ord) on g.ord < idx.indnatts
    join pg_attribute a  on a.attrelid = idx.indrelid and a.attnum = idx.indkey[g.ord]
    where idx.indexprs is null          -- 排除函数索引，等价于原来的 index_type = 'NORMAL'
      and not a.attisdropped
    group by s.nspname, t.relname, t.oid, i.oid, i.relname,
             idx.indisprimary, idx.indisunique, idx.indpred is null
),
pairs as (
    -- 第3步：首列相等先筛一遍，再做前缀判断
    select a.*,
           b.idx_oid     as b_idx_oid,
           b.index_name  as b_index_name,
           b.is_pk       as b_is_pk,
           b.idx_columns as b_idx_columns
    from idx_cols a
    join idx_cols b
      on  a.tbl_oid   = b.tbl_oid
      and a.first_col = b.first_col
      and a.col_cnt   < b.col_cnt
      and b.has_where = 0
      and instr(b.idx_columns || ',', a.idx_columns || ',') = 1
)
-- 第4步：只对结果行查约束名和表备注
select
    p.schema_name                                      as "模式名",
    p.table_name                                       as "表名",
    p.index_name                                       as "子集索引",
    p.is_pk                                            as "子集是否主键",
    case when ca.conname is not null
         then 'alter table ' || p.schema_name || '.' || p.table_name || ' drop constraint ' || ca.conname || ';'
         else 'drop index ' || p.schema_name || '.' || p.index_name || ';'
    end                                                as "删除子集语句",
    p.idx_columns                                      as "子集列",
      p.b_idx_columns                                    as "超集列",
    p.b_index_name                                     as "超集索引",
    p.b_is_pk                                          as "超集是否主键",
    case when cb.conname is not null
         then 'alter table ' || p.schema_name || '.' || p.table_name || ' drop constraint ' || cb.conname || ';'
         else 'drop index ' || p.schema_name || '.' || p.b_index_name || ';'
    end                                                as "删除超集语句",
  
    case
        when p.is_pk = '是'     then '🚫 子集是主键，不可删除子集；视情况删除超集'
        when p.is_unique = '是' then '🚫 子集是唯一索引，超集替代不了它的唯一约束，不可删除子集'
        when p.has_where = 1    then '⚠ 子集带 where 条件，需结合执行计划评估'
        else '✅ 子集被超集完全覆盖，可评估删除子集'
    end                                                as "人工判断建议",
    obj_description(p.tbl_oid, 'pg_class')             as "表备注"
from pairs p
left join pg_constraint ca on ca.conindid = p.idx_oid   and ca.contype in ('p','u')
left join pg_constraint cb on cb.conindid = p.b_idx_oid and cb.contype in ('p','u')
order by 1, 2, 3;