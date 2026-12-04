package com.example.ylysh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 一次智能体问答的轨迹：问句、通道、工具、事实校验结果。
 * <p>
 * 只记"做了什么、结果如何"，不记模型思维过程。用途有两个：
 * <ul>
 *   <li>质量复盘：差评样本能顺着 id 找到当时到底查了哪些数据；</li>
 *   <li>离线回归：把一段时间内的轨迹按 {@link com.example.ylysh.agent.AgentTrajectoryScorer}
 *       聚合，得到模型通道的漏查率、事实通过率等指标，改提示词前后可比。</li>
 * </ul>
 */
@Data
@TableName("agent_trajectory")
public class AgentTrajectory {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long elderId;

    private Long userId;

    private String sessionId;

    /** 用户原问题，截断到 500 字 */
    private String question;

    /** 角色键 */
    private String role;

    /** 应答通道，如「MaaS · Function Calling」 */
    private String channel;

    /** 本地规划出的应查工具，逗号分隔 */
    private String plannedTools;

    /** 实际执行成功的工具，逗号分隔 */
    private String executedTools;

    /** 执行失败的工具，逗号分隔 */
    private String failedTools;

    /** 1 通过 / 0 未通过 */
    private Integer grounded;

    /** 挂错指标的数字，形如 65->依从率 */
    private String misattributed;

    /** 答复原文，供人工复核 */
    private String replyText;

    private Integer replyLength;

    private Integer latencyMs;

    private LocalDateTime createdAt;
}
