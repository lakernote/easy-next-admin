package com.laker.admin.module.assistant.tool;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tool 说明书：模型看到的名字、描述和参数 JSON Schema 都从这里生成。
 *
 * @param name        函数名，只能用字母、数字、下划线，例如 {@code leave_apply}
 * @param title       中文名，用于进度提示和确认卡片
 * @param description 给模型看：做什么、什么时候用 / 不用、结果怎么用（Tool 专属规则都写这里，不写进 System Prompt）
 */
public record ToolSpec(String name, String title, String description, List<Param> params) {

    public ToolSpec {
        params = params == null ? List.of() : List.copyOf(params);
    }

    /**
     * 一个参数。
     * <ul>
     *   <li>必填（required）：缺了就暂停，让用户补充（读、写 Tool 一致）。</li>
     *   <li>选填（optional）：从不追问；没给值时用 {@code defaultValue}（可为 null，表示由 Tool 自行处理）。</li>
     *   <li>{@code options} 非空时就是枚举：模型只能选其中的 value，卡片上渲染成可点选项。</li>
     * </ul>
     *
     * @param type JSON Schema 类型：string / integer / number / boolean / array（元素为 string）
     */
    public record Param(String name, String label, String type, String description,
                        boolean required, List<Option> options, Object defaultValue) {
        public Param {
            options = options == null ? List.of() : List.copyOf(options);
        }

        public static Param required(String name, String label, String type, String description) {
            return new Param(name, label, type, description, true, List.of(), null);
        }

        public static Param optional(String name, String label, String type, String description) {
            return new Param(name, label, type, description, false, List.of(), null);
        }

        public Param withOptions(List<Option> options) {
            return new Param(name, label, type, description, required, options, defaultValue);
        }

        /** 选填参数的默认值，会写进参数描述（“【选填，默认 3】”），由 {@link ToolSpec#withDefaults} 补上。 */
        public Param withDefault(Object defaultValue) {
            if (required) {
                throw new IllegalStateException("必填参数不能有默认值: " + name);
            }
            return new Param(name, label, type, description, false, options, defaultValue);
        }

        /** 枚举 value 转中文 label，非枚举原样返回。 */
        public String display(Object value) {
            String text = value == null ? "" : String.valueOf(value);
            return options.stream().filter(o -> o.value().equals(text)).map(Option::label).findFirst().orElse(text);
        }
    }

    public record Option(String value, String label) {
    }

    public ToolSpec withDescriptionPrefix(String prefix) {
        return new ToolSpec(name, title, prefix + description, params);
    }

    /** 补上选填参数的默认值（用户/模型给了值的不覆盖）。 */
    public Map<String, Object> withDefaults(Map<String, Object> args) {
        Map<String, Object> filled = new LinkedHashMap<>(args);
        params.stream()
                .filter(p -> p.defaultValue() != null && isBlank(filled.get(p.name())))
                .forEach(p -> filled.put(p.name(), p.defaultValue()));
        return filled;
    }

    /** 必填但没给值（null、空串、空数组）的参数：需要用户补充。 */
    public List<Param> missing(Map<String, Object> args) {
        return unfilled(args, true);
    }

    /** 选填且没给值的参数：不追问，只在卡片上提示“可补充”。 */
    public List<Param> unfilledOptional(Map<String, Object> args) {
        return unfilled(args, false);
    }

    private List<Param> unfilled(Map<String, Object> args, boolean required) {
        return params.stream().filter(p -> p.required() == required).filter(p -> isBlank(args.get(p.name()))).toList();
    }

    /**
     * 生成 OpenAI function.parameters 使用的 JSON Schema，满足 strict 模式要求：
     * 所有参数都列入 required、类型都可为 null、additionalProperties=false。
     * 模型不知道的值传 null；“必填 / 选填”是业务语义，写在描述里，由代码判断（{@link #missing}）。
     */
    public Map<String, Object> jsonSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (Param p : params) {
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("type", List.of(p.type(), "null"));
            if ("array".equals(p.type())) {
                field.put("items", Map.of("type", "string"));
            }
            field.put("description", tag(p) + p.description());
            if (!p.options().isEmpty()) {
                List<Object> values = new ArrayList<>(p.options().stream().map(Option::value).toList());
                values.add(null);
                field.put("enum", values);
            }
            properties.put(p.name(), field);
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", params.stream().map(Param::name).toList());
        schema.put("additionalProperties", false);
        return schema;
    }

    private static String tag(Param p) {
        if (p.required()) {
            return "【必填】";
        }
        return p.defaultValue() == null ? "【选填】" : "【选填，默认 " + p.defaultValue() + "】";
    }

    private static boolean isBlank(Object value) {
        return value == null
                || (value instanceof String s && s.isBlank())
                || (value instanceof Collection<?> c && c.isEmpty());
    }
}
