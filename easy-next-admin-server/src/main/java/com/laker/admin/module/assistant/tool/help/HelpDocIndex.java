package com.laker.admin.module.assistant.tool.help;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 最小 RAG 检索：启动时把 {@code classpath:assistant/help/*.md} 按“## 小节”切块，查询时按关键词重叠打分。
 *
 * <p>分词规则：英文/数字取完整单词，中文取相邻两字（bigram），“怎么请假”→ [怎么, 么请, 请假]。
 * 不依赖向量库，换成 Embedding 检索时只需替换 {@link #search} 的实现。</p>
 */
@Component
public class HelpDocIndex {
    static final String LOCATION = "classpath*:assistant/help/*.md";
    static final int DEFAULT_TOP_K = 3;
    static final int MAX_TOP_K = 5;
    private static final int MIN_SCORE = 2;
    /** 高频但无检索价值的中文 bigram。 */
    private static final Set<String> STOP_WORDS = Set.of(
            "怎么", "如何", "什么", "一下", "可以", "请问", "我要", "我想", "需要", "哪里", "是否", "这个", "那个");

    /** 一个检索块：doc=文档标题，section=小节标题。 */
    public record Chunk(String doc, String section, String content) {
    }

    public record Hit(Chunk chunk, int score) {
    }

    private final List<Chunk> chunks;

    public HelpDocIndex() {
        this(load());
    }

    HelpDocIndex(List<Chunk> chunks) {
        this.chunks = List.copyOf(chunks);
    }

    /** 返回得分最高的若干块。标题命中一个词 +3，正文命中一个词 +1。 */
    public List<Hit> search(String query) {
        return search(query, DEFAULT_TOP_K);
    }

    /** @param topK 返回条数，限制在 1~5 */
    public List<Hit> search(String query, int topK) {
        Set<String> terms = tokenize(query);
        if (terms.isEmpty()) {
            return List.of();
        }
        return chunks.stream()
                .map(chunk -> new Hit(chunk, score(chunk, terms)))
                .filter(hit -> hit.score() >= MIN_SCORE)
                .sorted(Comparator.comparingInt(Hit::score).reversed())
                .limit(Math.max(1, Math.min(topK, MAX_TOP_K)))
                .toList();
    }

    private static int score(Chunk chunk, Set<String> terms) {
        String title = (chunk.doc() + " " + chunk.section()).toLowerCase(Locale.ROOT);
        String content = chunk.content().toLowerCase(Locale.ROOT);
        int score = 0;
        for (String term : terms) {
            score += title.contains(term) ? 3 : 0;
            score += content.contains(term) ? 1 : 0;
        }
        return score;
    }

    static Set<String> tokenize(String text) {
        Set<String> terms = new LinkedHashSet<>();
        if (text == null) {
            return terms;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder word = new StringBuilder();
        char previousCjk = 0;
        for (char c : (lower + " ").toCharArray()) {
            if (Character.isLetterOrDigit(c) && c < 128) {
                word.append(c);
                previousCjk = 0;
                continue;
            }
            if (word.length() >= 2) {
                terms.add(word.toString());
            }
            word.setLength(0);
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                if (previousCjk != 0) {
                    terms.add("" + previousCjk + c);
                }
                previousCjk = c;
            } else {
                previousCjk = 0;
            }
        }
        terms.removeAll(STOP_WORDS);
        return terms;
    }

    /** 解析 Markdown：第一行 “# ” 是文档标题，“## ” 开始一个新块。 */
    static List<Chunk> parse(String markdown, String fallbackTitle) {
        List<Chunk> result = new ArrayList<>();
        String doc = fallbackTitle;
        String section = "概述";
        StringBuilder body = new StringBuilder();
        for (String line : markdown.split("\\R")) {
            if (line.startsWith("# ")) {
                doc = line.substring(2).trim();
            } else if (line.startsWith("## ")) {
                addChunk(result, doc, section, body);
                section = line.substring(3).trim();
            } else {
                body.append(line).append('\n');
            }
        }
        addChunk(result, doc, section, body);
        return result;
    }

    private static void addChunk(List<Chunk> result, String doc, String section, StringBuilder body) {
        String content = body.toString().trim();
        if (!content.isEmpty()) {
            result.add(new Chunk(doc, section, content));
        }
        body.setLength(0);
    }

    private static List<Chunk> load() {
        try {
            List<Chunk> chunks = new ArrayList<>();
            for (Resource resource : new PathMatchingResourcePatternResolver().getResources(LOCATION)) {
                String markdown = resource.getContentAsString(StandardCharsets.UTF_8);
                chunks.addAll(parse(markdown, String.valueOf(resource.getFilename()).replace(".md", "")));
            }
            return chunks;
        } catch (IOException e) {
            throw new UncheckedIOException("加载帮助文档失败", e);
        }
    }
}
