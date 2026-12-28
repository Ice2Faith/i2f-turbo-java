package i2f.ai.std.service.proxy;

import i2f.ai.std.agent.*;
import i2f.ai.std.agent.event.HitlAgentEvent;
import i2f.ai.std.agent.runtime.HitlRuntimeContext;
import i2f.ai.std.agent.runtime.impl.DefaultHitlRuntimeContext;
import i2f.ai.std.agent.runtime.impl.DelegatingHitlRuntimeContext;
import i2f.ai.std.agent.tool.HitlToolCallApprovalStrategy;
import i2f.ai.std.agent.tool.HitlToolCallInterceptor;
import i2f.ai.std.rag.RagTools;
import i2f.ai.std.rag.RagWorker;
import i2f.ai.std.service.annotations.*;
import i2f.ai.std.service.core.HitlServiceEventConsumer;
import i2f.ai.std.service.core.HitlServiceSessionMutator;
import i2f.ai.std.service.core.HitlServiceToolManager;
import i2f.ai.std.service.exception.HitlServiceException;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.skill.SkillsTools;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchemaAnnotationResolver;
import i2f.context.std.INamingContext;
import i2f.invokable.IInvokable;
import i2f.invokable.method.impl.jdk.JdkMethod;
import i2f.match.regex.RegexUtil;
import i2f.mutator.BaseMutator;
import i2f.proxy.std.IProxyInvocationHandler;
import i2f.proxy.std.impl.MethodHandlesUtil;
import i2f.reflect.vistor.Visitor;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.typeof.TypeOf;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Hitl 声明式服务动态代理处理器
 * <p>
 * 以 {@code i2f.ai.std.service.annotations.*} 注解声明服务方法，底层由 {@link HitlAgent} 驱动，
 * 仅依赖注解声明与 Hitl 类型体系。
 * <ul>
 *     <li> Agent 解析：按 method 上 {@link AiAgents}、类上 {@code @AiService.agent()} 的顺序查找，
 *          命中 {@code @AiAgents.value()} 名称或 {@link AiAgents#clazz()} 类型的 Bean；
 *          均未命中时从上下文按类型获取 {@link HitlAgent}。</li>
 *     <li> 异常终止：runStatus 为 error / approval / summary_done / interrupted / limited 时不返回结果，
 *          统一抛出 {@link HitlServiceException} 并携带 session / proxyHandler / toolManager。</li>
 *     <li> 工具审批：使用 HitlAgent 默认审批策略，默认暂停；暂停在 runStatus=approval 时抛出异常返回。</li>
 *     <li> 总结轮：默认开启 {@link HitlAgentContext#setEnableAutoContinueSummary(boolean)} 自动续跑；
 *          若关闭后暂停在 runStatus=summary_done，则抛出异常返回。</li>
 *     <li> 工具裁剪：保持 HitlAgentContext.enableLruTools 默认开启，不做覆盖。</li>
 *     <li> 标签过滤：{@code @AiTools.tags} 仅过滤工具（无标签工具保留、框架固定工具豁免），
 *          {@code @AiSkills.tags} 仅过滤技能，各管各的。</li>
 *     <li> 工具执行期可通过 {@code ToolCallContextHolder} 获取 {@link HitlAgent#HOLDER_KEY_SESSION} 等上下文。</li>
 *     <li> {@link AiService#enable()} 不参与代理流程。</li>
 *     <li> 参数注入：按方法签名声明类型优先识别，声明类型为 {@code Object} 时退化为运行时 instanceof 兜底。
 *          支持 {@link HitlAgent}、{@link HitlAgentContext}、{@link HitlRequest}、
 *          {@link HitlRuntimeContext}、{@link HitlToolCallApprovalStrategy}、{@link HitlToolCallInterceptor}、
 *          {@link HitlPromptInjector}、{@link HitlServiceEventConsumer}（含 {@code Consumer<HitlAgentEvent>}）、
 *          {@link HitlServiceSessionMutator}，
 *          方便调用方直接替换控制面/运行面能力、注入额外系统提示词、订阅事件以及驱动前修改会话。</li>
 *     <li> 返回类型：支持 {@code void/Void}、{@code Object}/{@link HitlAgentSession}、
 *          {@link HitlStructureResult}、{@link HitlMessage}、{@code CharSequence}，其余类型按结构化输出处理。</li>
 *     <li> 技能/RAG 工具自动补齐：基座 ToolManager 未提供同名（含 provider 前缀后缀）工具时自动补齐。</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/18
 * @desc Hitl 声明式服务动态代理处理器
 */
@Data
@NoArgsConstructor
public class HitlServiceDynamicProxyHandler implements IProxyInvocationHandler, BaseMutator<HitlServiceDynamicProxyHandler> {
    /**
     * 命名上下文，用于按名称/类型查找 HitlAgent 与工具 Bean
     */
    protected INamingContext context;
    /**
     * JSON Schema 注解解析器
     */
    protected JsonSchemaAnnotationResolver resolver = JsonSchemaAnnotationResolver.INSTANCE;

    /**
     * 是否默认开启总结自动继续（默认开启，总结轮自动续跑）
     */
    protected boolean autoContinueSummary = true;

    /**
     * 使用默认 JSON Schema 注解解析器创建处理器
     *
     * @param context 命名上下文，用于按名称/类型查找 HitlAgent 与工具 Bean
     */
    public HitlServiceDynamicProxyHandler(INamingContext context) {
        this.context = context;
    }

    /**
     * 使用自定义 JSON Schema 注解解析器创建处理器
     *
     * @param context  命名上下文，用于按名称/类型查找 HitlAgent 与工具 Bean
     * @param resolver JSON Schema 注解解析器
     */
    public HitlServiceDynamicProxyHandler(INamingContext context, JsonSchemaAnnotationResolver resolver) {
        this.context = context;
        this.resolver = resolver;
    }

    @Override
    public Object invoke(Object proxy, IInvokable invokable, Object... args) throws Throwable {

        if (!(invokable instanceof JdkMethod)) {
            throw new IllegalArgumentException("only supports JdkMethod");
        }
        JdkMethod jdkMethod = (JdkMethod) invokable;
        Method method = jdkMethod.getMethod();

        // 处理默认方法，default 实现的方法不进行代理
        // 这里就允许使用默认方法实现一些 Tools(function-calling) 方法
        if (method.isDefault()) {
            // 直接使用 method.invoke(proxy,args)
            // 会导致无限自身递归调用，最终栈溢出
            // Java 8 兼容写法
            // 通过反射获取 MethodHandle
            MethodHandle mh = MethodHandlesUtil.getDefaultMethodHandle(method);

            // 绑定实例（proxy）并调用
            return mh.bindTo(proxy).invokeWithArguments(args);
        }

        if (args == null) {
            args = new Object[0];
        }

        HitlAgent agent = null;
        HitlAgentContext agentContext = null;
        HitlRequest request = new HitlRequest();
        HitlRuntimeContext hitlRuntimeContext = null;
        HitlToolCallApprovalStrategy toolCallApprovalStrategy = null;
        HitlToolCallInterceptor toolCallInterceptor = null;
        HitlPromptInjector promptInjector = null;
        HitlServiceEventConsumer eventConsumer = null;
        HitlServiceSessionMutator sessionMutator = null;
        Set<String> includeToolTags = new LinkedHashSet<>();
        Set<String> includeSkillTags = new LinkedHashSet<>();

        // 先解析参数的名称和可能存在的描述
        Parameter[] parameters = method.getParameters();
        String[] parameterNames = new String[parameters.length];
        String[] parameterDescriptions = new String[parameters.length];
        Set<String> methodUsedParameterSet = new HashSet<>();

        for (int i = 0; i < parameters.length; i++) {
            Parameter parameter = parameters[i];
            parameterNames[i] = parameter.getName();
            AiParam paramAnn = parameter.getAnnotation(AiParam.class);
            if (paramAnn != null) {
                String value = paramAnn.value();
                if (value != null && !value.isEmpty()) {
                    parameterNames[i] = value;
                }
                String description = paramAnn.description();
                if (description != null && !description.isEmpty()) {
                    parameterDescriptions[i] = description;
                }
            }

            String paramName = parameterNames[i];
            Class<?> paramType = parameter.getType();
            Object arg = args[i];
            boolean used = false;
            // 声明类型优先识别（包含 null 参数，声明为扩展类型即视为已消费）
            if (HitlAgent.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    agent = (HitlAgent) arg;
                }
                used = true;
            } else if (HitlAgentContext.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    agentContext = (HitlAgentContext) arg;
                }
                used = true;
            } else if (HitlRequest.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    request = (HitlRequest) arg;
                    if (request.getMessageList() == null) {
                        request.setMessageList(new ArrayList<>());
                    }
                }
                used = true;
            } else if (HitlRuntimeContext.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    hitlRuntimeContext = (HitlRuntimeContext) arg;
                }
                used = true;
            } else if (HitlToolCallApprovalStrategy.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    toolCallApprovalStrategy = (HitlToolCallApprovalStrategy) arg;
                }
                used = true;
            } else if (HitlToolCallInterceptor.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    toolCallInterceptor = (HitlToolCallInterceptor) arg;
                }
                used = true;
            } else if (HitlPromptInjector.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    promptInjector = (HitlPromptInjector) arg;
                }
                used = true;
            } else if (HitlServiceEventConsumer.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    eventConsumer = (HitlServiceEventConsumer) arg;
                }
                used = true;
            } else if (isHitlAgentEventConsumerType(parameter)) {
                if (arg != null) {
                    eventConsumer = toHitlServiceEventConsumer(arg);
                }
                used = true;
            } else if (HitlServiceSessionMutator.class.isAssignableFrom(paramType)) {
                if (arg != null) {
                    sessionMutator = (HitlServiceSessionMutator) arg;
                }
                used = true;
            } else if (Object.class.equals(paramType) && arg != null) {
                // 声明类型为 Object 时，退化为运行时 instanceof 兜底识别
                if (arg instanceof HitlAgent) {
                    agent = (HitlAgent) arg;
                    used = true;
                } else if (arg instanceof HitlAgentContext) {
                    agentContext = (HitlAgentContext) arg;
                    used = true;
                } else if (arg instanceof HitlRequest) {
                    request = (HitlRequest) arg;
                    if (request.getMessageList() == null) {
                        request.setMessageList(new ArrayList<>());
                    }
                    used = true;
                } else if (arg instanceof HitlRuntimeContext) {
                    hitlRuntimeContext = (HitlRuntimeContext) arg;
                    used = true;
                } else if (arg instanceof HitlToolCallApprovalStrategy) {
                    toolCallApprovalStrategy = (HitlToolCallApprovalStrategy) arg;
                    used = true;
                } else if (arg instanceof HitlToolCallInterceptor) {
                    toolCallInterceptor = (HitlToolCallInterceptor) arg;
                    used = true;
                } else if (arg instanceof HitlPromptInjector) {
                    promptInjector = (HitlPromptInjector) arg;
                    used = true;
                } else if (arg instanceof HitlServiceEventConsumer) {
                    eventConsumer = (HitlServiceEventConsumer) arg;
                    used = true;
                } else if (arg instanceof HitlServiceSessionMutator) {
                    sessionMutator = (HitlServiceSessionMutator) arg;
                    used = true;
                }
            }
            if (used) {
                methodUsedParameterSet.add(paramName);
            }
        }

        if (agentContext == null) {
            agentContext = new HitlAgentContext();
        }
        // 参数传入的审批策略/工具拦截器直接覆盖控制面
        if (toolCallApprovalStrategy != null) {
            agentContext.setToolCallApprovalStrategy(toolCallApprovalStrategy);
        }
        if (toolCallInterceptor != null) {
            agentContext.setToolCallInterceptor(toolCallInterceptor);
        }

        // 得到参数名 Map
        Map<String, Object> paramMap = new LinkedHashMap<>();
        for (int i = 0; i < parameterNames.length; i++) {
            paramMap.put(parameterNames[i], i < args.length ? args[i] : null);
        }

        // 类上允许定义一些默认值或者兜底值
        Class<?> declareClass = method.getDeclaringClass();
        AiService serviceAnn = declareClass.getAnnotation(AiService.class);

        // HitlAgent 查找策略，优先以 method 上指定的为准，其次按照 class 类上指定的为准，最后从上下文中选取一个
        if (agent == null) {
            agent = resolveAgent(method, serviceAnn);
        }
        if (agent == null) {
            throw new HitlServiceException("cannot found HitlAgent from context!", null, this, null);
        }

        // 解析基础运行时上下文：优先使用参数传入的 HitlRuntimeContext
        HitlRuntimeContext baseRuntime = hitlRuntimeContext != null ? hitlRuntimeContext : agent.resolveRuntime(null);
        if (baseRuntime == null) {
            baseRuntime = new DefaultHitlRuntimeContext();
        }
        IJsonSerializer jsonSerializer = baseRuntime.jsonSerializer();
        if (jsonSerializer == null) {
            jsonSerializer = new Json2Serializer();
        }

        // 处理方法上的 system 提示词
        AiSystem sysAnn = method.getAnnotation(AiSystem.class);
        if (sysAnn != null) {
            String text = formatPromptText(sysAnn.value(), sysAnn.format(), paramMap, methodUsedParameterSet);
            if (text != null && !text.isEmpty()) {
                request.system(text);
            }
        }

        // 处理方法上的 user 提示词
        AiUser userAnn = method.getAnnotation(AiUser.class);
        if (userAnn != null) {
            String text = formatPromptText(userAnn.value(), userAnn.format(), paramMap, methodUsedParameterSet);
            if (text != null && !text.isEmpty()) {
                request.user(text);
            }
        }

        // 处理 Tools(function-calling) 使用后注册覆盖先注册的Map规则
        // 先注册类上的，再注册方法上的，最后注册被代理的同类中的
        Map<String, ToolRawDefinition> localTools = new LinkedHashMap<>();
        List<AiTools> toolAnnList = new ArrayList<>();
        if (serviceAnn != null) {
            AiTools[] arr = serviceAnn.tools();
            for (AiTools item : arr) {
                if (item == null) {
                    continue;
                }
                toolAnnList.add(item);
            }
        }
        AiTools methodToolsAnn = method.getAnnotation(AiTools.class);
        if (methodToolsAnn != null) {
            toolAnnList.add(methodToolsAnn);
        }
        for (AiTools toolsAnn : toolAnnList) {
            addTags(includeToolTags, toolsAnn.tags());
            collectToolsFromAnn(localTools, toolsAnn);
        }

        Map<String, ToolRawDefinition> selfToolMap = ToolRawHelper.parseTools(resolver, proxy);
        if (selfToolMap != null) {
            localTools.putAll(selfToolMap);
        }

        // 处理 Skills 使用后注册覆盖先注册的Map规则
        // 先注册方法上的，再注册类上的（保证方法级声明优先）
        List<AiSkills> skillList = new ArrayList<>();
        AiSkills methodSkillsAnn = method.getAnnotation(AiSkills.class);
        if (methodSkillsAnn != null) {
            skillList.add(methodSkillsAnn);
        }
        if (serviceAnn != null) {
            AiSkills[] arr = serviceAnn.skills();
            for (AiSkills item : arr) {
                if (item == null) {
                    continue;
                }
                skillList.add(item);
            }
        }
        Boolean enableSkill = null;
        for (AiSkills skillsAnn : skillList) {
            if (enableSkill == null) {
                enableSkill = skillsAnn.enable();
            }
            addTags(includeSkillTags, skillsAnn.tags());
        }

        // 处理参数，参数中未被特殊使用的参数，需要额外加入用户提示词
        StringBuilder parameterBuilder = new StringBuilder();
        for (int i = 0; i < parameters.length; i++) {
            Parameter parameter = parameters[i];
            String paramName = parameterNames[i];
            Object arg = i < args.length ? args[i] : null;

            AiSystem paramSystemAnn = parameter.getAnnotation(AiSystem.class);
            if (paramSystemAnn != null) {
                if (arg != null) {
                    request.system(String.valueOf(arg));
                    continue;
                }
            }

            AiUser paramUserAnn = parameter.getAnnotation(AiUser.class);
            if (paramUserAnn != null) {
                if (arg != null) {
                    request.user(String.valueOf(arg));
                    continue;
                }
            }

            AiTools paramToolAnn = parameter.getAnnotation(AiTools.class);
            if (paramToolAnn != null) {
                addTags(includeToolTags, paramToolAnn.tags());
                if (arg != null) {
                    collectParamTools(localTools, arg);
                    continue;
                }
            }

            if (!methodUsedParameterSet.contains(paramName)) {
                parameterBuilder.append("-------------------------------").append("\n");
                parameterBuilder.append("## arg name: ").append(paramName).append("\n");
                String paramDesc = parameterDescriptions[i];
                if (paramDesc != null && !paramDesc.isEmpty()) {
                    parameterBuilder.append("### arg desc: ").append(paramDesc).append("\n");
                }
                parameterBuilder.append("### arg json value:").append("\n");
                parameterBuilder.append(jsonSerializer.serialize(arg));
            }
        }

        if (parameterBuilder.length() != 0) {
            request.user("\n# arg list\n" + parameterBuilder + "\n");
        }

        if (enableSkill != null) {
            agentContext.setEnableSkills(enableSkill);
        }

        // 总结轮默认自动续跑；审批策略与工具裁剪保持 HitlAgent 默认配置
        if (autoContinueSummary) {
            agentContext.setEnableAutoContinueSummary(true);
        }

        // 返回类型判定
        boolean structOutput = false;
        Class<?> returnType = method.getReturnType();
        if (void.class.equals(returnType)
                || Void.class.equals(returnType)
                || Object.class.equals(returnType)
                || TypeOf.typeOf(returnType, HitlAgentSession.class)
                || TypeOf.typeOf(returnType, HitlStructureResult.class)
                || TypeOf.typeOf(returnType, HitlMessage.class)
                || TypeOf.typeOf(returnType, CharSequence.class)) {
            structOutput = false;
        } else {
            structOutput = true;
        }

        if (structOutput) {
            agentContext.setEnableStructureResult(true);
            agentContext.setStructureResultType(returnType);
        } else {
            agentContext.setEnableStructureResult(false);
            agentContext.setStructureResultType(null);
        }

        // 技能标签过滤包装
        boolean skillsEnabled = agentContext.isEnableSkills();
        SkillsTools baseSkillsTools = baseRuntime.skillsTools();
        SkillsTools filteredSkillsTools = null;
        if (skillsEnabled && baseSkillsTools != null && !includeSkillTags.isEmpty()) {
            filteredSkillsTools = createFilteredSkillsTools(baseSkillsTools, includeSkillTags);
        }
        SkillsTools effectiveSkillsTools = filteredSkillsTools != null ? filteredSkillsTools : baseSkillsTools;

        // 技能/RAG 工具自动补齐：本地与基座均未提供同名工具时补充
        ToolManager baseToolManager = baseRuntime.toolManager();
        List<String> baseToolNames = listBaseToolNames(baseToolManager);
        if (agentContext.isEnableTools()) {
            if (skillsEnabled && effectiveSkillsTools != null) {
                appendMissingTools(localTools, baseToolNames, ToolRawHelper.parseTools(resolver, effectiveSkillsTools));
            }
            RagWorker ragWorker = baseRuntime.ragWorker();
            if (agentContext.isEnableRags() && ragWorker != null) {
                RagTools ragTools = new RagTools(ragWorker);
                appendMissingTools(localTools, baseToolNames, ToolRawHelper.parseTools(resolver, ragTools));
            }
        }

        // 请求级工具管理器
        HitlServiceToolManager requestToolManager = new HitlServiceToolManager(
                baseToolManager,
                localTools,
                jsonSerializer,
                includeToolTags,
                filteredSkillsTools,
                skillsEnabled,
                agentContext
        );

        // 创建会话（手工等价 complete：createSession + append）
        boolean validMessage = hasValidMessage(request);
        HitlRequest initRequest = validMessage ? new HitlRequest() : request;
        HitlAgentSession session = agent.createSession(initRequest, agentContext);

        // 会话级运行时覆盖：请求级工具管理器 + 技能过滤包装
        DelegatingHitlRuntimeContext delegatingRuntime = new DelegatingHitlRuntimeContext(baseRuntime)
                .withToolManager(requestToolManager);
        if (filteredSkillsTools != null) {
            delegatingRuntime.withSkillsTools(filteredSkillsTools);
        }
        session.setRuntimeContext(delegatingRuntime);

        // 额外系统提示词注入器：每轮推理前由上下文注入器回调
        if (promptInjector != null) {
            session.setPromptInjector(promptInjector);
        }
        // 事件订阅：在驱动前挂载，便于调用方观测运行过程
        if (eventConsumer != null) {
            session.onEvent(eventConsumer);
        }
        // 驱动前会话改写：允许调用方在装备完成后、调用 agent 前调整会话
        if (sessionMutator != null) {
            try {
                sessionMutator.mutate(session);
            } catch (HitlServiceException e) {
                throw e;
            } catch (Throwable e) {
                throw new HitlServiceException("HitlServiceSessionMutator failed: " + e.getMessage(), e, session, this, requestToolManager);
            }
        }

        if (validMessage) {
            agent.append(session, request);
        }

        return convertResult(session, returnType, jsonSerializer, requestToolManager);
    }

    /**
     * 判断参数声明类型是否为事件消费者：支持 {@link HitlServiceEventConsumer} 及其子类型，
     * 以及泛型参数为 {@link HitlAgentEvent} 的 {@link Consumer}
     */
    protected boolean isHitlAgentEventConsumerType(Parameter parameter) {
        Class<?> paramType = parameter.getType();
        if (HitlServiceEventConsumer.class.isAssignableFrom(paramType)) {
            return true;
        }
        if (!Consumer.class.isAssignableFrom(paramType)) {
            return false;
        }
        Type genericType = parameter.getParameterizedType();
        if (genericType instanceof ParameterizedType) {
            Type[] actualTypes = ((ParameterizedType) genericType).getActualTypeArguments();
            if (actualTypes != null && actualTypes.length == 1) {
                return HitlAgentEvent.class.equals(actualTypes[0]);
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    protected HitlServiceEventConsumer toHitlServiceEventConsumer(Object arg) {
        if (arg == null) {
            return null;
        }
        if (arg instanceof HitlServiceEventConsumer) {
            return (HitlServiceEventConsumer) arg;
        }
        Consumer<HitlAgentEvent> consumer = (Consumer<HitlAgentEvent>) arg;
        return consumer::accept;
    }

    /**
     * 解析 HitlAgent：按 method -> class 上 {@link AiAgents} 的顺序查找
     */
    protected HitlAgent resolveAgent(Method method, AiService serviceAnn) {
        List<AiAgents> agentList = new ArrayList<>();
        AiAgents methodAgentAnn = method.getAnnotation(AiAgents.class);
        if (methodAgentAnn != null) {
            agentList.add(methodAgentAnn);
        }
        if (serviceAnn != null) {
            AiAgents[] arr = serviceAnn.agent();
            for (AiAgents item : arr) {
                if (item == null) {
                    continue;
                }
                agentList.add(item);
            }
        }
        for (AiAgents agentAnn : agentList) {
            String agentName = agentAnn.value();
            if (agentName != null && !agentName.isEmpty()) {
                Object bean = beanByName(agentName);
                if (bean instanceof HitlAgent) {
                    return (HitlAgent) bean;
                }
            }
            Class<?> hitlClass = agentAnn.clazz();
            if (hitlClass != null) {
                Object bean = beanByType(hitlClass);
                if (bean instanceof HitlAgent) {
                    return (HitlAgent) bean;
                }
            }
        }
        Object bean = beanByType(HitlAgent.class);
        return bean instanceof HitlAgent ? (HitlAgent) bean : null;
    }

    protected String formatPromptText(String[] value, boolean format, Map<String, Object> paramMap, Set<String> usedParameterSet) {
        if (value == null || value.length == 0) {
            return null;
        }
        String text = String.join("\n", value);
        if (format) {
            text = RegexUtil.regexFindAndReplace(text, "\\$\\{\\s*[^}]+\\s*\\}", v -> {
                v = v.substring(2, v.length() - 1).trim();
                usedParameterSet.add(v);
                Object val = Visitor.visit(v, paramMap);
                if (val == null) {
                    return "";
                }
                return String.valueOf(val);
            });
        }
        return text;
    }

    protected void addTags(Set<String> target, String[] tags) {
        if (tags == null || tags.length == 0) {
            return;
        }
        for (String tag : tags) {
            if (tag != null && !tag.isEmpty()) {
                target.add(tag);
            }
        }
    }

    protected void collectToolsFromAnn(Map<String, ToolRawDefinition> target, AiTools toolsAnn) {
        String[] value = toolsAnn.value();
        if (value != null) {
            for (String name : value) {
                if (name == null || name.isEmpty()) {
                    continue;
                }
                Object bean = beanByName(name);
                if (bean == null) {
                    continue;
                }
                try {
                    Map<String, ToolRawDefinition> map = ToolRawHelper.parseTools(resolver, bean);
                    if (map != null) {
                        target.putAll(map);
                    }
                } catch (Exception e) {
                    // ignore
                }
            }
        }
        Class<?>[] classes = toolsAnn.classes();
        if (classes != null) {
            for (Class<?> clazz : classes) {
                if (clazz == null || Object.class.equals(clazz)) {
                    continue;
                }
                Object bean = beanByType(clazz);
                if (bean == null) {
                    try {
                        bean = clazz.newInstance();
                    } catch (Exception e) {
                        // ignore
                    }
                }
                if (bean == null) {
                    continue;
                }
                try {
                    Map<String, ToolRawDefinition> map = ToolRawHelper.parseTools(resolver, bean);
                    if (map != null) {
                        target.putAll(map);
                    }
                } catch (Exception e) {
                    // ignore
                }
            }
        }
    }

    protected void collectParamTools(Map<String, ToolRawDefinition> target, Object bean) {
        if (bean instanceof Iterable) {
            Iterable<?> list = (Iterable<?>) bean;
            for (Object item : list) {
                collectParamToolItem(target, item);
            }
        } else if (bean.getClass().isArray()) {
            int len = Array.getLength(bean);
            for (int j = 0; j < len; j++) {
                collectParamToolItem(target, Array.get(bean, j));
            }
        } else {
            collectParamToolItem(target, bean);
        }
    }

    protected void collectParamToolItem(Map<String, ToolRawDefinition> target, Object item) {
        if (item == null) {
            return;
        }
        if (item instanceof CharSequence) {
            String name = String.valueOf(item);
            Object bean = beanByName(name);
            if (bean == null) {
                return;
            }
            try {
                Map<String, ToolRawDefinition> map = ToolRawHelper.parseTools(resolver, bean);
                if (map != null) {
                    target.putAll(map);
                }
            } catch (Exception e) {
                // ignore
            }
        } else if (item instanceof Class) {
            Class<?> clazz = (Class<?>) item;
            Object bean = beanByType(clazz);
            if (bean == null) {
                return;
            }
            try {
                Map<String, ToolRawDefinition> map = ToolRawHelper.parseTools(resolver, bean);
                if (map != null) {
                    target.putAll(map);
                }
            } catch (Exception e) {
                // ignore
            }
        } else {
            Map<String, ToolRawDefinition> map = ToolRawHelper.parseTools(resolver, item);
            if (map != null) {
                target.putAll(map);
            }
        }
    }

    protected Object beanByName(String name) {
        if (context == null || name == null || name.isEmpty()) {
            return null;
        }
        try {
            return context.getBean(name);
        } catch (Exception e) {
            return null;
        }
    }

    protected Object beanByType(Class<?> clazz) {
        if (context == null || clazz == null) {
            return null;
        }
        try {
            return context.getBean(clazz);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 按技能标签过滤生成新的 SkillsTools（复用原 context 与 skillDefinitionSupplier）
     */
    protected SkillsTools createFilteredSkillsTools(SkillsTools base, Set<String> includeSkillTags) {
        SkillsTools ret = new SkillsTools();
        ret.setContext(base.getContext());
        Supplier<Map<String, SkillDefinition>> baseSupplier = base.getSkillDefinitionSupplier();
        ret.setSkillDefinitionSupplier(() -> {
            Map<String, SkillDefinition> res = new LinkedHashMap<>();
            if (baseSupplier == null) {
                return res;
            }
            Map<String, SkillDefinition> map = baseSupplier.get();
            if (map == null) {
                return res;
            }
            for (Map.Entry<String, SkillDefinition> entry : map.entrySet()) {
                SkillDefinition def = entry.getValue();
                if (def != null && HitlServiceToolManager.hasAnyTagsFilter(def.getTags(), includeSkillTags)) {
                    res.put(entry.getKey(), def);
                }
            }
            return res;
        });
        return ret;
    }

    protected List<String> listBaseToolNames(ToolManager baseToolManager) {
        List<String> names = new ArrayList<>();
        if (baseToolManager == null) {
            return names;
        }
        try {
            List<ToolDefinition> list = baseToolManager.listTools();
            if (list != null) {
                for (ToolDefinition item : list) {
                    if (item != null && item.getName() != null) {
                        names.add(item.getName());
                    }
                }
            }
        } catch (Throwable e) {
            // ignore
        }
        return names;
    }

    protected void appendMissingTools(Map<String, ToolRawDefinition> localTools,
                                      List<String> baseToolNames,
                                      Map<String, ToolRawDefinition> extraTools) {
        if (extraTools == null || extraTools.isEmpty()) {
            return;
        }
        for (Map.Entry<String, ToolRawDefinition> entry : extraTools.entrySet()) {
            String name = entry.getKey();
            if (name == null || name.isEmpty() || entry.getValue() == null) {
                continue;
            }
            if (containsToolName(localTools.keySet(), name)) {
                continue;
            }
            if (containsToolName(baseToolNames, name)) {
                continue;
            }
            localTools.put(name, entry.getValue());
        }
    }

    protected static boolean containsToolName(Collection<String> names, String name) {
        if (names == null || name == null || name.isEmpty()) {
            return false;
        }
        for (String item : names) {
            if (item == null) {
                continue;
            }
            if (item.equals(name) || item.endsWith(name)) {
                return true;
            }
        }
        return false;
    }

    protected static boolean hasValidMessage(HitlRequest request) {
        if (request == null || request.getMessageList() == null) {
            return false;
        }
        for (HitlMessage item : request.getMessageList()) {
            if (item != null) {
                return true;
            }
        }
        return false;
    }

    protected Object convertResult(HitlAgentSession session, Class<?> returnType, IJsonSerializer jsonSerializer, HitlServiceToolManager toolManager) {
        String runStatus = session.getRunStatus();
        if (HitlAgentSession.RunStatus.error.equals(runStatus)) {
            throw new HitlServiceException("HitlAgent run error: " + session.getErrorMessage(), session, this, toolManager);
        }
        // 审批默认暂停：声明式服务无人工审批回调通道，直接抛出异常
        if (HitlAgentSession.RunStatus.approval.equals(runStatus)) {
            throw new HitlServiceException("HitlAgent paused at tool approval, unsupported in declarative service!", session, this, toolManager);
        }
        // 总结轮默认自动续跑；若关闭自动续跑后暂停在 summary_done，则抛出异常
        if (HitlAgentSession.RunStatus.summary_done.equals(runStatus)) {
            throw new HitlServiceException("HitlAgent paused at summary_done, unsupported in declarative service!", session, this, toolManager);
        }
        if (HitlAgentSession.RunStatus.interrupted.equals(runStatus)) {
            throw new HitlServiceException("HitlAgent interrupted before finish!", session, this, toolManager);
        }
        if (HitlAgentSession.RunStatus.limited.equals(runStatus)) {
            throw new HitlServiceException("HitlAgent limited before finish!", session, this, toolManager);
        }

        if (void.class.equals(returnType) || Void.class.equals(returnType)) {
            return null;
        }
        if (Object.class.equals(returnType)
                || TypeOf.typeOf(returnType, HitlAgentSession.class)) {
            return session;
        }
        if (TypeOf.typeOf(returnType, HitlStructureResult.class)) {
            return session.structureResult();
        }
        if (TypeOf.typeOf(returnType, HitlMessage.class)) {
            return session.last();
        }
        if (TypeOf.typeOf(returnType, CharSequence.class)) {
            HitlMessage last = session.last();
            if (last == null) {
                return null;
            }
            return last.toAiMessage() == null ? null : last.toAiMessage().text();
        }

        // 结构化输出结果
        HitlStructureResult result = session.structureResult();
        if (result == null) {
            throw new HitlServiceException("HitlAgent did not produce structure result for return type: " + returnType, session, this, toolManager);
        }
        Object data = result.getData();
        if (data == null) {
            if (!result.isSuccess() && result.getMessage() != null && !result.getMessage().isEmpty()) {
                throw new HitlServiceException("HitlAgent structure result failed: " + result.getMessage(), session, this, toolManager);
            }
            return null;
        }
        if (TypeOf.instanceOf(data, returnType)) {
            return data;
        }
        try {
            String json = jsonSerializer.serialize(data);
            return jsonSerializer.deserialize(json, returnType);
        } catch (Throwable e) {
            throw new HitlServiceException("HitlAgent structure result convert failed for return type: " + returnType, e, session, this, toolManager);
        }
    }

}
