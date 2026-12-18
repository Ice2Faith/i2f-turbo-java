package i2f.ai.std.service.annotations;


import i2f.ai.std.agent.AiAgent;
import i2f.ai.std.agent.hitl.HitlAgent;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;


/**
 * @author Ice2Faith
 * @date 2026/3/30 8:51
 * @desc
 */
@Target({ElementType.METHOD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface AiAgents {

    String value() default "";

    /**
     * HitlAgent 实现类（声明式服务处理器仅处理此字段）
     */
    Class<? extends HitlAgent> hitlClass() default HitlAgent.class;

    /**
     * 旧的 AiAgent 实现类，暂时保留保证编译，待 HitlAgent 完全稳定后移除
     */
    @Deprecated
    Class<? extends AiAgent> clazz() default AiAgent.class;
}
