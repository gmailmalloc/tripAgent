package trip.application.config;

import lombok.Value;

/**
 * 同一容器的意图识别、行程规划和记忆提取共用一份不可变提示词配置。
 */
@Value
public class AgentPrompts {
    /**
     * 指导模型从本轮原文提取意图、变更建议及授权依据。
     */
    private String intent;

    /**
     * 指导规划模型依据当前目标和工具回执选择下一步动作。
     */
    private String planning;

    /**
     * 指导模型从历史原文中提取带来源的偏好变更。
     */
    private String memory;
}
