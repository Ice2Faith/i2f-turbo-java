package i2f.turbo.idea.plugin.funic.lang.action;

import com.intellij.lang.Language;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.*;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorProvider;
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.LightVirtualFile;
import i2f.extension.antlr4.script.funic.grammar.FunicParser;
import i2f.extension.antlr4.script.funic.lang.Funic;
import i2f.extension.antlr4.script.tiny.impl.context.TinyScriptFunctions;
import i2f.jdbc.procedure.context.ContextFunctions;
import i2f.turbo.idea.plugin.funic.FunicConsts;
import i2f.turbo.idea.plugin.funic.FunicFileType;
import i2f.turbo.idea.plugin.funic.FunicLanguage;
import i2f.turbo.idea.plugin.groovy.action.GroovyTestAction;
import i2f.turbo.idea.plugin.inject.utils.JsonUtils;
import i2f.turbo.idea.plugin.utils.IdeaExceptionUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class FunicTestAction extends AnAction {
    public static final Logger log = Logger.getInstance(FunicTestAction.class);

    static {
        Funic.registryMethods(TinyScriptFunctions.INSTANCE);
        Funic.registryMethods(ContextFunctions.INSTANCE);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        if (project == null) {
            return;
        }
        Editor editor = event.getData(CommonDataKeys.EDITOR);
        String selectedText = null;
        if (editor != null) {
            selectedText = editor.getSelectionModel().getSelectedText();
        }
        if (selectedText == null) {
            selectedText = "";
        }

        PsiElement psiElement = event.getData(CommonDataKeys.PSI_ELEMENT);
        if (psiElement == null) {
            psiElement = event.getData(LangDataKeys.PSI_ELEMENT);
        }
        if (psiElement == null) {
            if (editor != null) {
                try {
                    Point mousePosition = editor.getContentComponent().getMousePosition();

                    if (mousePosition != null) {
                        LogicalPosition logicalPos = editor.xyToLogicalPosition(mousePosition);
                        int offset = editor.logicalPositionToOffset(logicalPos);

                        PsiFile psiFile = event.getData(CommonDataKeys.PSI_FILE);
                        if (psiFile != null) {
                            psiElement = psiFile.findElementAt(offset);
                        }
                    }
                } catch (Exception e) {
                    // ignore
                }
            }
        }

        GroovyTestAction.ConvertDialog dialog = new GroovyTestAction.ConvertDialog(project, editor, psiElement, selectedText);
        dialog.show();
    }


    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    public static class ConvertDialog extends DialogWrapper {
        private Project project;
        private Editor editor;
        private PsiElement psiElement;

        private String initialText;
        private LightVirtualFile virtualFile;
        private FileEditor fileEditor;
        private Editor inputArea;
        private JTextArea outputArea;
        private JButton parseButton;
        private JButton evalButton;

        public ConvertDialog(Project project, Editor editor, PsiElement psiElement, String initialText) {
            super(project);
            this.project = project;
            this.editor = editor;
            this.psiElement = psiElement;
            this.initialText = initialText;
            init(); // 初始化对话框
            setTitle(FunicConsts.LANGUAGE_ID + " Test UI");
        }

        @Override
        protected @Nullable JComponent createCenterPanel() {
            JPanel mainPanel = new JPanel(new GridBagLayout());
            mainPanel.setPreferredSize(new Dimension(720, 480));

            GridBagConstraints gbc = new GridBagConstraints();
            gbc.fill = GridBagConstraints.HORIZONTAL;
            gbc.insets = new Insets(5, 5, 5, 5);
            gbc.gridx = 0;
            gbc.weightx = 1.0;

            // --- 第一行：输入框 ---
            gbc.gridy = 0;
            gbc.fill = GridBagConstraints.BOTH;
            gbc.weighty = 5.0; // 让输出框占据剩余垂直空间
            JLabel inputLabel = new JLabel("Input:");

            Language language = FunicLanguage.INSTANCE;
            FileType fileType = language.getAssociatedFileType();
            if (fileType == null) {
                fileType = FunicFileType.INSTANCE;
            }

            JComponent editorComponent = null;

            virtualFile = new LightVirtualFile("Virtual." + FunicConsts.FILE_EXTENSION, fileType, initialText == null ? "" : initialText);
            virtualFile.setWritable(true);

            // 2. 找到该文件类型对应的默认 FileEditorProvider (通常是 TextEditorProvider)
            List<FileEditorProvider> providers = FileEditorProviderManager.getInstance().getProviderList(project, virtualFile);

            if (providers != null && !providers.isEmpty()) {
                fileEditor = providers.get(0).createEditor(project, virtualFile);
                editorComponent = fileEditor.getComponent();
            } else {
                // 2. 创建可编辑的 Document 和 Editor
                // 初始内容设为空字符串，createEditor 的最后一个参数 false 表示【可编辑】
                Document document = EditorFactory.getInstance().createDocument(initialText == null ? "" : initialText);
                inputArea = EditorFactory.getInstance().createEditor(document, project, fileType, false);

                // 3. 配置编辑器设置（开启行号、折叠、软换行等）
                EditorSettings settings = inputArea.getSettings();
                settings.setLineNumbersShown(true);
                settings.setFoldingOutlineShown(true);
                settings.setAdditionalColumnsCount(3);
                settings.setAdditionalLinesCount(3);
                settings.setUseSoftWraps(true); // 开启软换行，提升编辑体验
                settings.setLanguageSupplier(() -> language);
                settings.setWheelFontChangeEnabled(true);

                // 4. 显式设置语法高亮（确保高亮与 Language 完美匹配）
                if (inputArea instanceof EditorEx) {
                    EditorEx editorEx = (EditorEx) inputArea;
                    editorEx.setHighlighter(
                            EditorHighlighterFactory.getInstance().createEditorHighlighter(project, fileType)
                    );
                }

                editorComponent = inputArea.getComponent();
            }


            JScrollPane inputScrollPane = new JScrollPane(editorComponent);

            JPanel inputRow = new JPanel(new BorderLayout(5, 0));
            inputRow.setPreferredSize(new Dimension(720, 480));
            inputRow.add(inputLabel, BorderLayout.NORTH);
            inputRow.add(inputScrollPane, BorderLayout.CENTER);
            mainPanel.add(inputRow, gbc);


            // --- 第二行：单选框组 + 转换按钮 ---
            gbc.gridy = 1;
            gbc.fill = GridBagConstraints.BOTH;
            gbc.weighty = 1.0; // 让输出框占据剩余垂直空间


            parseButton = new JButton("Parse");
            evalButton = new JButton("Eval");

            // 布局第二行
            JPanel actionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
            actionPanel.add(parseButton);
            actionPanel.add(evalButton);

            JPanel actionRow = new JPanel(new BorderLayout(10, 0));
            actionRow.add(actionPanel, BorderLayout.CENTER);

            mainPanel.add(actionRow, gbc);

            // --- 第三行：输出框 ---
            gbc.gridy = 2;
            gbc.fill = GridBagConstraints.BOTH;
            gbc.weighty = 4.0; // 让输出框占据剩余垂直空间
            JLabel outputLabel = new JLabel("Output:");
            outputArea = new JTextArea(5, 20);
            outputArea.setLineWrap(true);
            outputArea.setWrapStyleWord(true);
            outputArea.setEditable(false); // 只读
            outputArea.setBackground(UIManager.getColor("TextField.background")); // 保持背景色一致

            JScrollPane outputScrollPane = new JScrollPane(outputArea);

            JPanel outputRow = new JPanel(new BorderLayout(5, 0));
            outputRow.add(outputLabel, BorderLayout.NORTH);
            outputRow.add(outputScrollPane, BorderLayout.CENTER);
            mainPanel.add(outputRow, gbc);

            // --- 绑定按钮事件 ---
            parseButton.addActionListener(this::onParseClicked);
            evalButton.addActionListener(this::onEvalClicked);

            return mainPanel;
        }

        @Override
        protected @NotNull Action[] createActions() {
            return new Action[]{this.getOKAction()};
        }

        @Override
        protected void dispose() {
            if (fileEditor != null) {
                fileEditor.dispose();
                fileEditor = null;
            }
            if (virtualFile != null) {
                virtualFile = null;
            }
            if (inputArea != null) {
                EditorFactory.getInstance().releaseEditor(inputArea);
                inputArea = null;
            }
            super.dispose();
        }

        public String getEditorText() {
            if (fileEditor != null) {
                Document document = FileDocumentManager.getInstance().getDocument(virtualFile);
                return document.getText();
            }
            return inputArea.getDocument().getText();
        }

        /**
         * 处理转换按钮点击事件
         */
        private void onParseClicked(ActionEvent e) {
            String sourceText = getEditorText();
            if (sourceText == null || sourceText.trim().isEmpty()) {
                outputArea.setText("Please input text!");
                return;
            }

            try {
                FunicParser.RootContext ctx = Funic.parse(sourceText);
                String result = "parse success !\nchild count:" + ctx.getChildCount();
                outputArea.setText(result);
            } catch (Throwable ex) {
                StringWriter writer = new StringWriter();
                PrintWriter pw = new PrintWriter(writer);
                pw.println("parse error :\n" + ex.getClass() + " : " + ex.getMessage());
                pw.println(IdeaExceptionUtil.getThrowableStackTraceText(ex));
                pw.flush();
                outputArea.setText(writer.toString());
            }
        }

        private void onEvalClicked(ActionEvent e) {
            String sourceText = getEditorText();
            if (sourceText == null || sourceText.trim().isEmpty()) {
                outputArea.setText("Please input text!");
                return;
            }

            try {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("project", project);
                params.put("editor", editor);
                params.put("psiElement", psiElement);
                Object output = Funic.script(sourceText, params);
                String result = "eval success !\nresult type:\n" + (output == null ? null : output.getClass().getSimpleName());
                try {
                    result += "\nresult:" + JsonUtils.toPrettyJson(output);
                } catch (Exception ex) {

                }
                try {
                    result += "\nparams:" + JsonUtils.toPrettyJson(params);
                } catch (Exception ex) {

                }
                outputArea.setText(result);
            } catch (Throwable ex) {
                StringWriter writer = new StringWriter();
                PrintWriter pw = new PrintWriter(writer);
                pw.println("eval error :\n" + ex.getClass() + " : " + ex.getMessage());
                pw.println(IdeaExceptionUtil.getThrowableStackTraceText(ex));
                pw.flush();
                outputArea.setText(writer.toString());
            }
        }

    }
}
