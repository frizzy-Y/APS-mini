package cn.workshop.aps;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

@TableName("aps_plan")
public class PlanRow {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long baseId;
    private long revision;
    private String status;
    private String inputJson;
    private String resultJson;
    private OffsetDateTime createdAt;

    public Long getId() { return id; }
    public Long getBaseId() { return baseId; }
    public long getRevision() { return revision; }
    public String getStatus() { return status; }
    public String getInputJson() { return inputJson; }
    public String getResultJson() { return resultJson; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
}
