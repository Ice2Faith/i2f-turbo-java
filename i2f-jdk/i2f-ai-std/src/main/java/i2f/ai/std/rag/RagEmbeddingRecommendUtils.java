package i2f.ai.std.rag;

import i2f.ai.std.rag.impl.InMemoryRagEmbeddingStore;
import i2f.ai.std.skill.SkillDefinition;
import i2f.ai.std.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Ice2Faith
 * @date 2026/12/22 14:36
 * @desc
 */
public class RagEmbeddingRecommendUtils {
    public static List<ToolDefinition> recommendTools(String query,
                                                      List<ToolDefinition> tools,
                                                      int topK,
                                                      RagEmbeddingModel embeddingModel,
                                                      RagEmbeddingCache embeddingCache
    ) {
        List<ToolDefinition> ret = new ArrayList<>();
        if (query == null || query.isEmpty()) {
            return ret;
        }
        if (tools == null || tools.isEmpty()) {
            return ret;
        }
        if (topK <= 0) {
            topK = 3;
        }
        if (embeddingModel == null) {
            return ret;
        }
        if (embeddingCache == null) {
            embeddingCache = RagEmbeddingCache.sharedEmbeddingCache();
        }

        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();
        Map<String, ToolDefinition> toolMap = new HashMap<>();
        for (ToolDefinition tool : tools) {
            if (tool == null) {
                continue;
            }
            List<String> tags = new ArrayList<>();
            if (tool.getTags() != null) {
                tags.addAll(tool.getTags());
            }
            String text = tool.getName() + " (" + tags + ")  | " + tool.getDescription();
            RagEmbedding embedding = embeddingCache.embed(embeddingModel, text);
            store.store(embedding);
            toolMap.put(embedding.getId(), tool);
        }

        RagEmbedding embedding = embeddingModel.embed(query);
        List<RagEmbedding> list = store.similar(embedding, topK);
        for (RagEmbedding item : list) {
            ToolDefinition def = toolMap.get(item.getId());
            if (def == null) {
                continue;
            }
            ret.add(def);
        }

        return ret;
    }

    public static List<SkillDefinition> recommendSkills(String query,
                                                        List<SkillDefinition> skills,
                                                        int topK,
                                                        RagEmbeddingModel embeddingModel,
                                                        RagEmbeddingCache embeddingCache) {
        List<SkillDefinition> ret = new ArrayList<>();
        if (query == null || query.isEmpty()) {
            return ret;
        }
        if (skills == null || skills.isEmpty()) {
            return ret;
        }
        if (topK <= 0) {
            topK = 3;
        }
        if (embeddingModel == null) {
            return ret;
        }
        if (embeddingCache == null) {
            embeddingCache = RagEmbeddingCache.sharedEmbeddingCache();
        }


        InMemoryRagEmbeddingStore store = new InMemoryRagEmbeddingStore();
        Map<String, SkillDefinition> skillMap = new HashMap<>();
        for (SkillDefinition skill : skills) {
            if (skill == null) {
                continue;
            }
            List<String> tags = new ArrayList<>();
            if (skill.getTags() != null) {
                tags.addAll(skill.getTags());
            }
            String text = skill.getName() + " (" + tags + ") " + " | " + skill.getDescription();
            RagEmbedding embedding = embeddingCache.embed(embeddingModel, text);
            store.store(embedding);
            skillMap.put(embedding.getId(), skill);
        }

        RagEmbedding embedding = embeddingModel.embed(query);
        List<RagEmbedding> list = store.similar(embedding, topK);
        for (RagEmbedding item : list) {
            SkillDefinition def = skillMap.get(item.getId());
            if (def == null) {
                continue;
            }

            ret.add(def);
        }

        return ret;
    }
}
