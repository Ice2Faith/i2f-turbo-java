package i2f.turbo.idea.plugin.jdbc.procedure.vtl;

import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.PsiElement;

import java.lang.reflect.Method;

/**
 * VTL PSI 能力的隔离入口。
 * <p>
 * 本类刻意不引用 com.intellij.velocity.* 中的任何类型：Velocity（VTL）属于 Ultimate 订阅功能，
 * 自 2025.3 Unified 发行版起，没有订阅时该插件会被禁用，
 * 此时如果直接链接 VTL 类会抛 NoClassDefFoundError，进而拖垮整个插件的类加载。
 * 因此所有 VTL 相关实现都放在 {@link VtlCompletionSupport} 中，仅在 velocity 插件可用时反射加载。
 *
 * @author Ice2Faith
 * @desc VTL 能力探针与反射桥接，保证无 velocity 插件时插件本体仍可加载
 */
public final class VtlPsiSupport {
    public static final Logger log = Logger.getInstance(VtlPsiSupport.class);

    public static final String VELOCITY_PLUGIN_ID = "com.intellij.velocity";
    public static final String VTL_LANGUAGE_ID = "VTL";
    public static final String VTL_REFERENCE_EXPRESSION_CLASS = "com.intellij.velocity.psi.reference.VtlReferenceExpression";
    public static final String VTL_COMPLETION_SUPPORT_CLASS = "i2f.turbo.idea.plugin.jdbc.procedure.vtl.VtlCompletionSupport";

    private static volatile boolean initialized = false;
    private static volatile Class<? extends PsiElement> vtlReferenceExpressionType = null;
    private static volatile Method completionMethod = null;

    private VtlPsiSupport() {
    }

    /**
     * VTL PSI（velocity 插件）是否可用，不可用时 VTL 相关补全直接跳过
     */
    public static boolean isAvailable() {
        if (!initialized) {
            init();
        }
        return vtlReferenceExpressionType != null && completionMethod != null;
    }

    /**
     * VTL 引用表达式节点类型（com.intellij.velocity.psi.reference.VtlReferenceExpression），不可用时返回 null
     */
    public static Class<? extends PsiElement> vtlReferenceExpressionType() {
        if (!initialized) {
            init();
        }
        return vtlReferenceExpressionType;
    }

    /**
     * 尝试进行 VTL 变量补全，返回 true 表示已经处理，调用方应结束本次补全
     */
    public static boolean tryComplete(CompletionParameters parameters, PsiElement position, CompletionResultSet result) {
        if (!isAvailable()) {
            return false;
        }
        try {
            return (Boolean) completionMethod.invoke(null, parameters, position, result);
        } catch (Throwable e) {
            log.warn("vtl-completion error:" + e.getClass() + " : " + e.getMessage());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static synchronized void init() {
        if (initialized) {
            return;
        }
        try {
            ClassLoader classLoader = VtlPsiSupport.class.getClassLoader();
            Class<?> referenceType = Class.forName(VTL_REFERENCE_EXPRESSION_CLASS, false, classLoader);
            vtlReferenceExpressionType = (Class<? extends PsiElement>) referenceType;
            Class<?> supportType = Class.forName(VTL_COMPLETION_SUPPORT_CLASS, true, classLoader);
            completionMethod = supportType.getDeclaredMethod("tryComplete",
                    CompletionParameters.class, PsiElement.class, CompletionResultSet.class);
        } catch (Throwable e) {
            vtlReferenceExpressionType = null;
            completionMethod = null;
            log.info("vtl psi support unavailable (plugin " + VELOCITY_PLUGIN_ID + " not loaded), "
                    + "vtl completion is disabled: " + e);
        } finally {
            initialized = true;
        }
    }
}
