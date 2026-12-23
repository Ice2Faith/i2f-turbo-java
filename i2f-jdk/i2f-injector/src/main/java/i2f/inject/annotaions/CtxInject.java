package i2f.inject.annotaions;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;


/**
 * @author Ice2Faith
 * @date 2026/12/23 16:38
 * @desc
 */
@Target({
        ElementType.PARAMETER,
        ElementType.FIELD,
})
@Retention(RetentionPolicy.RUNTIME)
public @interface CtxInject {
    boolean required() default true;
}
