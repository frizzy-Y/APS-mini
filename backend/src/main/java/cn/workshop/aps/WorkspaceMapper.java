package cn.workshop.aps;

import org.apache.ibatis.annotations.*;

@Mapper
public interface WorkspaceMapper {
    record Row(long revision, String inputJson, Long publishedId) {}

    @Insert("""
            INSERT INTO aps_workspace(id,input_json) VALUES (1,CAST(#{json} AS JSONB))
            ON CONFLICT(id) DO NOTHING
            """)
    int initialize(@Param("json") String json);

    @Select("SELECT revision, input_json::text, published_id FROM aps_workspace WHERE id=1")
    Row current();

    @Select("SELECT revision, input_json::text, published_id FROM aps_workspace WHERE id=1 FOR UPDATE")
    Row lock();

    @Update("""
            UPDATE aps_workspace SET revision=revision+1, input_json=CAST(#{input} AS JSONB), published_id=#{publishedId}
            WHERE id=1
            """)
    int replace(@Param("input") String input, @Param("publishedId") Long publishedId);
}
