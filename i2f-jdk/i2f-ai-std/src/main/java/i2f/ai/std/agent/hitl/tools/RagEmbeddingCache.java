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
 * @author Ice2Faith
 * @date 2026/11/13 9:45
 * @desc 适用于固定的，少量的数据进行缓存的 embedding 缓存
 * 使用场景，在一个工程中，针对 工具、技能 等不频繁变化或总数总是有限的进行 embedding 使用
 * 建议开始自动保存的线程，以方便在进程重启后，也能享受到从文件恢复缓存的能力
 * 从而避免进程重启之后，就需要重新 embedding 的开销
 * 特别 embedding 是使用的付费计量的开放接口时，将会有效降低 embedding 的成本
 */
@Data
public class RagEmbeddingCache {
    protected static volatile RagEmbeddingCache SHARED_EMBEDDING_CACHE;

    protected final String type;
    protected final File saveFile;
    protected final LruMap<String, RagEmbedding> cache = new LruMap<>(8192);
    protected IJsonSerializer jsonSerializer = new Json2Serializer();
    protected final AtomicBoolean hasRun = new AtomicBoolean(false);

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


    @Data
    @NoArgsConstructor
    public static class EmbeddingPojo {
        protected List<RagEmbedding> list;
    }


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
