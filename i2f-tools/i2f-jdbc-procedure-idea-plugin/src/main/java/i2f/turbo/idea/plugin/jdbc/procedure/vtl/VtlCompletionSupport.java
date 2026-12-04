package i2f.turbo.idea.plugin.jdbc.procedure.vtl;

import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.lang.ASTNode;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.tree.IElementType;
import com.intellij.velocity.psi.VtlElementTypes;
import com.intellij.velocity.psi.reference.VtlReferenceExpression;
import i2f.turbo.idea.plugin.jdbc.procedure.XProc4jConsts;
import i2f.turbo.idea.plugin.jdbc.procedure.completion.CompletionHelper;

import java.util.Set;

/**
 * VTL 变量补全实现。
 * <p>
 * 本类直接链接 com.intellij.velocity.* 类型，只能由 {@link VtlPsiSupport} 在 velocity 插件可用时反射访问，
 * 其它类禁止静态引用本类，否则无 velocity 插件时会导致 NoClassDefFoundError。
 *
 * @author Ice2Faith
 * @desc VTL 注入片段内 ${} / $!{} 变量补全
 */
public final class VtlCompletionSupport {

    /**
     * 向上查找引用表达式节点的最大层级，避免异常语法下过度遍历
     */
    public static final int MAX_ANCESTOR_DEPTH = 4;

    private VtlCompletionSupport() {
    }

    public static boolean tryComplete(CompletionParameters parameters, PsiElement position, CompletionResultSet result) {
        if (position == null) {
            return false;
        }
        ASTNode node = position.getNode();
        if (node == null) {
            return false;
        }
        // 只有光标落在变量名的标识符上才补全，$ / ${ / } / . 等符号交给 VTL 自身处理
        IElementType type = node.getElementType();
        if (type != VtlElementTypes.IDENTIFIER) {
            return false;
        }
        VtlReferenceExpression expression = findReferenceExpression(position);
        if (expression == null) {
            return false;
        }
        // $foo.bar 这类限定符之后的属性补全，交给 VTL 自身的解析结果
        if (expression.hasQualifier()) {
            return false;
        }
        // 形如 $foo($bar) 的函数参数场景不参与变量补全
        PsiElement nameElement = expression.getReferenceNameElement();
        if (nameElement != null && !isSelfOrAncestor(nameElement, position)) {
            return false;
        }
        // 控制遍历频率，避免CPU过高
        Set<String> completions = CompletionHelper.getXmlFileVariablesFast(position);
//        log.warn("xml-vtl-completions:" + completions);
        if (completions == null || completions.isEmpty()) {
            return false;
        }
        // ${} / $!{} 的括号已经存在，这里只需要补齐变量名本身
        // 注意：这里不调用 result.stopHere()，保留 VTL 自身的 #foreach / #set 等变量补全
        for (String attr : completions) {
            result.addElement(LookupElementBuilder.create(attr).withIcon(XProc4jConsts.ICON));
        }
        return true;
    }

    private static VtlReferenceExpression findReferenceExpression(PsiElement position) {
        PsiElement elem = position;
        for (int i = 0; i < MAX_ANCESTOR_DEPTH && elem != null; i++) {
            if (elem instanceof VtlReferenceExpression) {
                return (VtlReferenceExpression) elem;
            }
            elem = elem.getParent();
        }
        return null;
    }

    private static boolean isSelfOrAncestor(PsiElement ancestor, PsiElement position) {
        PsiElement elem = position;
        for (int i = 0; i < MAX_ANCESTOR_DEPTH && elem != null; i++) {
            if (elem == ancestor) {
                return true;
            }
            elem = elem.getParent();
        }
        // 同一段文本可能被多个 PSI 节点包装，退化为文本范围包含判断
        TextRange ancestorRange = ancestor.getTextRange();
        TextRange positionRange = position.getTextRange();
        if (ancestorRange == null || positionRange == null) {
            return false;
        }
        return ancestorRange.contains(positionRange);
    }
}
