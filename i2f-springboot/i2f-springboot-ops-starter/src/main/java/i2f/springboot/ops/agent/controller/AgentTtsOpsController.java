package i2f.springboot.ops.agent.controller;

import i2f.springboot.ops.agent.data.AgentOperateDto;
import i2f.springboot.ops.common.OpsConsts;
import i2f.springboot.ops.common.OpsSecureDto;
import i2f.springboot.ops.common.OpsSecureReturn;
import i2f.springboot.ops.common.OpsSecureTransfer;
import i2f.springboot.ops.openai.tool.impl.TmpFileTools;
import i2f.springboot.ops.openai.tts.cmd.CommandTtsSpeaker;
import i2f.springboot.ops.openai.tts.qwen.QwenAudioTtsWebSocket;
import i2f.springboot.ops.openai.tts.qwen.QwenTtsProperties;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Agent 模块 TTS 控制器（复用 openai 包的千问 TTS 与服务端播放能力）
 * <p>
 * 端点路径（相对 /ops/agent）：/tts/qwen/generate、/tts/server/speak；
 * 文件流使用 try-with-resources 释放。
 *
 * @author Ice2Faith
 * @date 2026/12/16
 * @desc Agent TTS 控制器
 */
@ConditionalOnExpression("${i2f.springboot.ops.agent.enable:false}")
@EnableConfigurationProperties({
        QwenTtsProperties.class
})
@Slf4j
@Data
@NoArgsConstructor
@Controller
@RequestMapping(OpsConsts.SPEL_BASE_URL + "/agent")
public class AgentTtsOpsController {

    /**
     * ops 安全传输器（加解密请求/响应）
     */
    @Autowired
    protected OpsSecureTransfer transfer;

    /**
     * 千问 TTS 配置（url/apiKey/model/voice）
     */
    @Autowired
    private QwenTtsProperties qwenTtsProperties;

    /**
     * 临时文件工具（可选，用于保存生成的音频文件）
     */
    @Autowired(required = false)
    private TmpFileTools tmpFileTools;

    /**
     * Spring 应用上下文（用于收集可用的服务端播报器 Bean）
     */
    @Autowired
    protected ApplicationContext applicationContext;

    /**
     * 千问 TTS 生成：按换行拆分文本段落，生成音频并保存为临时文件
     */
    @PostMapping("/tts/qwen/generate")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> qwenTts(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            if (tmpFileTools == null) {
                throw new IllegalStateException("manager not enable tmp file upload feature.");
            }
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            String ttsContent = req == null ? null : req.getTtsContent();
            if (ttsContent == null || ttsContent.trim().isEmpty()) {
                throw new IllegalArgumentException("ttsContent must not be empty!");
            }

            List<String> inputs = Arrays.asList(ttsContent.split("\n+"));
            QwenAudioTtsWebSocket socket = QwenAudioTtsWebSocket.create(
                    qwenTtsProperties.getUrl(), qwenTtsProperties.getApiKey(), inputs);
            String model = qwenTtsProperties.getModel();
            if (model != null && !model.isEmpty()) {
                socket.setModel(model);
            }
            String voice = qwenTtsProperties.getVoice();
            if (voice != null && !voice.isEmpty()) {
                socket.setVoice(voice);
            }

            File mp3File = socket.start().await();
            TmpFileTools.UploadTmpFileMetadata metadata;
            try (InputStream is = new FileInputStream(mp3File)) {
                metadata = tmpFileTools.saveFile(is, mp3File.getName());
            }
            return transfer.success(metadata);
        } catch (Throwable e) {
            log.warn("agent qwen tts error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    /**
     * 服务端 TTS 播放：按 prior 倒序调用全部可用播报器，返回是否至少解析到一个播报器
     */
    @PostMapping("/tts/server/speak")
    @ResponseBody
    public OpsSecureReturn<OpsSecureDto> speak(@RequestBody OpsSecureDto reqDto) throws Exception {
        try {
            AgentOperateDto req = transfer.recv(reqDto, AgentOperateDto.class);
            String ttsContent = req == null ? null : req.getTtsContent();

            List<CommandTtsSpeaker> speakers = collectAvailableSpeakers();
            boolean resolved = false;
            for (CommandTtsSpeaker speaker : speakers) {
                speaker.speak(ttsContent);
                resolved = true;
            }
            return transfer.success(resolved);
        } catch (Throwable e) {
            log.warn("agent server speak tts error: " + e.getMessage(), e);
            return transfer.error(e);
        }
    }

    /**
     * 收集可用的服务端播报器，按 prior 倒序
     */
    protected List<CommandTtsSpeaker> collectAvailableSpeakers() {
        List<CommandTtsSpeaker> list = new ArrayList<>();
        try {
            String[] names = applicationContext.getBeanNamesForType(CommandTtsSpeaker.class);
            for (String name : names) {
                CommandTtsSpeaker speaker = (CommandTtsSpeaker) applicationContext.getBean(name);
                if (speaker.available()) {
                    list.add(speaker);
                }
            }
        } catch (Exception e) {
            log.debug("collect tts speakers error: " + e.getMessage(), e);
        }
        Comparator<CommandTtsSpeaker> comparing = Comparator.comparing(CommandTtsSpeaker::prior);
        list.sort(comparing.reversed());
        return list;
    }
}
