package i2f.ai.std.agent;

import i2f.ai.std.agent.event.HitlAgentEvent;
import i2f.ai.std.agent.plugin.HitlAgentPlugin;
import i2f.ai.std.agent.plugin.HitlPipeline;
import i2f.ai.std.agent.plugin.HitlPluginRegistry;
import i2f.ai.std.agent.plugin.IHitlPluginRegistry;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.tool.HitlToolCallApproval;
import i2f.ai.std.agent.tool.HitlToolPreCalledResult;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.mutator.BaseMutator;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * HitlAgent 单会话数据面（Session）
 * <p>
 * 承载单次会话的全量历史消息、工具快照、控制面引用、运行状态、
 * 运行态计数/审批/预执行/回收/结构化结果、待投递队列、单飞控制与事件消费者接线。
 * <p>
 * 除运行时接线字段（runtimeContext / running / mutex / eventConsumers / promptInjector /
 * pendingMessageActionMap / cache / plugins / pluginPipeline / pluginPipelineDirty）外，
 * 其余状态均为 POJO、List、Map 通用结构，便于序列化实现状态外置持久化。
 *
 * @author Ice2Faith
 * @date 2026/12/7 10:01
 * @desc 单 Session 数据面
 */
@Data
@NoArgsConstructor
public class HitlAgentSession implements BaseMutator<HitlAgentSession> {

    // ///////////////////////////////////////////////
    // 基础数据

    /**
     * 会话唯一标识（createSession 创建时生成，32 位小写无连字符 UUID；也是持久化存储的索引键）
     */
    protected String sessionId;

    /**
     * 会话全量历史消息（含 user / system / assistant / tool / summary 及插话）
     */
    protected List<HitlMessage> messageList;

    /**
     * 历史归档消息列表：保存历史截断 / 压缩总结替换时被丢弃的消息（按对象身份去重，深拷贝、追加不覆盖），
     * 保证 historyList + messageList 为完整的全会话消息历史，可追溯、可审计；
     * 控制面 enableKeepHistoryList=false 时不保留（为 null）
     */
    protected List<HitlMessage> historyList;

    /**
     * 最近一轮暴露给模型的工具快照（不含结构化临时工具）
     */
    protected List<ToolDefinition> toolList;

    /**
     * 控制面配置引用
     */
    protected HitlAgentContext context;

    /**
     * 当前运行状态，见 {@link RunStatus}
     */
    protected String runStatus;

    /**
     * runStatus=error 时的异常摘要
     */
    protected String errorMessage;

    // ///////////////////////////////////////////////
    // 待投递队列（统一追加 / 插话，FIFO）

    /**
     * 待投递消息队列：所有外部输入经 append 入队，由驱动在安全边界按 FIFO 消费
     */
    protected List<HitlMessage> pendingMessageList;

    // ///////////////////////////////////////////////
    // 运行态

    /**
     * 当前推理次数
     */
    protected int currentInferCount = 0;

    /**
     * 当前工具调用次数
     */
    protected int currentToolCallCount = 0;

    /**
     * LRU 工具名列表（近使用优先：实际被调用与动态加载的工具提升到头部，语义推荐参与保留；
     * 由 LruToolFilter 按 maxLruToolsCount 裁剪收敛）
     */
    protected List<String> lruToolNames;

    /**
     * 历史回收引用映射（ref:// -> 原始内容）
     */
    protected Map<String, String> recycleMap;

    /**
     * 本轮工具调用审批表（只活一轮，inferRound 末尾清空）
     */
    protected List<HitlToolCallApproval> toolCallApprovalList;

    /**
     * 外部预执行工具结果表（只活一轮，inferRound 末尾清空）
     */
    protected List<HitlToolPreCalledResult> toolPreCalledResultList;

    /**
     * 结构化输出临时工具定义
     */
    protected ToolRawDefinition structureResultTool;

    /**
     * 结构化输出结果
     */
    protected HitlStructureResult structureResult;

    /**
     * 单工具调用次数统计（工具名 -> 次数）
     */
    protected Map<String, Integer> toolCallCountMap;

    /**
     * 单工具同参数失败次数统计（key = name##arguments -> 次数）
     */
    protected Map<String, Integer> toolFailureCountMap;

    /**
     * 当前运行序列的 action（如 summary），控制总结轮独占插话
     */
    protected String activeAction;

    /**
     * 事件序号（随快照保留，从 1 开始单调递增）
     */
    protected long eventSeq;

    /**
     * 用户自定义扩展参数表（参与快照序列化；懒初始化与读写受会话互斥锁保护）
     */
    protected volatile Map<String, Object> extensions;

    /**
     * 会话级内存缓存表（transient，不参与序列化与反序列化；懒初始化与读写受会话互斥锁保护，用于运行期对象复用）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient volatile Map<String, Object> cache;

    // ///////////////////////////////////////////////
    // 运行时接线（不参与快照）

    /**
     * 会话级运行期依赖上下文覆盖（不参与序列化）：
     * 为空时使用所属 Agent 的 runtimeContext；非空时优先使用本上下文（通常为包装 Agent 上下文的委托实现）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient HitlRuntimeContext runtimeContext;

    /**
     * 单飞运行标记（受 mutex 保护）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient volatile boolean running;

    /**
     * 单飞监视器锁（懒创建）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient Object mutex;

    /**
     * 事件消费者列表（懒创建 CopyOnWriteArrayList）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient List<Consumer<HitlAgentEvent>> eventConsumers;

    /**
     * 会话级系统提示词注入器（不参与序列化）：
     * 每轮推理构建模型请求时回调，用于注入额外临时系统提示词
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient HitlPromptInjector promptInjector;

    /**
     * 待投递消息与追加时携带的 action 关联（投递时写入 activeAction，按对象身份匹配）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient Map<HitlMessage, String> pendingMessageActionMap;

    /**
     * 会话级编程式插件注册表（不参与序列化）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient IHitlPluginRegistry plugins = HitlPluginRegistry.EMPTY;

    /**
     * 会话级解析后的不可变插件管线快照（不参与序列化，懒重建）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient HitlPipeline pluginPipeline;

    /**
     * 插件管线是否需要重建（运行时接线或插件注册变化时置位）
     */
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    protected transient volatile boolean pluginPipelineDirty = true;

    public static interface RunStatus {
        /**
         * 驱动运行中
         */
        String running = "running";
        /**
         * 本轮正常结束，等待外部新输入
         */
        String finish = "finish";
        /**
         * 线程中断或控制面中断开关退出
         */
        String interrupted = "interrupted";
        /**
         * 异常退出，详情见 errorMessage
         */
        String error = "error";
        /**
         * 等待工具审批，经 resolveApproval / resume 恢复
         */
        String approval = "approval";
        /**
         * 达到推理次数或工具调用次数上限
         */
        String limited = "limited";
        /**
         * 会话总结完成，经 resume 恢复
         */
        String summary_done = "summary_done";
    }

    /**
     * 生成新的会话标识：32 位小写无连字符 UUID
     */
    public static String newSessionId() {
        return UUID.randomUUID().toString().replace("-", "").toLowerCase();
    }

    /**
     * 获取最后一条历史消息（跳过 null）
     */
    public HitlMessage last() {
        if (messageList == null || messageList.isEmpty()) {
            return null;
        }
        for (int i = messageList.size() - 1; i >= 0; i--) {
            HitlMessage item = messageList.get(i);
            if (item != null) {
                return item;
            }
        }
        return null;
    }

    /**
     * 获取结构化输出结果
     */
    public HitlStructureResult structureResult() {
        return structureResult;
    }

    /**
     * 获取待投递消息队列（只读用途，修改请经 append）
     */
    public List<HitlMessage> pendingMessages() {
        if (pendingMessageList == null) {
            return new ArrayList<>();
        }
        return pendingMessageList;
    }

    /**
     * 获取历史归档消息（只读用途；为 null 时返回空列表）
     */
    public List<HitlMessage> historyMessages() {
        if (historyList == null) {
            return new ArrayList<>();
        }
        return historyList;
    }

    /**
     * 获取历史归档消息列表（懒创建 CopyOnWriteArrayList，供归档写入与只读遍历）
     */
    public List<HitlMessage> historyList() {
        List<HitlMessage> list = this.historyList;
        if (list == null) {
            synchronized (this) {
                list = this.historyList;
                if (list == null) {
                    list = new CopyOnWriteArrayList<>();
                    this.historyList = list;
                }
            }
        }
        return list;
    }

    /**
     * 写入扩展参数（在会话互斥锁内完成，返回当前会话便于链式调用）
     *
     * @param key   扩展键
     * @param value 扩展值
     * @return 当前会话
     */
    public HitlAgentSession extension(String key, Object value) {
        compute(session -> session.getExtension().put(key, value));
        return this;
    }

    /**
     * 获取扩展参数表（非空自动懒初始化，受会话互斥锁保护；已初始化时锁外快速返回）
     */
    public Map<String, Object> getExtension() {
        Map<String, Object> map = this.extensions;
        if (map != null) {
            return map;
        }
        synchronized (mutex()) {
            map = this.extensions;
            if (map == null) {
                map = new HashMap<>();
                this.extensions = map;
            }
            return map;
        }
    }

    /**
     * 获取扩展参数（受会话互斥锁保护；扩展表未初始化时直接返回 null，不进行互斥）
     */
    public Object getExtension(String key) {
        Map<String, Object> map = this.extensions;
        if (map == null) {
            return null;
        }
        synchronized (mutex()) {
            return map.get(key);
        }
    }

    /**
     * 获取扩展参数表（{@link #getExtension()} 的 JavaBean 便捷别名，非空自动懒初始化，受会话互斥锁保护）
     */
    public Map<String, Object> getExtensions() {
        return getExtension();
    }

    /**
     * 获取自定义内存缓存表（非空自动懒初始化，受会话互斥锁保护；已初始化时锁外快速返回）
     */
    public Map<String, Object> cache() {
        Map<String, Object> map = this.cache;
        if (map != null) {
            return map;
        }
        synchronized (mutex()) {
            map = this.cache;
            if (map == null) {
                map = new HashMap<>();
                this.cache = map;
            }
            return map;
        }
    }

    /**
     * 获取自定义内存缓存表（{@link #cache()} 的 JavaBean 便捷别名，非空自动懒初始化，受会话互斥锁保护）
     */
    public Map<String, Object> getCache() {
        return cache();
    }

    /**
     * 写入自定义内存缓存（受会话互斥锁保护，返回当前会话便于链式）
     */
    public HitlAgentSession cache(String key, Object value) {
        compute(session -> session.cache().put(key, value));
        return this;
    }

    /**
     * 获取自定义内存缓存值（受会话互斥锁保护；缓存表未初始化时直接返回 null，不进行互斥）
     */
    public Object getCache(String key) {
        Map<String, Object> map = this.cache;
        if (map == null) {
            return null;
        }
        synchronized (mutex()) {
            return map.get(key);
        }
    }

    /**
     * 设置会话级系统提示词注入器（返回当前会话便于链式）
     */
    public HitlAgentSession promptInjector(HitlPromptInjector promptInjector) {
        this.promptInjector = promptInjector;
        return this;
    }

    /**
     * 获取会话级插件注册表（非空）
     */
    public IHitlPluginRegistry getPlugins() {
        return plugins == null ? HitlPluginRegistry.EMPTY : plugins;
    }

    /**
     * 设置会话级插件注册表（覆盖式，置管线脏标记以便下次驱动重建）
     */
    public void setPlugins(IHitlPluginRegistry plugins) {
        this.plugins = plugins == null ? HitlPluginRegistry.EMPTY : plugins;
        this.pluginPipelineDirty = true;
    }

    /**
     * 获取会话级插件注册表（{@link #getPlugins()} 的便捷别名）
     */
    public IHitlPluginRegistry pluginRegistry() {
        return getPlugins();
    }

    /**
     * 编程式设置会话级插件（覆盖式，返回当前会话便于链式）
     */
    public HitlAgentSession plugins(IHitlPluginRegistry plugins) {
        setPlugins(plugins);
        return this;
    }

    /**
     * 编程式设置会话级插件（覆盖式，返回当前会话便于链式）
     */
    public HitlAgentSession plugins(HitlAgentPlugin... plugins) {
        setPlugins(IHitlPluginRegistry.of(plugins));
        return this;
    }

    /**
     * 编程式追加会话级插件（按 name 合并，同名后者覆盖前者，返回当前会话便于链式）
     */
    public HitlAgentSession addPlugin(HitlAgentPlugin... plugins) {
        setPlugins(IHitlPluginRegistry.merge(getPlugins(), IHitlPluginRegistry.of(plugins)));
        return this;
    }

    /**
     * 注册事件消费者（返回当前会话便于链式）
     */
    public HitlAgentSession onEvent(Consumer<HitlAgentEvent> consumer) {
        if (consumer == null) {
            return this;
        }
        eventConsumers().add(consumer);
        return this;
    }

    /**
     * 移除事件消费者（返回当前会话便于链式）
     */
    public HitlAgentSession offEvent(Consumer<HitlAgentEvent> consumer) {
        if (consumer == null) {
            return this;
        }
        List<Consumer<HitlAgentEvent>> list = this.eventConsumers;
        if (list != null) {
            list.remove(consumer);
        }
        return this;
    }

    /**
     * 发射事件：分配会话内递增 seq，同步同线程按注册顺序分发；单个消费者异常被隔离，不影响其他消费者与推理流程
     */
    public void fireEvent(HitlAgentEvent event) {
        if (event == null) {
            return;
        }
        long seq;
        synchronized (this) {
            seq = ++eventSeq;
        }
        event.setSeq(seq);
        if (event.getTimestamp() <= 0) {
            event.setTimestamp(System.currentTimeMillis());
        }
        List<Consumer<HitlAgentEvent>> consumers = this.eventConsumers;
        if (consumers == null || consumers.isEmpty()) {
            return;
        }
        for (Consumer<HitlAgentEvent> consumer : consumers) {
            if (consumer == null) {
                continue;
            }
            try {
                consumer.accept(event);
            } catch (Throwable ignored) {
                // 消费者异常隔离，避免单个消费者影响其他消费者与推理流程
            }
        }
    }

    /**
     * 获取事件消费者列表（懒创建 CopyOnWriteArrayList）
     */
    public List<Consumer<HitlAgentEvent>> eventConsumers() {
        List<Consumer<HitlAgentEvent>> list = this.eventConsumers;
        if (list == null) {
            synchronized (this) {
                list = this.eventConsumers;
                if (list == null) {
                    list = new CopyOnWriteArrayList<>();
                    this.eventConsumers = list;
                }
            }
        }
        return list;
    }

    /**
     * 获取单飞监视器锁（懒创建）
     */
    public Object mutex() {
        Object lock = this.mutex;
        if (lock == null) {
            synchronized (this) {
                lock = this.mutex;
                if (lock == null) {
                    lock = new Object();
                    this.mutex = lock;
                }
            }
        }
        return lock;
    }

    /**
     * 在会话互斥锁保护下执行消费逻辑（传入当前会话）
     *
     * @param consumer 锁内消费逻辑，可为 null（直接返回）
     */
    public void compute(Consumer<HitlAgentSession> consumer) {
        if (consumer == null) {
            return;
        }
        synchronized (mutex()) {
            consumer.accept(this);
        }
    }

    /**
     * 在会话互斥锁保护下执行计算并返回结果（传入当前会话）
     *
     * @param function 锁内计算逻辑，不能为 null
     * @param <T>      结果类型
     * @return 计算结果
     */
    public <T> T computeResult(Function<HitlAgentSession, T> function) {
        if (function == null) {
            throw new IllegalArgumentException("function must not be null!");
        }
        synchronized (mutex()) {
            return function.apply(this);
        }
    }

    /**
     * 获取待投递消息 action 关联表（懒创建，按对象身份匹配）
     */
    public Map<HitlMessage, String> pendingMessageActionMap() {
        Map<HitlMessage, String> map = this.pendingMessageActionMap;
        if (map == null) {
            synchronized (this) {
                map = this.pendingMessageActionMap;
                if (map == null) {
                    map = new IdentityHashMap<>();
                    this.pendingMessageActionMap = map;
                }
            }
        }
        return map;
    }

}
