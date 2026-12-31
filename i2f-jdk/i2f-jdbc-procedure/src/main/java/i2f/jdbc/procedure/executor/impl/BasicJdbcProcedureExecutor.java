package i2f.jdbc.procedure.executor.impl;

import i2f.bindsql.BindSql;
import i2f.bindsql.count.CountWrappers;
import i2f.bindsql.count.ICountWrapper;
import i2f.bindsql.page.IPageWrapper;
import i2f.bindsql.page.PageWrappers;
import i2f.clock.SystemClock;
import i2f.context.impl.ListableNamingContext;
import i2f.context.std.INamingContext;
import i2f.convert.obj.ObjectConvertor;
import i2f.database.type.DatabaseType;
import i2f.environment.impl.ListableDelegateEnvironment;
import i2f.environment.std.IEnvironment;
import i2f.invokable.method.IMethod;
import i2f.jdbc.JdbcResolver;
import i2f.jdbc.data.QueryColumn;
import i2f.jdbc.data.QueryResult;
import i2f.jdbc.procedure.annotations.JdbcProcedureComponent;
import i2f.jdbc.procedure.annotations.JdbcProcedureFunction;
import i2f.jdbc.procedure.consts.*;
import i2f.jdbc.procedure.context.ContextHolder;
import i2f.jdbc.procedure.context.JdbcProcedureContext;
import i2f.jdbc.procedure.context.ProcedureMeta;
import i2f.jdbc.procedure.context.impl.DefaultJdbcProcedureContext;
import i2f.jdbc.procedure.datasource.DataSourceProvider;
import i2f.jdbc.procedure.datasource.impl.NamingContextDataSourceProvider;
import i2f.jdbc.procedure.event.XProc4jEvent;
import i2f.jdbc.procedure.event.XProc4jEventHandler;
import i2f.jdbc.procedure.event.XProc4jEventListener;
import i2f.jdbc.procedure.event.impl.ContextXProc4jEventHandler;
import i2f.jdbc.procedure.executor.*;
import i2f.jdbc.procedure.executor.event.*;
import i2f.jdbc.procedure.log.JdbcProcedureLogger;
import i2f.jdbc.procedure.log.impl.DefaultJdbcProcedureLogger;
import i2f.jdbc.procedure.node.ExecutorNode;
import i2f.jdbc.procedure.node.event.XmlExecUseTimeEvent;
import i2f.jdbc.procedure.node.impl.*;
import i2f.jdbc.procedure.parser.JdbcProcedureParser;
import i2f.jdbc.procedure.parser.data.XmlNode;
import i2f.jdbc.procedure.reporter.IGrammarReporter;
import i2f.jdbc.procedure.reporter.impl.BasicGrammarReporter;
import i2f.jdbc.procedure.script.EvalScriptProvider;
import i2f.jdbc.procedure.signal.SignalException;
import i2f.jdbc.procedure.signal.impl.ControlSignalException;
import i2f.jdbc.procedure.signal.impl.NotFoundSignalException;
import i2f.jdbc.procedure.signal.impl.ThrowSignalException;
import i2f.jdbc.procedure.util.JdbcProcedureUtil;
import i2f.jdbc.proxy.xml.mybatis.data.MybatisMapperNode;
import i2f.jdbc.proxy.xml.mybatis.inflater.MybatisMapperInflater;
import i2f.jdbc.proxy.xml.mybatis.parser.MybatisMapperParser;
import i2f.lock.ILockProvider;
import i2f.lru.CachedSupplier;
import i2f.lru.LruMap;
import i2f.lru.WeakStackRetrieveCacheProvider;
import i2f.page.ApiOffsetSize;
import i2f.reference.Reference;
import i2f.reflect.ReflectResolver;
import i2f.reflect.vistor.Visitor;
import i2f.text.StringUtils;
import i2f.typeof.TypeOf;
import i2f.uid.SnowflakeLongUid;
import lombok.Data;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * @author Ice2Faith
 * @date 2025/1/20 14:40
 */
@Data
public class BasicJdbcProcedureExecutor implements JdbcProcedureExecutor, EvalScriptProvider {
    protected final AtomicBoolean initialized = new AtomicBoolean(false);
    public static transient final LruMap<String, Object> staticLru = new LruMap<>(4096);
    protected transient final LruMap<String, Object> executorLru = new LruMap<>(4096);

    public static transient final ReentrantLock jvmLock = new ReentrantLock();
    protected final ReentrantLock executorLock = new ReentrantLock();

    protected transient final AtomicReference<ProcedureNode> procedureNodeHolder = new AtomicReference<>();
    protected final ConcurrentHashMap<String, CopyOnWriteArrayList<ExecutorNode>> nodes = new ConcurrentHashMap<>();
    protected final ConcurrentHashMap<String, FeatureFunction> featuresMap = new ConcurrentHashMap<>();
    protected final CopyOnWriteArrayList<EvalScriptProvider> evalScriptProviders = new CopyOnWriteArrayList<>();
    protected final ConcurrentHashMap<String, ILockProvider> lockProviders = new ConcurrentHashMap<>();
    protected final CopyOnWriteArrayList<String> primaryDatasourceNames = new CopyOnWriteArrayList<>();
    protected final AtomicBoolean debug = new AtomicBoolean(true);
    protected volatile JdbcProcedureLogger logger = new DefaultJdbcProcedureLogger(debug);
    private final JdbcProcedureLogger threadAppenderLogger = new ThreadAppenderJdbcProcedureLogger();
    public volatile Function<String, String> mapTypeColumnNameMapper = StringUtils::toUpper;
    public volatile Function<String, String> otherTypeColumnNameMapper = null;
    protected volatile JdbcProcedureContext context = new DefaultJdbcProcedureContext();
    protected static final AtomicBoolean hasApplyNamingContext = new AtomicBoolean(false);
    protected volatile IEnvironment environment = new ListableDelegateEnvironment();
    protected volatile INamingContext namingContext = new ListableNamingContext();
    protected volatile XProc4jEventHandler eventHandler = new ContextXProc4jEventHandler(namingContext);
    protected volatile long slowSqlMinMillsSeconds = TimeUnit.SECONDS.toMillis(5);
    protected volatile long slowProcedureMillsSeconds = TimeUnit.SECONDS.toMillis(30);
    protected volatile long slowNodeMillsSeconds = TimeUnit.SECONDS.toMillis(15);
    protected final AtomicBoolean defaultTransactionalConnection = new AtomicBoolean(true);
    protected final AtomicBoolean defaultTransactionalExceptionRollbackOnClose = new AtomicBoolean(false);

    protected final AtomicBoolean optimizeConstAttrValue = new AtomicBoolean(true);
    protected final CopyOnWriteArraySet<String> constAttrValueOptimizeFeatures = new CopyOnWriteArraySet<>();

    protected volatile IGrammarReporter grammarReporter = new BasicGrammarReporter();

    public void initial() {
        if (initialized.getAndSet(true)) {
            return;
        }
        List<ExecutorNode> list = defaultExecutorNodes();
        for (ExecutorNode node : list) {
            registryExecutorNode(node);
            if (node instanceof EvalScriptProvider) {
                registryEvalScriptProvider((EvalScriptProvider) node);
            }
            if (node instanceof ILockProvider) {
                registryLockProvider((ILockProvider) node);
            }
        }
        registryEvalScriptProvider(this);
        initFeatureMap();
        initConstAttrValueOptimizeFeatures();

        afterConstructor();
    }

    {
        new Thread(() -> {
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(2));
            } catch (InterruptedException e) {
                // ignore
            }
            initial();
        }).start();
    }

    public BasicJdbcProcedureExecutor() {

    }

    public BasicJdbcProcedureExecutor(JdbcProcedureContext context) {
        this.context = context;
    }

    public BasicJdbcProcedureExecutor(JdbcProcedureContext context, IEnvironment environment, INamingContext namingContext) {
        this.context = context;
        this.environment = environment;
        this.namingContext = namingContext;
    }

    public void afterConstructor() {

    }

    public void afterInitExecutorNodes(List<ExecutorNode> nodes) {

    }

    public List<ExecutorNode> defaultExecutorNodes() {
        List<ExecutorNode> ret = new ArrayList<>();

        ServiceLoader<ExecutorNode> nodes = ServiceLoader.load(ExecutorNode.class);
        for (ExecutorNode item : nodes) {
            ret.add(item);
        }
        ret.add(new ContextConvertMethodClassNode());
        ret.add(new ContextInvokeMethodClassNode());
        ret.add(new ContextLoadPackageNode());
        ret.add(new DebuggerNode());
        ret.add(new EventPublishNode());
        ret.add(new EventSendNode());
        ret.add(new FunctionCallNode());
        ret.add(new JavaCallNode());
        ret.add(new LangAiNode());
        ret.add(new LangAsyncAllNode());
        ret.add(new LangAsyncNode());
        ret.add(new LangBodyNode());
        ret.add(new LangBreakNode());
        ret.add(new LangChooseNode());
        ret.add(new LangContinueNode());
        ret.add(new LangDoWhileNode());
        ret.add(new LangFileDeleteNode());
        ret.add(new LangFileExistsNode());
        ret.add(new LangFileListNode());
        ret.add(new LangFileMkdirsNode());
        ret.add(new LangFileReadTextNode());
        ret.add(new LangFileTreeNode());
        ret.add(new LangFileWriteTextNode());
        ret.add(new LangForeachNode());
        ret.add(new LangForiNode());
        ret.add(new LangFormatDateNode());
        ret.add(new LangFormatNode());
        ret.add(new LangIfNode());
        ret.add(new LangInvokeNode());
        ret.add(new LangLatchAwaitNode());
        ret.add(new LangLatchDownNode());
        ret.add(new LangLatchNode());
        ret.add(new LangListenerNode());
        ret.add(new LangLockNode());
        ret.add(new LangNewParamsNode());
        ret.add(new LangPrintfNode());
        ret.add(new LangPrintlnNode());
        ret.add(new LangRenderNode());
        ret.add(new LangRetryNode());
        ret.add(new LangReturnNode());
        ret.add(new LangSetNode());
        ret.add(new LangShellNode());
        ret.add(new LangSleepNode());
        ret.add(new LangStringJoinNode());
        ret.add(new LangStringNode());
        ret.add(new LangSynchronizedNode());
        ret.add(new LangThreadPoolNode());
        ret.add(new LangThreadPoolShutdownNode());
        ret.add(new LangThreadPoolSubmitNode());
        ret.add(new LangThrowNode());
        ret.add(new LangTryNode());
        ret.add(new LangWhenNode());
        ret.add(new LangWhileNode());
        ret.add(new LogDebugNode());
        ret.add(new LogInfoNode());
        ret.add(new LogWarnNode());
        ret.add(new LogErrorNode());
        ret.add(new ProcedureCallNode());
        ret.add(new ProcedureNode());
        ret.add(new ScriptIncludeNode());
        ret.add(new ScriptSegmentNode());
        ret.add(new SqlCursorNode());
        ret.add(new SqlEtlNode());
        ret.add(new SqlQueryColumnsNode());
        ret.add(new SqlQueryListNode());
        ret.add(new SqlQueryObjectNode());
        ret.add(new SqlQueryRowNode());
        ret.add(new SqlRunnerNode());
        ret.add(new SqlScopeNode());
        ret.add(new SqlScriptNode());
        ret.add(new SqlTransactionalNode());
        ret.add(new SqlTransBeginNode());
        ret.add(new SqlTransCommitNode());
        ret.add(new SqlTransNoneNode());
        ret.add(new SqlTransRollbackNode());
        ret.add(new SqlUpdateNode());
        ret.add(new SqlCallNode());
        ret.add(new TextNode());

        afterInitExecutorNodes(ret);

        return ret;
    }

    @Override
    public IGrammarReporter grammarReporter() {
        return this.grammarReporter;
    }

    @Override
    public String nodeTagKey(String tag) {
        if (tag == null || tag.isEmpty()) {
            return "#";
        }
        return tag;
    }

    @Override
    public void registryExecutorNode(ExecutorNode node) {
        if (node == null) {
            return;
        }
        if (isDebug()) {
            logger().logDebug("registry executor node:" + node.getClass());
        }
        String tagKey = nodeTagKey(node.tag());
        this.nodes.computeIfAbsent(tagKey, k -> new CopyOnWriteArrayList<>()).add(node);
        String[] aliasArr = node.alias();
        if (aliasArr != null) {
            for (String name : aliasArr) {
                String tagNameKey = nodeTagKey(name);
                this.nodes.computeIfAbsent(tagNameKey, k -> new CopyOnWriteArrayList<>()).add(node);
            }
        }
    }

    @Override
    public void sendEvent(XProc4jEvent event) {
        dispatchInnerContextEvent(event);
        XProc4jEventHandler handler = getEventHandler();
        if (handler != null) {
            handler.send(event);
        }
    }

    @Override
    public void publishEvent(XProc4jEvent event) {
        dispatchInnerContextEvent(event);
        if (event instanceof XmlExecUseTimeEvent) {
            XmlExecUseTimeEvent evt = (XmlExecUseTimeEvent) event;
            XmlNode node = evt.getNode();
            long useTs = evt.getUseTs();
            String location = evt.getPreferLocation();

            if (TagConsts.PROCEDURE.equals(node.getTagName())) {
                if (useTs > slowProcedureMillsSeconds) {
                    logger().logWarn(() -> "slow procedure, use " + useTs + "(ms) : " + node.getTagAttrMap().get(AttrConsts.ID));
                }
            } else {
                if (!Arrays.asList(TagConsts.PROCEDURE_CALL,
                        TagConsts.FUNCTION_CALL).contains(node.getTagName())) {
                    if (useTs > slowNodeMillsSeconds) {
                        logger().logWarn(() -> "slow node, use " + useTs + "(ms) : " + location);
                    }
                }
            }
        }

        XProc4jEventHandler handler = getEventHandler();
        if (handler != null) {
            handler.publish(event);
        }
    }

    public void dispatchInnerContextEvent(XProc4jEvent event) {
        if (event instanceof ExecutorContextEvent) {
            ExecutorContextEvent evt = (ExecutorContextEvent) event;
            Map<String, Object> ctx = evt.getContext();
            JdbcProcedureExecutor executor = evt.getExecutor();
            Map<String, XProc4jEventListener> map = executor.visitAs(ParamsConsts.LISTENERS, ctx);
            if (map == null) {
                return;
            }
            for (Map.Entry<String, XProc4jEventListener> entry : map.entrySet()) {
                XProc4jEventListener listener = entry.getValue();
                if (listener == null) {
                    continue;
                }
                if (listener.support(event)) {
                    listener.handle(event);
                }
            }
        }

    }

    @Override
    public void registryEvalScriptProvider(EvalScriptProvider provider) {
        if (provider == null) {
            return;
        }
        if (isDebug()) {
            logger().logDebug("registry eval script provider:" + provider.getClass());
        }
        this.evalScriptProviders.add(provider);
    }

    @Override
    public CopyOnWriteArrayList<EvalScriptProvider> getEvalScriptProviders() {
        applyNamingContextComponents();
        return this.evalScriptProviders;
    }

    @Override
    public void registryLockProvider(ILockProvider provider) {
        if (provider == null) {
            return;
        }
        String name = provider.name();
        if (isDebug()) {
            logger().logDebug("registry lock provider [" + name + "] : " + provider.getClass());
        }
        this.lockProviders.put(name, provider);
    }


    @Override
    public ConcurrentHashMap<String, ILockProvider> getLockProviders() {
        applyNamingContextComponents();
        return this.lockProviders;
    }

    @Override
    public void registryFeatureFunction(String name, FeatureFunction function) {
        featuresMap.putIfAbsent(name, function);
    }

    @Override
    public ConcurrentHashMap<String, FeatureFunction> getFeatureFunctions() {
        applyNamingContextComponents();
        return featuresMap;
    }

    @Override
    public boolean support(String lang) {
        return LangConsts.XPROC4J.equals(lang);
    }

    @Override
    public Object eval(String script, Map<String, Object> params, JdbcProcedureExecutor executor) {
        XmlNode node = null;
        Exception parseEx = null;
        try {
            node = JdbcProcedureParser.parse(script);
        } catch (Exception e) {
            parseEx = e;
            if (isDebug()) {
                logger().logDebug("eval script parse error: " + e.getMessage());
            }
        }
        if (node == null) {
            try {
                script = "<procedure>\n" +
                        script + "\n" +
                        "</procedure>\n";
                node = JdbcProcedureParser.parse(script);
            } catch (Exception e) {
                parseEx = e;
                if (isDebug()) {
                    logger().logDebug("eval script parse (wrapper) error: " + e.getMessage());
                }
            }
        }
        if (node == null) {
            if (isDebug()) {
                logger().logDebug("eval script parse error", parseEx);
            }
            throw new IllegalArgumentException(LangConsts.XPROC4J + " lang accept xml format script, script format maybe wrong!", parseEx);
        }
        if (isDebug()) {
            IGrammarReporter reporter = grammarReporter();
            if (reporter != null) {
                if (isDebug()) {
                    logger().logDebug("eval script begin report grammar ... ");
                }

                Map<String, ProcedureMeta> metaMap = new LinkedHashMap<>(getMetaMap());
                String validKey = UUID.randomUUID().toString();
                metaMap.put(validKey, ProcedureMeta.ofMeta(validKey, node));
                Set<String> validKeySet = new HashSet<>();
                validKeySet.add(validKey);
                reporter.reportGrammar(this, validKeySet, metaMap, (str) -> logger().logDebug(str));

                if (isDebug()) {
                    logger().logDebug("eval script begin report grammar finished. ");
                }
            }
        }
        return executor.exec(node, params);
    }


    @Override
    public JdbcProcedureContext getContext() {
        return context;
    }

    public void applyNamingContextComponents() {
        if (hasApplyNamingContext.getAndSet(true)) {
            return;
        }
        List<Object> beansList = getNamingContext().getAllBeans();
        List<JdbcProcedureInitializer> initializers = new ArrayList<>();
        for (Object bean : beansList) {
            if (bean instanceof ExecutorNode) {
                ExecutorNode eNode = (ExecutorNode) bean;
                registryExecutorNode(eNode);
            }
            if (bean instanceof EvalScriptProvider) {
                EvalScriptProvider provider = (EvalScriptProvider) bean;
                registryEvalScriptProvider(provider);
            }
            if (bean instanceof ILockProvider) {
                ILockProvider provider = (ILockProvider) bean;
                registryLockProvider(provider);
            }

            Class<?> clazz = bean.getClass();
            JdbcProcedureComponent ann = ReflectResolver.getAnnotation(clazz, JdbcProcedureComponent.class);
            if (ann == null) {
                return;
            }
            ContextHolder.registryInvokeMethodByInstanceMethod(bean, method -> {
                JdbcProcedureFunction funcAnn = ReflectResolver.getAnnotation(method, JdbcProcedureFunction.class);
                return funcAnn != null;
            });

            if (bean instanceof FeatureFunctionProvider) {
                FeatureFunctionProvider provider = (FeatureFunctionProvider) bean;
                Map<String, FeatureFunction> map = provider.getFeatures();
                if (map != null) {
                    for (Map.Entry<String, FeatureFunction> entry : map.entrySet()) {
                        FeatureFunction value = entry.getValue();
                        if (value == null) {
                            continue;
                        }
                        featuresMap.put(entry.getKey(), entry.getValue());
                    }
                }
            }

            if (bean instanceof JdbcProcedureInitializer) {
                JdbcProcedureInitializer initializer = (JdbcProcedureInitializer) bean;
                initializers.add(initializer);
            }

            handleNamingContextComponentBean(bean);
        }

        for (JdbcProcedureInitializer initializer : initializers) {
            initializer.initialize(this);
        }

        ExecutorInitializeEvent event = new ExecutorInitializeEvent(this);
        sendEvent(event);
    }

    public void handleNamingContextComponentBean(Object bean) {

    }

    @Override
    public ConcurrentHashMap<String, CopyOnWriteArrayList<ExecutorNode>> getNodesMap() {
        applyNamingContextComponents();
        return nodes;
    }

    @Override
    public <T> T invoke(String procedureId, Map<String, Object> params) {
        if (isDebug()) {
            logger().logDebug("invoke [" + procedureId + "] use Map ... ");
        }
        Map<String, Object> ret = call(procedureId, params);
        return visitAs(ParamsConsts.RETURN, ret);
    }

    @Override
    public <T> T invoke(String procedureId, List<Object> args) {
        if (isDebug()) {
            logger().logDebug("invoke [" + procedureId + "] use List ... ");
        }
        Map<String, Object> params = castArgListAsProcedureMap(procedureId, args);
        return invoke(procedureId, params);
    }


    @Override
    public Map<String, Object> call(String procedureId, List<Object> args) {
        if (isDebug()) {
            logger().logDebug("call [" + procedureId + "] use Map ... ");
        }
        Map<String, Object> params = castArgListAsProcedureMap(procedureId, args);
        return call(procedureId, params);
    }

    public Map<String, Object> castArgListAsProcedureMap(String procedureId, List<Object> args) {
        Map<String, Object> ret = new LinkedHashMap<>();
        ProcedureMeta node = getMeta(procedureId);
        if (node != null) {
            List<String> arguments = node.getArguments();
            Iterator<Object> argIter = args.iterator();
            int i = 0;
            for (String name : arguments) {
                if (AttrConsts.ID.equals(name)) {
                    continue;
                }
                if (ParamsConsts.RETURN.equals(name)) {
                    continue;
                }
                Object value = argIter.hasNext() ? argIter.next() : null;
                ret.put(name, value);
                i++;
            }
            return ret;
        }
        throw new NotFoundSignalException("not found node: " + procedureId);
    }

    public void execXmlNodeDelegate(ExecXmlNodeDelegateTask task, XmlNode node, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) {
        try {
            task.exec(node, params, beforeNewConnection, afterCloseConnection);
        } catch (ControlSignalException e) {
            if (Arrays.asList(ProcedureNode.TAG_NAME,
                    ProcedureCallNode.TAG_NAME,
                    FunctionCallNode.TAG_NAME
            ).contains(node.getTagName())) {
//                if(isDebug()) {
//                    logger().logDebug(() -> "control signal:" + e.getClass().getSimpleName());
//                }
            } else {
                throw e;
            }
        } catch (Throwable e) {
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }
    }

    @Override
    public Map<String, Object> exec(XmlNode node, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) {
//        if(isDebug()) {
//            logger().logDebug( "exec XmlNode [" + XmlNode.getNodeLocation(node) + "] use Map ... ");
//        }
        execXmlNodeDelegate((vNode, vParams, vBeforeNewConnection, vAfterCloseConnection) -> {
            ExecutorNode execNode = getSupportNode(node);
            if (execNode != null) {
                execXmlNodeByExecutorNode(execNode, vNode, vParams, vBeforeNewConnection, vAfterCloseConnection);
                return;
            }
            if (isDebug()) {
                logger().logDebug("waring! tag " + vNode.getTagName() + " not found any executor!" + " at " + XmlNode.getNodeLocation(vNode));
            }

        }, node, params, beforeNewConnection, afterCloseConnection);
        return params;
    }

    public void execJavaCallerDelegate(ExecJavaCallerDelegateTask task, JdbcProcedureJavaCaller caller, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) {
        try {
            task.exec(caller, params, beforeNewConnection, afterCloseConnection);
        } catch (ControlSignalException e) {

        } catch (Throwable e) {
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }
    }

    public void closeConnections(Map<String, Object> params, Throwable ex) {
        if (params == null) {
            return;
        }
        boolean rollbackOnException = defaultTransactionalExceptionRollbackOnClose.get();
        Map<String, Connection> closeConnections = (Map<String, Connection>) params.computeIfAbsent(ParamsConsts.CONNECTIONS, (key) -> new HashMap<>());
        for (Map.Entry<String, Connection> entry : closeConnections.entrySet()) {
            Connection conn = entry.getValue();
            closeConnection(conn, entry.getKey(), rollbackOnException, ex);
        }
        visitSet(params, ParamsConsts.CONNECTIONS, new HashMap<>());
    }

    @Override
    public void closeConnection(Connection conn, String datasource, Boolean rollbackOnException, Throwable ex) {
        if (conn == null) {
            return;
        }
        if (rollbackOnException == null) {
            rollbackOnException = defaultTransactionalExceptionRollbackOnClose.get();
        }
        try {
            if (isDebug()) {
                logger().logDebug("close connection : " + datasource);
            }
            if (!conn.isClosed()) {
                if (!conn.getAutoCommit()) {
                    if (ex != null && rollbackOnException) {
                        conn.rollback();
                    } else {
                        conn.commit();
                    }
                }
            }
        } catch (SQLException e) {
            logger().logWarn(e.getMessage(), e);
        } finally {
            try {
                conn.close();
            } catch (SQLException e) {
                logger().logWarn(e.getMessage(), e);
            }
        }
    }

    public void execDelegate(ExecDelegateTask task,
                             Map<String, Object> params,
                             boolean beforeNewConnection,
                             boolean afterCloseConnection,
                             Object... args) throws Throwable {
        prepareParams(params);

        Map<String, Connection> bakConnection = (Map<String, Connection>) params.computeIfAbsent(ParamsConsts.CONNECTIONS, (key) -> new HashMap<>());
        if (beforeNewConnection) {
            visitSet(params, ParamsConsts.CONNECTIONS, new HashMap<>());
        }
        Throwable ex = null;
        try {
            task.exec(params, args);
        } catch (Throwable e) {
            ex = e;
            throw e;
        } finally {
            if (beforeNewConnection) {
                closeConnections(params, ex);
                visitSet(params, ParamsConsts.CONNECTIONS, bakConnection);
            }
            if (afterCloseConnection) {
                closeConnections(params, ex);
            }
        }
    }

    public void execJavaCaller(JdbcProcedureJavaCaller caller, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) throws Throwable {
        execDelegate((vParams, vArgs) -> {
            JdbcProcedureJavaCaller vCaller = (JdbcProcedureJavaCaller) vArgs[0];
//            if(isDebug()) {
//                logger().logDebug("exec " + vCaller.getClass());
//            }

            Object ret = vCaller.exec(this, vParams);
            boolean hasValue = true;
            if (ret instanceof Reference) {
                Reference<?> ref = (Reference<?>) ret;
                if (ref.isValue()) {
                    ret = ref.get();
                } else {
                    hasValue = false;
                }
            }
            if (hasValue) {
                visitSet(vParams, ParamsConsts.RETURN, ret);
            }
        }, params, beforeNewConnection, afterCloseConnection, caller);
    }

    public void execXmlNodeByExecutorNode(ExecutorNode execNode, XmlNode node, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) throws Throwable {
        execDelegate((vParams, vArgs) -> {
            ExecutorNode vExecNode = (ExecutorNode) vArgs[0];
            XmlNode vNode = (XmlNode) vArgs[1];
//            if(isDebug()) {
//                logger().logDebug("exec " + vNode.getTagName() + " by " + vExecNode.getClass().getSimpleName() + ", at " + getNodeLocation(vNode));
//            }

            vExecNode.exec(vNode, vParams, this);
        }, params, beforeNewConnection, afterCloseConnection, execNode, node);
    }

    @Override
    public Map<String, Object> exec(JdbcProcedureJavaCaller caller, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) {
        if (isDebug()) {
            logger().logDebug("exec JavaCaller [" + caller.getClass() + "] use Map ... ");
        }
        execJavaCallerDelegate((vCaller, vParams, vBeforeNewConnection, vAfterCloseConnection) -> {
            execJavaCaller(vCaller, vParams, vBeforeNewConnection, vAfterCloseConnection);
        }, caller, params, beforeNewConnection, afterCloseConnection);
        return params;
    }

    public ProcedureNode getProcedureNode() {
        return procedureNodeHolder.updateAndGet((node) -> {
            if (node != null) {
                return node;
            }
            List<ExecutorNode> nodeList = getNodes(TagConsts.PROCEDURE);
            ExecutorNode item = null;
            for (ExecutorNode iter : nodeList) {
                item = iter;
                break;
            }
            if (item != null) {
                return (ProcedureNode) item;
            }
            return ProcedureNode.INSTANCE;
        });
    }

    @Override
    public Map<String, Object> execAsProcedure(XmlNode node, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) {
//        if(isDebug()) {
//            logger().logDebug("exec XmlNode as procedure [" + XmlNode.getNodeLocation(node) + "] use Map ... ");
//        }
        execXmlNodeDelegate((vNode, vParams, vBeforeNewConnection, vAfterCloseConnection) -> {
            ProcedureNode execNode = getProcedureNode();
            execXmlNodeByExecutorNode(execNode, vNode, vParams, vBeforeNewConnection, vAfterCloseConnection);
        }, node, params, beforeNewConnection, afterCloseConnection);
        return params;
    }

    public void reportPreparedParamsEvent(Map<String, Object> params) {
        PreparedParamsEvent event = new PreparedParamsEvent();
        event.setExecutor(this);
        event.setContext(params);
        sendEvent(event);
    }


    public void detectPrimaryDatasource(Map<String, DataSource> ret) {
        if (ret.isEmpty()) {
            return;
        }
        DataSource primary = ret.get(ParamsConsts.DEFAULT_DATASOURCE);
        if (primary == null) {
            List<String> defaultNames = new ArrayList<>();
            defaultNames.addAll(primaryDatasourceNames);
            defaultNames.addAll(Arrays.asList("primary", "master", "main", "default", "leader"));
            for (Map.Entry<String, DataSource> entry : ret.entrySet()) {
                String name = entry.getKey();
                if (defaultNames.contains(name)) {
                    ret.put(ParamsConsts.DEFAULT_DATASOURCE, entry.getValue());
                    return;
                }
                name = name.toLowerCase();
                if (defaultNames.contains(name)) {
                    ret.put(ParamsConsts.DEFAULT_DATASOURCE, entry.getValue());
                    return;
                }
            }
            if (ret.size() == 1) {
                ret.put(ParamsConsts.DEFAULT_DATASOURCE, ret.get(ret.keySet().iterator().next()));
                return;
            }
        }
    }

    protected CachedSupplier<Map<String, DataSource>> cacheDatasourceMapSupplier = CachedSupplier.of(() -> getDatasourceMap(), Duration.ofSeconds(15));
    protected CachedSupplier<Map<String, Object>> cacheAllBeansMapSupplier = CachedSupplier.of(() -> getNamingContext().getAllBeansMap(), Duration.ofSeconds(15));

    public Map<String, Object> createParamsInner() {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put(ParamsConsts.LOCK, new ReentrantLock());
        ret.put(ParamsConsts.EXECUTOR_LOCK, executorLock);
        ret.put(ParamsConsts.JVM_LOCK, jvmLock);

        ret.put(ParamsConsts.CONTEXT, getNamingContext());
        ret.put(ParamsConsts.ENVIRONMENT, getEnvironment());

        ret.put(ParamsConsts.GLOBAL, Collections.synchronizedMap(new HashMap<>()));
        ret.put(ParamsConsts.METAS, Collections.synchronizedMap(new HashMap<>()));
        ret.put(ParamsConsts.LISTENERS, Collections.synchronizedMap(new HashMap<>()));

        Map<String, Object> trace = new HashMap<>();
        trace.put(ParamsConsts.STACK, new Stack<>());
        trace.put(ParamsConsts.CALLS, new LinkedList<>());
        trace.put(ParamsConsts.ERRORS, new LinkedList<>());
        ret.put(ParamsConsts.TRACE, trace);

        ret.put(ParamsConsts.LRU, new LruMap<>(4096));
        ret.put(ParamsConsts.EXECUTOR_LRU, executorLru);
        ret.put(ParamsConsts.STATIC_LRU, staticLru);

        for (String key : ParamsConsts.KEEP_NAMES) {
            Object val = ret.get(key);
            if (val == null) {
                ret.put(key, new HashMap<>());
            }
        }

        ret.put(ParamsConsts.EXECUTOR, this);

        Map<String, Object> beanMap = cacheAllBeansMapSupplier.get();
        Map<String, Object> retBeanMap = (Map<String, Object>) ret.computeIfAbsent(ParamsConsts.BEANS, (key) -> new HashMap<>());
        retBeanMap.putAll(beanMap);

        Map<String, DataSource> datasourceMap = cacheDatasourceMapSupplier.get();
        Map<String, Object> retDatasourceMap = (Map<String, Object>) ret.computeIfAbsent(ParamsConsts.DATASOURCES, (key) -> new HashMap<>());
        retDatasourceMap.putAll(datasourceMap);

        return ret;
    }


    @Override
    public Map<String, Object> createParams() {
        Map<String, Object> ret = createParamsInner();
        reportPreparedParamsEvent(ret);
        return ret;
    }

    public Map<String, DataSource> getDatasourceMap() {
        try {
            List<DataSourceProvider> beans = getNamingContext().getBeans(DataSourceProvider.class);
            if (!beans.isEmpty()) {
                List<DataSourceProvider> list = new ArrayList<>(beans);
                list.sort((v1, v2) -> Integer.compare(v2.getOrder(), v1.getOrder()));
                for (DataSourceProvider provider : list) {
                    try {
                        Map<String, DataSource> ret = new HashMap<>();
                        Map<String, DataSource> map = provider.getDataSources();
                        if (map.isEmpty()) {
                            continue;
                        }
                        ret.putAll(map);
                        detectPrimaryDatasource(ret);
                        return ret;
                    } catch (Exception e) {

                    }
                }
            }
        } catch (Exception e) {

        }

        try {
            Map<String, DataSource> ret = new HashMap<>();
            NamingContextDataSourceProvider provider = new NamingContextDataSourceProvider(getNamingContext());
            Map<String, DataSource> map = provider.getDataSources();
            ret.putAll(map);
            detectPrimaryDatasource(ret);
            return ret;
        } catch (Exception e) {

        }
        return new HashMap<>();
    }

    protected Consumer<Map<String, Object>> prepareParamsProvider = WeakStackRetrieveCacheProvider.of(params -> {
        Map<String, Object> execParams = null;
        for (String key : ParamsConsts.KEEP_NAMES) {
            Object val = params.get(key);
            if (val == null) {
                if (execParams == null) {
                    execParams = createParamsInner();
                }
                val = execParams.get(key);
                params.put(key, val);
            } else {
                if (ParamsConsts.GLOBAL.equals(key)) {
                    if (execParams == null) {
                        execParams = createParamsInner();
                    }
                    Map<String, Object> execGlobal = (Map<String, Object>) execParams.get(key);
                    Map<String, Object> global = (Map<String, Object>) val;
                    for (Map.Entry<String, Object> entry : execGlobal.entrySet()) {
                        global.putIfAbsent(entry.getKey(), entry.getValue());
                    }
                    if (!TypeOf.isCollectionsSynchronized(global)) {
                        params.put(key, Collections.synchronizedMap(global));
                    }

                }
                if (ParamsConsts.METAS.equals(key)) {
                    Map<String, ProcedureMeta> metas = (Map<String, ProcedureMeta>) val;
                    if (!TypeOf.isCollectionsSynchronized(metas)) {
                        params.put(key, Collections.synchronizedMap(metas));
                    }
                }
                if (ParamsConsts.LISTENERS.equals(key)) {
                    Map<String, XProc4jEventListener> listeners = (Map<String, XProc4jEventListener>) val;
                    if (!TypeOf.isCollectionsSynchronized(listeners)) {
                        params.put(key, Collections.synchronizedMap(listeners));
                    }
                }
            }
            if (ParamsConsts.TRACE.equals(key)) {
                Map<String, Object> trace = (Map<String, Object>) val;
                if (!trace.containsKey(ParamsConsts.STACK)) {
                    trace.put(ParamsConsts.STACK, new Stack<>());
                }
                if (!trace.containsKey(ParamsConsts.CALLS)) {
                    trace.put(ParamsConsts.CALLS, new LinkedList<>());
                }
                if (!trace.containsKey(ParamsConsts.ERRORS)) {
                    trace.put(ParamsConsts.ERRORS, new LinkedList<>());
                }
            }
        }

        params.put(ParamsConsts.EXECUTOR, this);

        reportPreparedParamsEvent(params);

    });

    @Override
    public Map<String, Object> prepareParams(Map<String, Object> params) {
        prepareParamsProvider.accept(params);
        return params;
    }

    @Override
    public Map<String, Object> newParams(Map<String, Object> params) {
        Map<String, Object> ret = new LinkedHashMap<>();
        if (params == null) {
            return createParamsInner();
        }

        for (String key : ParamsConsts.KEEP_NAMES) {
            ret.put(key, params.get(key));
        }

        ret.put(ParamsConsts.EXECUTOR, this);

        prepareParams(ret);

        return ret;
    }

    @Override
    public Map<String, Object> cloneParams(Map<String, Object> context) {
        Map<String, Object> callParams = createParams();

        // clone params
        callParams.put(ParamsConsts.LOCK, context.get(ParamsConsts.LOCK));

        callParams.put(ParamsConsts.CONTEXT, context.get(ParamsConsts.CONTEXT));
        callParams.put(ParamsConsts.ENVIRONMENT, context.get(ParamsConsts.ENVIRONMENT));

        Map oldBeansMap = (Map) context.get(ParamsConsts.BEANS);
        Map newBeansMap = (Map) callParams.get(ParamsConsts.BEANS);
        newBeansMap.putAll(oldBeansMap);

        Map oldDatasourcesMap = (Map) context.get(ParamsConsts.DATASOURCES);
        Map newDatasourcesMap = (Map) callParams.get(ParamsConsts.DATASOURCES);
        newDatasourcesMap.putAll(oldDatasourcesMap);

        Map oldDatasourcesMappingMap = (Map) context.get(ParamsConsts.DATASOURCES_MAPPING);
        Map newDatasourcesMappingMap = (Map) callParams.get(ParamsConsts.DATASOURCES_MAPPING);
        newDatasourcesMappingMap.putAll(oldDatasourcesMappingMap);

        callParams.put(ParamsConsts.GLOBAL, context.get(ParamsConsts.GLOBAL));

        Map oldMetasMap = (Map) context.get(ParamsConsts.METAS);
        Map newMetasMap = (Map) callParams.get(ParamsConsts.METAS);
        newMetasMap.putAll(oldMetasMap);

        Map oldListenersMap = (Map) context.get(ParamsConsts.LISTENERS);
        Map newListenersMap = (Map) callParams.get(ParamsConsts.LISTENERS);
        newListenersMap.putAll(oldListenersMap);

        Map oldTraceMap = (Map) context.get(ParamsConsts.TRACE);
        Map newTraceMap = (Map) callParams.get(ParamsConsts.TRACE);
        Stack oldTraceStack = (Stack) oldTraceMap.get(ParamsConsts.STACK);
        Stack newTraceStack = (Stack) newTraceMap.get(ParamsConsts.STACK);
        newTraceStack.clear();
        newTraceStack.addAll(oldTraceStack);

        LinkedList oldTraceCalls = (LinkedList) oldTraceMap.get(ParamsConsts.CALLS);
        LinkedList newTraceCalls = (LinkedList) newTraceMap.get(ParamsConsts.CALLS);
        newTraceCalls.clear();
        newTraceCalls.addAll(oldTraceCalls);

        LinkedList oldTraceErrors = (LinkedList) oldTraceMap.get(ParamsConsts.ERRORS);
        LinkedList newTraceErrors = (LinkedList) newTraceMap.get(ParamsConsts.ERRORS);
        newTraceErrors.clear();
        newTraceErrors.addAll(oldTraceErrors);

        Map oldLruMap = (Map) context.get(ParamsConsts.LRU);
        Map newLruMap = (Map) callParams.get(ParamsConsts.LRU);
        newLruMap.putAll(oldLruMap);

        return callParams;
    }

    /**
     * 在进行对 XML 的 node 节点进行提取 attr 属性的值的时候进行常量优化
     * 如果属性可以被优化，则返回 Reference.of() 值，下次被调用时，直接从 node.attrConstValueMap 返回值
     * 例如，当修饰符为 V_AGE.trim.int.boolean=" 1 " 这样的修饰符时，很明显，这样的值是确定的常量
     * 因为无论运行多少次，结果都是一致的
     * 因为其等价代码表示为 V_AGE=boolean(int(trim(" 1 ")))
     * 很明显，这样的语句，无论执行多少遍，V_AGE的结果都是 true
     * 虽然这个例子不是很恰当，但是依旧能够说明问题
     * 这个函数的目的就是为了针对常量 feature 修饰符进行优化为常量
     * 能够提升一定的运行性能
     * 再例如这个例子 V_SQL.text-body.trim.render=""
     * 这个表达式中，text-body.trim 这部分是可以常量话，因此就可以被优化
     * 因此，实际多次运行的时候，就只需要进行 render 修饰符的处理即可
     * 减少了中间 feature 修饰符的路径
     *
     * @param attr   属性名
     * @param action 默认的 feature 修饰符行为
     * @param node   XML 节点
     * @return 是否已经被优化，已经被优化返回含有值的 Reference.of() , 如果没有被优化，则返回 Reference.nop() 无值
     */
    public Reference<Object> constAttrValueOptimize(String attr, String action, XmlNode node) {
        if (!optimizeConstAttrValue.get()) {
            return Reference.nop();
        }
        List<String> features = node.getAttrFeatureMap().get(attr);
        String attrConstKey = (features == null || features.isEmpty()) ? (attr + "#" + action) : attr;

        Map<String, Optional<Reference<Object>>> attrConstValueMap = node.requireAttrConstValueMap();
        Optional<Reference<Object>> result = attrConstValueMap.computeIfAbsent(attrConstKey, (_k) -> {

            String attrScript = node.getTagAttrMap().get(attr);
            Object value = attrScript;

            boolean resolved = false;

            if (features != null && !features.isEmpty()) {
                int size = 0;
                for (String feature : features) {
                    if (feature == null || feature.isEmpty()) {
                        size++;
                        continue;
                    }
                    if (!constAttrValueOptimizeFeatures.contains(feature)) {
                        break;
                    }
                    value = resolveFeature(value, feature, node, null);
                    resolved = true;
                    size++;
                }
                List<String> list = node.requireAttrConstFeatureMap().computeIfAbsent(attrConstKey, k -> new ArrayList<>());
                for (int i = size; i < features.size(); i++) {
                    list.add(features.get(i));
                }
            } else {
                if (constAttrValueOptimizeFeatures.contains(action)) {
                    value = resolveFeature(attrScript, action, node, null);
                    resolved = true;
                }
            }

            if (resolved) {
                Reference<Object> ret = Reference.of(value);
                return Optional.ofNullable(ret);
            }
            return Optional.ofNullable(Reference.nop());
        });
        Reference<Object> val = result.orElse(Reference.nop());
        return val;
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "@0x" + String.format("%08x", hashCode());
    }

    @Override
    public Object attrValue(String attr, String action, XmlNode node, Map<String, Object> params) {
//        if(isDebug()) {
//            logger().logDebug( "attr value [" + attr + "] at [" + XmlNode.getNodeLocation(node) + "] ... ");
//        }
        String attrScript = node.getTagAttrMap().get(attr);
        if (attrScript == null) {
            if (isDebug()) {
                logger().logDebug("attr value [" + attr + "] at [" + XmlNode.getNodeLocation(node) + "] is: null");
            }
            return null;
        }

        Reference<Object> constVal = constAttrValueOptimize(attr, action, node);

        Object value = constVal.isValue() ? constVal.get() : attrScript;

        String radixText = node.getTagAttrMap().get(AttrConsts.RADIX);
        if (radixText != null && !radixText.isEmpty()) {
            try {
                Object radixObj = attrValue(AttrConsts.RADIX, FeatureConsts.INT, node, params);
                if (radixObj != null) {
                    radixObj = ObjectConvertor.tryConvertAsType(radixObj, Integer.class);
                    if (radixObj instanceof Integer) {
                        value = Long.parseLong(String.valueOf(value), (int) radixObj);
                    }
                }
            } catch (Exception e) {

            }
        }

        List<String> features = node.getAttrFeatureMap().get(attr);
        if (features != null && !features.isEmpty()) {
            if (constVal.isValue()) {
                features = node.getAttrConstFeatureMap().get(attr);
            }
            for (String feature : features) {
                if (feature == null || feature.isEmpty()) {
                    continue;
                }
                value = resolveFeature(value, feature, node, params);
            }
        } else {
            if (!constVal.isValue()) {
                value = resolveFeature(attrScript, action, node, params);
            }
        }

        Object logObj = value;
//        if(isDebug()) {
//            logger().logDebug("attr value [" + attr + "] at [" + XmlNode.getNodeLocation(node) + "] is: " + stringifyWithType(logObj));
//        }
        return value;
    }

    @Override
    public Object resultValue(Object value, List<String> features, XmlNode node, Map<String, Object> params) {
        if (features == null || features.isEmpty()) {
            return value;
        }
        for (String feature : features) {
            if (feature == null || feature.isEmpty()) {
                continue;
            }
            value = resolveFeature(value, feature, node, params);
        }
        return value;
    }

    protected void initFeatureMap() {
        registryFeatureFunction(FeatureConsts.INT, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Integer.class);
        });
        registryFeatureFunction(FeatureConsts.DOUBLE, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Double.class);
        });
        registryFeatureFunction(FeatureConsts.FLOAT, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Float.class);
        });
        registryFeatureFunction(FeatureConsts.STRING, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, String.class);
        });
        registryFeatureFunction(FeatureConsts.LONG, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Long.class);
        });
        registryFeatureFunction(FeatureConsts.SHORT, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Short.class);
        });
        registryFeatureFunction(FeatureConsts.CHAR, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Character.class);
        });
        registryFeatureFunction(FeatureConsts.BYTE, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Byte.class);
        });
        registryFeatureFunction(FeatureConsts.BOOLEAN, (value, node, context) -> {
            return ObjectConvertor.tryConvertAsType(value, Boolean.class);
        });
        registryFeatureFunction(FeatureConsts.RENDER, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return render(text, context);
        });
        registryFeatureFunction(FeatureConsts.VISIT, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return visit(text, context);
        });
        registryFeatureFunction(FeatureConsts.EVAL, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return eval(text, context);
        });
        registryFeatureFunction(FeatureConsts.TEST, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return test(text, context);
        });
        registryFeatureFunction(FeatureConsts.CONTEXT, (value, node, context) -> {
            return context;
        });
        registryFeatureFunction(FeatureConsts.EXECUTOR, (value, node, context) -> {
            return BasicJdbcProcedureExecutor.this;
        });
        registryFeatureFunction(FeatureConsts.NODE, (value, node, context) -> {
            return node;
        });
        registryFeatureFunction(FeatureConsts.NULL, (value, node, context) -> {
            return null;
        });
        registryFeatureFunction(FeatureConsts.DATE, (value, node, context) -> {
            String text = String.valueOf(value);
            String patternText = node.getTagAttrMap().get(AttrConsts.PATTERN);
            boolean processed = false;
            try {
                if (patternText != null) {
                    Object patternValue = attrValue(AttrConsts.PATTERN, FeatureConsts.VISIT, node, context);
                    if (patternValue != null) {
                        value = new SimpleDateFormat(patternText).parse(text);
                        processed = true;
                    }
                }
            } catch (Exception e) {

            }
            if (!processed) {
                value = ObjectConvertor.tryParseDate(text);
            }
            return value;
        });
        registryFeatureFunction(FeatureConsts.TRIM, (value, node, context) -> {
            if (value == null) {
                return null;
            }
            return String.valueOf(value).trim();
        });
        registryFeatureFunction(FeatureConsts.ALIGN, (value, node, context) -> {
            if (value == null) {
                return null;
            }
            String text = String.valueOf(value);
            String[] lines = text.split("\n");
            StringBuilder builder = new StringBuilder();
            for (String line : lines) {
                int idx = line.indexOf("|");
                if (idx >= 0) {
                    builder.append(line.substring(idx + 1));
                } else {
                    builder.append(line);
                }
                builder.append("\n");
            }
            return builder.toString();
        });
        registryFeatureFunction(FeatureConsts.BODY_TEXT, (value, node, context) -> {
            return node.getTextBody();
        });
        registryFeatureFunction(FeatureConsts.BODY_XML, (value, node, context) -> {
            return node.getTagBody();
        });
        registryFeatureFunction(FeatureConsts.SPACING_LEFT, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return " " + text;
        });
        registryFeatureFunction(FeatureConsts.SPACING_RIGHT, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return text + " ";
        });
        registryFeatureFunction(FeatureConsts.SPACING, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return " " + text + " ";
        });
        registryFeatureFunction(FeatureConsts.LOWER, (value, node, context) -> {
            return value == null ? null : String.valueOf(value).toLowerCase();
        });
        registryFeatureFunction(FeatureConsts.UPPER, (value, node, context) -> {
            return value == null ? null : String.valueOf(value).toUpperCase();
        });
        registryFeatureFunction(FeatureConsts.HASHCODE, (value, node, context) -> {
            return value == null ? 0 : value.hashCode();
        });

        registryFeatureFunction(FeatureConsts.CLASS, (value, node, context) -> {
            String text = value == null ? "" : String.valueOf(value);
            return loadClass(text);
        });
        registryFeatureFunction(FeatureConsts.NOT, (value, node, context) -> {
            boolean ok = toBoolean(value);
            return !ok;
        });
        registryFeatureFunction(FeatureConsts.DIALECT, (value, node, context) -> {
            try {
                String databases = value == null ? null : String.valueOf(value);
                String datasource = (String) attrValue(AttrConsts.DATASOURCE, FeatureConsts.STRING, node, context);
                boolean ok = supportDatabaseDialect(datasource, databases, context);
                return ok;
            } catch (Exception e) {
                logger().logWarn(() -> e.getMessage(), e);
            }
            return false;
        });
        registryFeatureFunction(FeatureConsts.IS_NULL, (value, node, context) -> {
            return value == null;
        });
        registryFeatureFunction(FeatureConsts.IS_NOT_NULL, (value, node, context) -> {
            return value != null;
        });
        registryFeatureFunction(FeatureConsts.IS_EMPTY, (value, node, context) -> {
            return value == null || "".equals(value);
        });
        registryFeatureFunction(FeatureConsts.IS_NOT_EMPTY, (value, node, context) -> {
            return value != null && !"".equals(value);
        });
        registryFeatureFunction(FeatureConsts.DATE_NOW, (value, node, context) -> {
            return new Date();
        });
        registryFeatureFunction(FeatureConsts.UUID, (value, node, context) -> {
            return UUID.randomUUID().toString();
        });
        registryFeatureFunction(FeatureConsts.CURRENT_TIME_MILLIS, (value, node, context) -> {
            return System.currentTimeMillis();
        });
        registryFeatureFunction(FeatureConsts.SNOW_UID, (value, node, context) -> {
            return SnowflakeLongUid.getId();
        });
        registryFeatureFunction(FeatureConsts.NEW_MAP, (value, node, context) -> {
            return new LinkedHashMap<>();
        });
        registryFeatureFunction(FeatureConsts.NEW_LIST, (value, node, context) -> {
            return new ArrayList<>();
        });
        registryFeatureFunction(FeatureConsts.NEW_SET, (value, node, context) -> {
            return new LinkedHashSet<>();
        });
        registryFeatureFunction(FeatureConsts.LOCATION_FILE, (value, node, context) -> {
            return node.getLocationFile();
        });
        registryFeatureFunction(FeatureConsts.LOCATION_LINE, (value, node, context) -> {
            return node.getLocationLineNumber();
        });
        registryFeatureFunction(FeatureConsts.LOCATION_TAG, (value, node, context) -> {
            return node.getTagName();
        });
        registryFeatureFunction(FeatureConsts.LOCATION, (value, node, context) -> {
            return XmlNode.getNodeLocation(node);
        });

        afterInitFeatureMap();
    }

    public void afterInitFeatureMap() {

    }

    protected void initConstAttrValueOptimizeFeatures() {
        constAttrValueOptimizeFeatures.addAll(Arrays.asList(FeatureConsts.CONST_FEATURES));
    }

    public Object resolveFeature(Object value, String feature, XmlNode node, Map<String, Object> context) {
        if (feature == null || feature.isEmpty()) {
            return value;
        }
        FeatureFunction featureFunction = getFeatureFunctions().get(feature);
        if (featureFunction != null) {
            return featureFunction.feature(value, node, context);
        } else {
            try {
                IMethod method = ContextHolder.CONVERT_METHOD_MAP.get(feature);
                if (method != null) {
                    return method.invoke(null, value);
                }
            } catch (Throwable e) {
                logger().logWarn(e.getMessage(), e);
            }
            try {
                Function function = ContextHolder.CONVERT_FUNC_MAP.get(feature);
                if (function != null) {
                    return function.apply(value);
                }
            } catch (Exception e) {
                logger().logWarn(e.getMessage(), e);
            }
        }
        return value;
    }

    public boolean supportDatabaseDialect(String datasource, String databases, Map<String, Object> params) throws Exception {
        if (databases == null) {
            return false;
        }
        Connection conn = getConnection(datasource, params);
        List<String> databaseNames = detectDatabaseDialectType(conn);
        String[] arr = databases.split(",");
        for (String item : arr) {
            for (String databaseName : databaseNames) {
                if (item.equalsIgnoreCase(databaseName)) {
                    return true;
                }
            }
        }
        return false;
    }

    public List<String> detectDatabaseType(DatabaseType databaseType) throws Exception {
        List<String> ret = new ArrayList<>();
        if (databaseType == null) {
            return ret;
        }
        String name = databaseType.db();
        String enumName = databaseType.name();
        ret.add(name.toLowerCase());
        ret.add(enumName.toLowerCase());
        return ret;
    }

    public List<String> detectDatabaseType(Connection conn) throws Exception {
        DatabaseType databaseType = getDatabaseType(conn);
        return detectDatabaseType(databaseType);
    }

    public List<String> detectDatabaseDialectType(Connection conn) throws Exception {
        DatabaseType databaseType = getDatabaseDialectType(conn);
        return detectDatabaseType(databaseType);
    }

    @Override
    public boolean toBoolean(Object obj) {
        return ObjectConvertor.toBoolean(obj);
    }

    @Override
    public void debug(boolean enable) {
        this.debug.set(enable);
        this.logger.debug(enable);
    }

    @Override
    public boolean isDebug() {
        Boolean ok = ContextHolder.DEBUG_MODE.get();
        if (ok != null && ok) {
            return true;
        }
        return this.debug.get();
    }

    @Override
    public void openDebugger(String tag, Object context, String conditionExpression) {
        if (isDebug()) {
            String location = null;
            try {
                location = String.valueOf(visit(ParamsConsts.TRACE_LOCATION, context));
            } catch (Exception e) {

            }
            System.out.println("debugger [" + tag + "] [" + conditionExpression + "] wait for input line to continue, trace near : " + location);
            System.out.println("continue.");
        }
    }

    protected static final InheritableThreadLocal<Consumer<String>> threadLogAppender = new InheritableThreadLocal<>();

    // 添加一个内部类，专门用于实现对日志的线程级别分发
    protected class ThreadAppenderJdbcProcedureLogger implements JdbcProcedureLogger {
        protected final DateTimeFormatter logTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS");

        public InheritableThreadLocal<Consumer<String>> getThreadLocal() {
            return threadLogAppender;
        }

        public JdbcProcedureLogger logger() {
            return BasicJdbcProcedureExecutor.this.logger;
        }

        @Override
        public void debug(boolean enable) {
            BasicJdbcProcedureExecutor.this.logger.debug(enable);
        }

        @Override
        public boolean isDebug() {
            return BasicJdbcProcedureExecutor.this.logger.isDebug();
        }

        @Override
        public void logDebug(Supplier<Object> supplier, Throwable e) {
            if (isDebug()) {
                BasicJdbcProcedureExecutor.this.logger.logDebug(supplier, e);
                proxy("DEBUG", supplier, e);
            }
        }

        @Override
        public void logInfo(Supplier<Object> supplier, Throwable e) {
            BasicJdbcProcedureExecutor.this.logger.logInfo(supplier, e);
            proxy("INFO", supplier, e);
        }

        @Override
        public void logWarn(Supplier<Object> supplier, Throwable e) {
            BasicJdbcProcedureExecutor.this.logger.logWarn(supplier, e);
            proxy("WARN", supplier, e);
        }

        @Override
        public void logError(Supplier<Object> supplier, Throwable e) {
            BasicJdbcProcedureExecutor.this.logger.logError(supplier, e);
            proxy("ERROR", supplier, e);
        }

        public void proxy(String logLevel, Supplier<Object> supplier, Throwable e) {
            Consumer<String> consumer = threadLogAppender.get();
            if (consumer == null) {
                return;
            }
            try {
                String location = ContextHolder.traceLocation();
                consumer.accept(String.format("%s [%5s] [%10s] : %s", logTimeFormatter.format(LocalDateTime.now()), logLevel, Thread.currentThread().getName(), "near " + location + ", msg: " + supplier.get()));
                if (e != null) {
                    JdbcProcedureUtil.purifyStackTrace(e, true);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    PrintStream ps = new PrintStream(bos);
                    e.printStackTrace(ps);
                    ps.flush();
                    String err = new String(bos.toByteArray());
                    consumer.accept(err);
                }
            } catch (Throwable ex) {

            }
        }
    }


    @Override
    public Consumer<String> applyThreadLogAppender(Consumer<String> consumer) {
        Consumer<String> ret = threadLogAppender.get();
        threadLogAppender.set(consumer);
        return ret;
    }

    @Override
    public JdbcProcedureLogger logger() {
        return this.threadAppenderLogger;
    }

    protected LruMap<String, Class<?>> cacheLoadClass = new LruMap<>(512);

    @Override
    public Class<?> loadClass(String className) {
        if (className == null) {
            return null;
        }
        synchronized (this) {
            Class<?> ret = cacheLoadClass.get(className);
            if (ret != null) {
                return ret;
            }
            ret = loadClass0(className);
            if (ret != null) {
                cacheLoadClass.put(className, ret);
            }
            return ret;
        }
    }

    public Class<?> loadClass0(String className) {
        Class<?> ret = ReflectResolver.loadClass(className);
        if (ret != null) {
            return ret;
        }

        List<String> prefixes = new ArrayList<>(Arrays.asList(new String[]{
                "",
        }));
        prefixes.addAll(ContextHolder.LOAD_PACKAGE_SET);
        Class<?> clazz = null;
        for (String prefix : prefixes) {
            try {
                clazz = ReflectResolver.loadClass(prefix + className);
                if (clazz != null) {
                    return clazz;
                }
            } catch (Exception e) {

            }
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (clazz == null) {
            clazz = innerLoadClass(className, loader);
        }
        return clazz;
    }

    public Class<?> innerLoadClass(String className, ClassLoader loader) {
        return null;
    }

    @Override
    public boolean test(String script, Object params) {
//        if(isDebug()) {
//            logger().logDebug("test [" + script + "] near [" + ContextHolder.traceLocation() + "] ... ");
//        }
        String test = unescapeTestScript(script);
//        if(isDebug()) {
//            logger().logDebug("test:" + test);
//        }
        try {
            Boolean ok = ObjectConvertor.tryParseBoolean(test);
            if (ok != null) {
//                if(isDebug()) {
//                    logger().logDebug( "test [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ok));
//                }
                return ok;
            }
        } catch (Exception e) {

        }
        boolean ret = innerTest(test, params);
//        if(isDebug()) {
//            logger().logDebug("test [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ret));
//        }
        return ret;
    }

    public String stringifyWithType(Object obj) {
        Object val = obj;
        if (obj != null) {
            Class<?> clazz = obj.getClass();
            if (TypeOf.isBaseType(clazz)) {
                val = obj;
            } else if (TypeOf.typeOfAny(clazz,
                    CharSequence.class, Appendable.class,
                    AtomicInteger.class, AtomicLong.class, AtomicBoolean.class,
                    Date.class, LocalDateTime.class, LocalDate.class, LocalTime.class,
                    Calendar.class)) {
                val = obj;
            } else if (clazz.isEnum() || clazz.isAnnotation()) {
                val = obj;
            } else if (obj instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) obj;
                boolean isContextParam = true;
                for (String keepName : ParamsConsts.KEEP_NAMES) {
                    if (!map.containsKey(keepName)) {
                        isContextParam = false;
                    }
                }
                if (isContextParam) {
                    val = "ContextMap{size=" + map.size() + "}";
                }

            } else if (TypeOf.typeOf(clazz, XmlNode.class)) {
                val = XmlNode.getNodeLocation((XmlNode) obj);
            } else {
                val = String.valueOf(obj);
            }

        }
        String s = String.valueOf(val);
        if (s.length() > 1000) {
            s = s.substring(0, 1000) + "\n...(more +" + (s.length() - 1000) + ")";
        }
        return "(" + (obj == null ? "null" : obj.getClass()) + ")" + s;
    }

    public String unescapeTestScript(String script) {
        if (script == null) {
            return script;
        }
        script = script.replaceAll("\\s+gte\\s+", " >= ");
        script = script.replaceAll("\\s+lte\\s+", " <= ");
        script = script.replaceAll("\\s+ge\\s+", " >= ");
        script = script.replaceAll("\\s+le\\s+", " <= ");
        script = script.replaceAll("\\s+gt\\s+", " > ");
        script = script.replaceAll("\\s+lt\\s+", " < ");
        script = script.replaceAll("\\s+eq\\s+", " == ");
        script = script.replaceAll("\\s+ne\\s+", " != ");
        return script;
    }

    public String unescapeXmlScript(String script) {
        if (script == null) {
            return script;
        }
        script = script.replaceAll("&gt;", ">");
        script = script.replaceAll("&lt;", "<");
        script = script.replaceAll("&nbsp;", " ");
        script = script.replaceAll("&emsp;", "\t");
        return script;
    }

    public boolean innerTest(String test, Object params) {
        return MybatisMapperInflater.INSTANCE.testExpression(test, params);
    }

    @Override
    public Object eval(String script, Object params) {
//        if(isDebug()) {
//            logger().logDebug("eval [" + script + "] near [" + ContextHolder.traceLocation() + "] ... ");
//        }
        try {
            int v = Integer.parseInt(script);
//            if(isDebug()) {
//                logger().logDebug("eval [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(v));
//            }
        } catch (Exception e) {

        }
        try {
            long v = Long.parseLong(script);
//            if(isDebug()) {
//                logger().logDebug("eval [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(v));
//            }
        } catch (Exception e) {

        }
        try {
            Boolean ok = ObjectConvertor.tryParseBoolean(script);
            if (ok != null) {
//                if(isDebug()) {
//                    logger().logDebug("eval [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ok));
//                }
                return ok;
            }
        } catch (Exception e) {

        }
        try {
            double v = Double.parseDouble(script);
//            if(isDebug()) {
//                logger().logDebug("eval [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(v));
//            }
        } catch (Exception e) {

        }
        Object ret = innerEval(script, params);
//        if(isDebug()) {
//            logger().logDebug("eval [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ret));
//        }
        return ret;
    }

    public Object innerEval(String script, Object params) {
        return MybatisMapperInflater.INSTANCE.evalExpression(script, params);
    }

    @Override
    public Object evalScript(String lang, String script, Map<String, Object> params) {
//        if(isDebug()) {
//            logger().logDebug("eval script [" + script + "] on lang [" + lang + "] near [" + ContextHolder.traceLocation() + "] ... ");
//        }

        EvalScriptProvider provider = null;
        CopyOnWriteArrayList<EvalScriptProvider> list = getEvalScriptProviders();
        for (EvalScriptProvider item : list) {
            if (item.support(lang)) {
                provider = item;
                break;
            }
        }
        if (provider == null) {
            throw new ThrowSignalException("eval script provider not found for lang=" + lang);
        }
        prepareParams(params);
        Object ret = provider.eval(script, params, this);
//        if(isDebug()) {
//            logger().logDebug("eval script [" + script + "] on lang [" + lang + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ret));
//        }
        return ret;
    }

    public boolean isVisitKeepValue(String script) {
        if (script == null) {
            return false;
        }
        script = script.trim();
        for (String keepName : ParamsConsts.KEEP_NAMES) {
            if (script.equals(keepName)) {
                return true;
            }
            if (script.startsWith(keepName + ".")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void visitSet(Map<String, Object> params, String result, Object value) {
//        if(isDebug()){
//            if(!isVisitKeepValue(result)){
//                if(isDebug()) {
//                    logger().logDebug("visit set [" + result + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(value));
//                }
//            }
//        }
        Visitor visitor = Visitor.visit(result, params);
        visitor.set(value);
    }

    @Override
    public void visitDelete(Map<String, Object> params, String result) {
//        if(isDebug()) {
//            logger().logDebug("visit delete [" + result + "] near [" + ContextHolder.traceLocation() + "] ");
//        }
        Visitor visitor = Visitor.visit(result, params);
        visitor.delete();
    }

    @Override
    public Object visit(String script, Object params) {
//        if(isDebug()) {
//            logger().logDebug("visit [" + script + "] near [" + ContextHolder.traceLocation() + "] ... ");
//        }
        if (params instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) params;
            if (map.containsKey(script)) {
                Object ret = map.get(script);
//                if(isDebug()) {
//                    if (!isVisitKeepValue(script)) {
//                        if(isDebug()) {
//                            logger().logDebug("visit [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ret));
//                        }
//                    }
//                }
                return ret;
            }
        }
        try {
            Visitor visitor = Visitor.visit(script, params);
            if (visitor != null) {
                Object ret = visitor.get();
//                if(isDebug()) {
//                    if (!isVisitKeepValue(script)) {
//                        if(isDebug()) {
//                            logger().logDebug("visit [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ret));
//                        }
//                    }
//                }
                return ret;
            }
        } catch (Exception e) {
            logger().logWarn(() -> "visitor access error, will fallback to inner visit, visitor error message:" + e.getMessage(), e);
        }
        Object ret = innerVisit(script, params);
//        if(isDebug()) {
//            if (!isVisitKeepValue(script)) {
//                if(isDebug()) {
//                    logger().logDebug("visit [" + script + "] near [" + ContextHolder.traceLocation() + "] is: " + stringifyWithType(ret));
//                }
//            }
//        }
        return ret;
    }

    public Object innerVisit(String script, Object params) {
        return null;
    }

    @Override
    public String render(String script, Object params) {
//        if(isDebug()) {
//            logger().logDebug("render near [" + ContextHolder.traceLocation() + "] script: " + stringifyWithType(script));
//        }
        String ret = innerRender(script, params);
//        if(isDebug()) {
//            logger().logDebug("render near [" + ContextHolder.traceLocation() + "] \nscript: \n" + stringifyWithType(script) + "\nresult: \n" + stringifyWithType(ret));
//        }
        return ret;
    }

    public String innerRender(String script, Object params) {
        return script;
    }

    public String getMappingDatasourceName(String datasource, Map<String, Object> params) {
        if (datasource == null || datasource.isEmpty()) {
            datasource = ParamsConsts.DEFAULT_DATASOURCE;
        }
        Map<String, String> datasourcesMapping = (Map<String, String>) params.get(ParamsConsts.DATASOURCES_MAPPING);
        if (datasourcesMapping != null) {
            String mapping = datasourcesMapping.get(datasource);
            if (mapping != null && !mapping.isEmpty()) {
                datasource = mapping;
            }
        }
        return datasource;
    }

    @Override
    public Connection getConnection(String datasource, Map<String, Object> params) {
        return getConnectionEntry(datasource, params).getKey();
    }

    public Map.Entry<Connection, String> getConnectionEntry(String datasource, Map<String, Object> params) {
        return getConnectionEntry(datasource, params, true);
    }

    public Map.Entry<Connection, String> getConnectionEntry(String datasource, Map<String, Object> params, boolean require) {
        datasource = getMappingDatasourceName(datasource, params);

        Map<String, Connection> connectionMap = (Map<String, Connection>) params.computeIfAbsent(ParamsConsts.CONNECTIONS, k -> new LinkedHashMap<>());
        Map<String, Long> connectionValidatedMap = (Map<String, Long>) params.computeIfAbsent(ParamsConsts.CONNECTIONS_VALIDATED, (k) -> new LinkedHashMap<>());
        Connection conn = connectionMap.get(datasource);
        if (conn != null) {
            try {
                Long lts = connectionValidatedMap.get(datasource);
                boolean health = false;
                if (lts == null || SystemClock.currentTimeMillis() > lts) {
                    if (!conn.isClosed() && conn.isValid(5)) {
                        if (isDebug()) {
                            logger().logDebug("get-connection:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] find in map");
                        }
                        health = true;
                        connectionValidatedMap.put(datasource, SystemClock.currentTimeMillis() + TimeUnit.SECONDS.toMillis(30));
                    }
                } else {
                    health = true;
                }
                if (health) {
                    return new AbstractMap.SimpleEntry<>(conn, datasource);
                }
            } catch (Exception e) {
                logger().logWarn(() -> "connection closed or are invalided:" + e.getMessage(), e);
            }
            closeConnection(conn, datasource, false, null);
        }

        if (!require) {
            return new AbstractMap.SimpleEntry<>(null, datasource);
        }

        Map<String, DataSource> datasourceMap = (Map<String, DataSource>) params.get(ParamsConsts.DATASOURCES);
        DataSource ds = datasourceMap.get(datasource);
        if (ds != null) {
            try {
                conn = ds.getConnection();
                if (isDebug()) {
                    logger().logDebug("get-connection:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] new connection from datasource");
                }
                afterNewConnection(datasource, conn);
            } catch (SQLException e) {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }

        String newConnDs = datasource;
        if (isDebug()) {
            logger().logDebug(XProc4jConsts.NAME + " new-connection for datasource:" + newConnDs + " near [" + ContextHolder.traceLocation() + "] ");
        }
        if (conn != null) {
            connectionMap.put(datasource, conn);
        }

        if (conn == null) {
            throw new IllegalStateException(XProc4jConsts.NAME + " missing datasource connection: " + newConnDs + " near [" + ContextHolder.traceLocation() + "] ");
        }

        return new AbstractMap.SimpleEntry<>(conn, datasource);
    }


    public void afterNewConnection(String datasource, Connection conn) throws SQLException {
        if (defaultTransactionalConnection.get()) {
            conn.setAutoCommit(false);
            conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
//            conn.setHoldability(ResultSet.HOLD_CURSORS_OVER_COMMIT);
            if (isDebug()) {
                logger().logDebug("after-new-connection:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] none-auto-commit");
            }
        } else {
            conn.setAutoCommit(true);
            if (isDebug()) {
                logger().logDebug("after-new-connection:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] auto-commit");
            }
        }
    }

    public Function<String, String> getColumnNameMapper(Class<?> resultType) {
        return TypeOf.typeOf(resultType, Map.class) ? (mapTypeColumnNameMapper) : otherTypeColumnNameMapper;
    }

    public void reportExecSql(String datasource, int effectCount, long useMillsSeconds, BindSql bql, Throwable ex, Map<String, Object> params) {
        visitSet(params, ParamsConsts.TRACE_LAST_SQL, bql);
        visitSet(params, ParamsConsts.TRACE_LAST_SQL_EFFECT_COUNT, effectCount);
        visitSet(params, ParamsConsts.TRACE_LAST_SQL_USE_TIME, useMillsSeconds);

        ContextHolder.TRACE_LAST_SQL.set(bql);
        ContextHolder.TRACE_LAST_SQL_EFFECT_COUNT.set(effectCount);
        ContextHolder.TRACE_LAST_SQL_USE_TIME.set(useMillsSeconds);

        if (true) {
            SqlExecUseTimeEvent event = new SqlExecUseTimeEvent();
            event.setExecutor(this);
            event.setContext(params);
            event.setUseMillsSeconds(useMillsSeconds);
            event.setBql(bql);
            event.setLocation(ContextHolder.traceLocation());
            event.setDatasource(datasource);
            event.setEffectCount(effectCount);
            event.setEx(ex);
            publishEvent(event);
        }
        if (useMillsSeconds >= slowSqlMinMillsSeconds) {
            logger().logWarn("slow sql, use " + useMillsSeconds + "(ms) [" + datasource + "]: " + bql);
            SlowSqlEvent event = new SlowSqlEvent();
            event.setExecutor(this);
            event.setContext(params);
            event.setUseMillsSeconds(useMillsSeconds);
            event.setBql(bql);
            event.setLocation(ContextHolder.traceLocation());
            event.setDatasource(datasource);
            event.setEffectCount(effectCount);
            event.setEx(ex);
            publishEvent(event);
        }
    }

    public void afterSqlActionHook(Connection conn, String datasource, SqlActionType type, BindSql bql) {
        SqlActionHookEvent event = new SqlActionHookEvent();
        event.setExecutor(this);
        event.setConnection(conn);
        event.setDatasource(datasource);
        event.setType(type);
        event.setBql(bql);
        sendEvent(event);
    }

    @Override
    public List<?> sqlQueryList(String datasource, BindSql bql, Map<String, Object> params, Class<?> resultType) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (isDebug()) {
                logger().logDebug("sql-query-list:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql);
            }
            execBql = bql;
            List<?> list = JdbcResolver.list(conn, execBql, resultType, -1, getColumnNameMapper(resultType));
            effectCount = (list.isEmpty() ? 0 : 1);
            if (isDebug()) {
                logger().logDebug("sql-query-list:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql + "\nresult: is-empty:" + list.isEmpty());
            }
            afterSqlActionHook(conn, datasource, SqlActionType.QUERY_LIST, execBql);
            return list;
        } catch (Exception e) {
            ex = e;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }

    @Override
    public List<QueryColumn> sqlQueryColumns(String datasource, BindSql bql, Map<String, Object> params) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (isDebug()) {
                logger().logDebug("sql-query-columns:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql);
            }
            execBql = bql;
            QueryResult qr = JdbcResolver.query(conn, execBql, 1);
            List<QueryColumn> list = qr.getColumns();
            effectCount = (list.isEmpty() ? 0 : 1);
            if (isDebug()) {
                logger().logDebug("sql-query-columns:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql + "\nresult: is-empty:" + list.isEmpty());
            }
            afterSqlActionHook(conn, datasource, SqlActionType.QUERY_COLUMNS, execBql);
            return list;
        } catch (Exception e) {
            ex = null;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }

    public DatabaseType getDatabaseType(Connection conn) throws SQLException {
        return DatabaseType.typeOfConnection(conn);
    }

    public DatabaseType getDatabaseDialectType(Connection conn) throws SQLException {
        return DatabaseType.dialectOfConnection(conn);
    }

    @Override
    public Object sqlQueryObject(String datasource, BindSql bql, Map<String, Object> params, Class<?> resultType) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (isDebug()) {
                logger().logDebug("sql-query-object:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql);
            }
            execBql = bql;
            Object obj = JdbcResolver.get(conn, execBql, resultType);
            effectCount = (obj == null ? 0 : 1);
            if (isDebug()) {
                logger().logDebug("sql-query-object:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql + "\nresult: " + stringifyWithType(obj));
            }
            afterSqlActionHook(conn, datasource, SqlActionType.QUERY_OBJECT, execBql);
            return obj;
        } catch (Exception e) {
            ex = e;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }

    public void fillDatabaseDialectType(Map<String, Object> params, Connection conn) throws SQLException {
        DatabaseType databaseType = getDatabaseType(conn);
        visitSet(params, MybatisMapperInflater.DATABASE_TYPE, DatabaseType.stringify(databaseType));
        DatabaseType dialectType = getDatabaseDialectType(conn);
        visitSet(params, MybatisMapperInflater.DIALECT_TYPE, DatabaseType.stringify(dialectType));
    }

    @Override
    public Object sqlQueryRow(String datasource, BindSql bql, Map<String, Object> params, Class<?> resultType) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (isDebug()) {
                logger().logDebug("sql-query-row:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql);
            }
            execBql = bql;
            Object row = JdbcResolver.find(conn, execBql, resultType, getColumnNameMapper(resultType));
            effectCount = (row == null ? 0 : 1);
            if (isDebug()) {
                logger().logDebug("sql-query-row:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql + "\nresult:" + stringifyWithType(row));
            }
            afterSqlActionHook(conn, datasource, SqlActionType.QUERY_ROW, execBql);
            return row;
        } catch (Exception e) {
            ex = e;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }

    @Override
    public int sqlUpdate(String datasource, BindSql bql, Map<String, Object> params) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (isDebug()) {
                logger().logDebug("sql-update:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql);
            }
            execBql = bql;
            int num = JdbcResolver.update(conn, execBql);
            effectCount = num;
            if (isDebug()) {
                logger().logDebug("sql-update:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql + "\nresult:" + num);
            }
            afterSqlActionHook(conn, datasource, SqlActionType.UPDATE, execBql);
            return num;
        } catch (Exception e) {
            ex = e;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }


    @Override
    public Map<String, Object> sqlCall(String datasource, BindSql bql, Map<String, Object> params) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (isDebug()) {
                logger().logDebug("sql-call:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql);
            }
            execBql = bql;
            Map<String, Object> map = JdbcResolver.callNaming(conn, bql);
            effectCount = -1;
            if (isDebug()) {
                logger().logDebug("sql-call:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + bql + "\nresult:" + map.size());
            }
            afterSqlActionHook(conn, datasource, SqlActionType.CALL, execBql);
            return map;
        } catch (Exception e) {
            ex = e;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }


    @Override
    public BindSql sqlWrapPage(String datasource, BindSql bql, ApiOffsetSize page, Map<String, Object> params) {
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (page != null && (page.getOffset() != null || page.getSize() != null)) {
                IPageWrapper wrapper = PageWrappers.wrapper(conn);
                bql = wrapper.apply(bql, page);
            }
            BindSql pageSql = bql;
            if (isDebug()) {
                logger().logDebug("sql-wrap-page:datasource=" + datasource + ", databaseType=" + params.get(MybatisMapperInflater.DATABASE_TYPE) + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + pageSql);
            }
            return pageSql;
        } catch (Exception e) {
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }
    }

    @Override
    public BindSql sqlWrapCount(String datasource, BindSql bql, Map<String, Object> params) {
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            ICountWrapper wrapper = CountWrappers.wrapper(conn);
            bql = wrapper.apply(bql);
            BindSql pageSql = bql;
            if (isDebug()) {
                logger().logDebug("sql-wrap-count:datasource=" + datasource + ", databaseType=" + params.get(MybatisMapperInflater.DATABASE_TYPE) + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + pageSql);
            }
            return pageSql;
        } catch (Exception e) {
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }
    }


    @Override
    public boolean sqlAdapt(String datasource, String databases, Map<String, Object> params) {
        try {
            String key = databases;
            if (key == null || key.isEmpty()) {
                return false;
            }
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            List<String> databaseNames = detectDatabaseDialectType(conn);
            String[] arr = key.split(",");
            for (String item : arr) {
                for (String databaseName : databaseNames) {
                    if (item.equalsIgnoreCase(databaseName)) {
                        return true;
                    }
                }
            }
            return false;

        } catch (Exception e) {
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }

    }

    @Override
    public BindSql sqlScript(String datasource, List<Map.Entry<String, Object>> dialectScriptList, Map<String, Object> params, ApiOffsetSize page) {
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            Map.Entry<String, BindSql> entry = getDialectSqlScript(dialectScriptList, conn, params);
            fillDatabaseDialectType(params, conn);
            BindSql bql = entry.getValue();
            if (page != null && (page.getOffset() != null || page.getSize() != null)) {
                IPageWrapper wrapper = PageWrappers.wrapper(conn);
                bql = wrapper.apply(bql, page);
            }
            BindSql pageSql = bql;
            if (isDebug()) {
                logger().logDebug("sql-script:datasource=" + datasource + ", dialect=" + entry.getKey() + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + pageSql);
            }
            return pageSql;
        } catch (Exception e) {
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(e.getMessage(), e);
            }
        }
    }

    public BindSql resolveSqlScript(String script, Map<String, Object> params) throws Exception {
        MybatisMapperNode mapperNode = MybatisMapperParser.parseScriptNode(script);
        BindSql bql = getMybatisMapperInflater().inflateSqlNode(mapperNode, params, new HashMap<>());
        return bql;
    }

    public MybatisMapperInflater getMybatisMapperInflater() {
        return MybatisMapperInflater.INSTANCE;
    }


    public Map.Entry<String, BindSql> getDialectSqlScript(List<Map.Entry<String, Object>> dialectScriptList,
                                                          Connection conn,
                                                          Map<String, Object> params) throws Exception {
        Map.Entry<String, BindSql> firstScript = null;
        Map.Entry<String, BindSql> nullScript = null;
        for (Map.Entry<String, Object> entry : dialectScriptList) {
            Map.Entry<String, BindSql> val = new AbstractMap.SimpleEntry<>(entry.getKey(), null);
            Object scriptObj = entry.getValue();
            if (scriptObj instanceof BindSql) {
                BindSql bql = (BindSql) scriptObj;
                val.setValue(bql);
            } else {
                String str = String.valueOf(scriptObj);
                BindSql bql = resolveSqlScript(str, params);
                val.setValue(bql);
            }
            if (firstScript == null) {
                firstScript = val;
            }
            String key = entry.getKey();
            if (key == null || key.isEmpty()) {
                if (nullScript == null) {
                    nullScript = val;
                }
            }
            if (key != null) {
                List<String> databaseNames = detectDatabaseDialectType(conn);
                String[] arr = key.split(",");
                for (String item : arr) {
                    for (String databaseName : databaseNames) {
                        if (item.equalsIgnoreCase(databaseName)) {
                            return val;
                        }
                    }
                }
            }
        }
        if (nullScript != null) {
            return nullScript;
        }
        return firstScript;
    }

    @Override
    public List<?> sqlQueryPage(String datasource, BindSql bql, Map<String, Object> params, Class<?> resultType, ApiOffsetSize page) {
        long bts = SystemClock.currentTimeMillis();
        BindSql execBql = null;
        int effectCount = 0;
        Throwable ex = null;
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            fillDatabaseDialectType(params, conn);
            if (page != null && (page.getOffset() != null || page.getSize() != null)) {
                IPageWrapper wrapper = PageWrappers.wrapper(conn);
                bql = wrapper.apply(bql, page);
            }
            BindSql pageBql = bql;
            if (isDebug()) {
                logger().logDebug("sql-query-page:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + pageBql);
            }
            execBql = pageBql;
            List<?> list = JdbcResolver.list(conn, execBql, resultType, -1, getColumnNameMapper(resultType));
            effectCount = (list.isEmpty() ? 0 : 1);
            if (isDebug()) {
                logger().logDebug("sql-query-page:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] " + " \n\tbql:\n" + pageBql + "\nresult: is-empty:" + list.isEmpty());
            }
            afterSqlActionHook(conn, datasource, SqlActionType.QUERY_PAGE, execBql);
            return list;
        } catch (Exception e) {
            ex = e;
            if (e instanceof SignalException) {
                throw (SignalException) e;
            } else {
                throw new ThrowSignalException(execBql != null ? (e.getMessage() + "\nwith datasource=" + datasource + "\n" + execBql) : e.getMessage(), e);
            }
        } finally {
            long ets = SystemClock.currentTimeMillis();
            long useTs = ets - bts;
            reportExecSql(datasource, effectCount, useTs, execBql, ex, params);
        }
    }

    @Override
    public void sqlTransBegin(String datasource, int isolation, Map<String, Object> params) {
        if (isDebug()) {
            logger().logDebug("sql-trans-begin:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] ");
        }
        try {
            if (isolation < 0) {
                isolation = Connection.TRANSACTION_READ_COMMITTED;
            }
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            conn.setAutoCommit(false);
            conn.setTransactionIsolation(isolation);
            if (isDebug()) {
                logger().logDebug("sql-trans-begin:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] no-auto-commit");
            }
            afterSqlActionHook(conn, datasource, SqlActionType.TRANS_BEGIN, null);
        } catch (SQLException e) {
            throw new ThrowSignalException(e.getMessage(), e);
        }
    }

    @Override
    public void sqlTransCommit(String datasource, Map<String, Object> params, boolean checked) {
        if (isDebug()) {
            logger().logDebug("sql-trans-commit:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] ");
        }
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params, false);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();
            if (conn == null) {
                if (isDebug()) {
                    logger().logDebug("sql-trans-commit:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] not initialized or invalid!");
                }
                return;
            }
            if (checked) {
                if (!conn.getAutoCommit()) {
                    conn.commit();
                    if (isDebug()) {
                        logger().logDebug("sql-trans-commit:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] checked commit");
                    }
                }
            } else {
                conn.commit();
                if (isDebug()) {
                    logger().logDebug("sql-trans-commit:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] direct commit");
                }
            }
            afterSqlActionHook(conn, datasource, SqlActionType.TRANS_COMMIT, null);
        } catch (SQLException e) {
            throw new ThrowSignalException(e.getMessage(), e);
        }
    }

    @Override
    public void sqlTransRollback(String datasource, Map<String, Object> params, boolean checked) {
        if (isDebug()) {
            logger().logDebug("sql-trans-rollback:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] ");
        }
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params, false);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();
            if (conn == null) {
                if (isDebug()) {
                    logger().logDebug("sql-trans-rollback:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] not initialized or invalid!");
                }
                return;
            }
            if (checked) {
                if (!conn.getAutoCommit()) {
                    conn.rollback();
                    if (isDebug()) {
                        logger().logDebug("sql-trans-rollback:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] checked rollback");
                    }
                }
            } else {
                conn.rollback();
                if (isDebug()) {
                    logger().logDebug("sql-trans-rollback:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] direct rollback");
                }
            }
            afterSqlActionHook(conn, datasource, SqlActionType.TRANS_ROLLBACK, null);
        } catch (SQLException e) {
            throw new ThrowSignalException(e.getMessage(), e);
        }
    }

    @Override
    public void sqlTransNone(String datasource, Map<String, Object> params, boolean checked) {
        if (isDebug()) {
            logger().logDebug("sql-trans-none:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] ");
        }
        try {
            Map.Entry<Connection, String> connEntry = getConnectionEntry(datasource, params);
            Connection conn = connEntry.getKey();
            datasource = connEntry.getValue();

            if (checked) {
                if (!conn.getAutoCommit()) {
                    conn.commit();
                    if (isDebug()) {
                        logger().logDebug("sql-trans-none:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] checked commit");
                    }
                }
            }
            conn.setAutoCommit(true);
            if (isDebug()) {
                logger().logDebug("sql-trans-none:datasource=" + datasource + " near [" + ContextHolder.traceLocation() + "] auto-commit");
            }
            afterSqlActionHook(conn, datasource, SqlActionType.TRANS_NONE, null);
        } catch (SQLException e) {
            throw new ThrowSignalException(e.getMessage(), e);
        }
    }

    @FunctionalInterface
    public interface ExecXmlNodeDelegateTask {
        void exec(XmlNode node, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) throws Throwable;
    }

    @FunctionalInterface
    public interface ExecJavaCallerDelegateTask {
        void exec(JdbcProcedureJavaCaller caller, Map<String, Object> params, boolean beforeNewConnection, boolean afterCloseConnection) throws Throwable;
    }

    @FunctionalInterface
    public interface ExecDelegateTask {
        void exec(Map<String, Object> params, Object... args) throws Throwable;
    }

}
