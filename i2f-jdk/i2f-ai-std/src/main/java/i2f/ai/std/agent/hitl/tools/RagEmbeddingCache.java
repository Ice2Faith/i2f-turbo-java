package i2f.ai.std.agent.hitl.tools;

import i2f.ai.std.rag.RagEmbedding;
import i2f.ai.std.rag.RagEmbeddingModel;
import i2f.io.stream.StreamUtil;
import i2f.lru.LruMap;
import i2f.serialize.std.str.json.IJsonSerializer;
import i2f.serialize.str.json.impl.Json2Serializer;
import i2f.std.consts.StdConst;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Embedding 缓存
 * <p>
 * 适用于数量固定、增量有限的文本 embedding 缓存（如工具、技能等不频繁变化且总数有限的条目），
 * 通过 {@link #run()} 开启后台定时落盘线程，进程重启后可从本地文件恢复缓存，避免重复 embedding 开销，
 * 在使用按量计费的远程 embedding 服务时可有效降低成本。
 * 缓存条目按 {@code content} 索引，底层容量为 8192 的 LRU 映射。
 *
 * @author Ice2Faith
 * @date 2026/11/13 9:45
 * @desc 固定少量数据的 embedding 本地缓存
 */
@Data
public class RagEmbeddingCache {
    /**
     * 进程级共享缓存单例（懒创建，使用 {@link #sharedEmbeddingCache()} 获取）
     */
    protected static volatile RagEmbeddingCache SHARED_EMBEDDING_CACHE;

    /**
     * 缓存类型，同时作为落盘文件名（{@code {type}.json}）
     */
    protected final String type;

    /**
     * 本地缓存持久化文件，位于 {@code runtime-tmp/embedding-cache/{type}.json}
     */
    protected final File saveFile;

    /**
     * 内存缓存：content 到 embedding 的 LRU 映射（容量 8192）
     */
    protected final LruMap<String, RagEmbedding> cache = new LruMap<>(8192);

    /**
     * 缓存序列化器
     */
    protected IJsonSerializer jsonSerializer = new Json2Serializer();

    /**
     * 是否已启动后台刷盘线程，保证 {@link #run()} 幂等
     */
    protected final AtomicBoolean hasRun = new AtomicBoolean(false);

    /**
     * 创建指定类型的 embedding 缓存
     *
     * @param type 缓存类型，同时作为落盘文件名
     */
    public RagEmbeddingCache(String type) {
        this.type = type;
        this.saveFile = new File(StdConst.RUNTIME_TMP_DIR + "/embedding-cache/" + type + ".json");
    }

    /**
     * 获取进程级共享 embedding 缓存单例（懒创建）：首次创建时加载本地缓存并启动后台刷盘线程（每 30 秒落盘一次）
     */
    public static RagEmbeddingCache sharedEmbeddingCache() {
        RagEmbeddingCache cache = SHARED_EMBEDDING_CACHE;
        if (cache != null) {
            return cache;
        }
        synchronized (RagEmbeddingCache.class) {
            cache = SHARED_EMBEDDING_CACHE;
            if (cache == null) {
                cache = new RagEmbeddingCache("dynamic-recommend");
                try {
                    cache.load();
                } catch (Exception e) {
                    // 加载本地缓存失败不影响推理流程
                }
                // 共享嵌入缓存，启用刷盘线程，最大化复用，减小开销
                cache.run();
                SHARED_EMBEDDING_CACHE = cache;
            }
            return cache;
        }
    }


    /**
     * embedding 缓存落盘数据结构
     */
    @Data
    @NoArgsConstructor
    public static class EmbeddingPojo {
        /**
         * 缓存的 embedding 条目列表
         */
        protected List<RagEmbedding> list;
    }

    /**
     * 将当前缓存内容序列化写入本地文件（目录不存在时自动创建）
     *
     * @throws IOException 写入文件失败
     */
    public void store() throws IOException {
        File parentFile = new File(this.saveFile.getAbsolutePath()).getParentFile();
        if (!parentFile.exists()) {
            parentFile.mkdirs();
        }

        EmbeddingPojo pojo = new EmbeddingPojo();
        pojo.setList(new ArrayList<>(cache.values()));

        String json = jsonSerializer.serialize(pojo);
        StreamUtil.writeString(json, saveFile);
    }

    /**
     * 从本地文件加载缓存到内存（文件不存在时直接返回；目录不存在时自动创建）
     *
     * @throws IOException 读取文件或反序列化失败
     */
    public void load() throws IOException {
        File parentFile = new File(this.saveFile.getAbsolutePath()).getParentFile();
        if (!parentFile.exists()) {
            parentFile.mkdirs();
        }
        if (!saveFile.isFile()) {
            return;
        }
        String json = StreamUtil.readString(saveFile);
        EmbeddingPojo pojo = (EmbeddingPojo) jsonSerializer.deserialize(json, EmbeddingPojo.class);

        List<RagEmbedding> list = pojo.getList();
        for (RagEmbedding item : list) {
            cache.put(item.getContent(), item);
        }
    }

    /**
     * 启动后台刷盘：先加载本地缓存，再开启守护线程每 30 秒落盘一次（重复调用幂等）
     *
     * @return 当前缓存实例
     */
    public RagEmbeddingCache run() {
        if (hasRun.getAndSet(true)) {
            return this;
        }
        try {
            load();
        } catch (Exception e) {
            e.printStackTrace();
        }
        Thread thread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    store();
                } catch (IOException e) {
                    e.printStackTrace();
                }
                try {
                    Thread.sleep(30 * 1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        });
        thread.setDaemon(true);
        thread.setName("embedding-cache-flusher");
        thread.start();
        return this;
    }

    /**
     * 获取指定文本的 embedding：缓存命中时直接返回，未命中时调用模型计算并写入缓存
     *
     * @param model embedding 模型，仅在缓存未命中时调用
     * @param text  待计算 embedding 的文本
     * @return 文本对应的 embedding
     */
    public RagEmbedding embed(RagEmbeddingModel model, String text) {
        RagEmbedding embedding = cache.get(text);
        if (embedding != null) {
            return embedding;
        }
        embedding = model.embed(text);
        cache.put(text, embedding);
        return embedding;
    }
}
