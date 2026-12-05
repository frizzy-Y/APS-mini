package cn.workshop.aps;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PlanMapper extends BaseMapper<PlanRow> {
    @Select("""
            SELECT id FROM aps_plan WHERE status='DRAFT' AND revision=#{revision}
            AND input_json=CAST(#{input} AS JSONB) ORDER BY id DESC LIMIT 1
            """)
    Long findDraft(@Param("revision") long revision, @Param("input") String input);

    // PostgreSQL returns the committed identity and server-side time for this snapshot.
    @Select(value = """
            INSERT INTO aps_plan(base_id, revision, status, input_json, result_json)
            VALUES (#{baseId}, #{revision}, 'DRAFT', CAST(#{input} AS JSONB), CAST(#{result} AS JSONB))
            RETURNING id
            """, affectData = true)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    long create(@Param("baseId") Long baseId, @Param("revision") long revision,
                @Param("input") String input, @Param("result") String result);

    @Update("UPDATE aps_plan SET status = #{status} WHERE id = #{id}")
    int changeStatus(@Param("id") long id, @Param("status") String status);
}
