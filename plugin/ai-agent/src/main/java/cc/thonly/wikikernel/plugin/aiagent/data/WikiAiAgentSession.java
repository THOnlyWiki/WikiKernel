package cc.thonly.wikikernel.plugin.aiagent.data;

import cc.thonly.wikikernel.common.data.DbColumn;
import cc.thonly.wikikernel.common.data.DbType;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** Durable server-side AI session snapshot. */
@Data
@TableName("wiki_ai_agent_session")
@AllArgsConstructor
@NoArgsConstructor
public class WikiAiAgentSession {
    @TableId(type = IdType.AUTO)
    @DbColumn
    private Long id;

    @DbColumn(nullable = false, length = 64, unique = true)
    private String sessionId;

    @DbColumn(nullable = false)
    private Long userId;

    @DbColumn(nullable = false)
    private LocalDateTime createdAt;

    @DbColumn(nullable = false)
    private LocalDateTime updatedAt;

    @DbColumn(type = DbType.TEXT)
    private String payload; // Legacy TEXT, cleared when migrating to the new column.

    @DbColumn(type = DbType.LONGTEXT)
    private String snapshot;

    @DbColumn(length = 160)
    private String chatTitle;

    @DbColumn
    private Integer pendingCount;
}
