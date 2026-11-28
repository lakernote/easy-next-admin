package com.laker.admin.module.assistant.tool;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolSpecTest {
    private final ToolSpec spec = new ToolSpec("demo", "演示", "", List.of(
            ToolSpec.Param.required("title", "标题", "string", "标题"),
            ToolSpec.Param.optional("level", "级别", "string", "级别").withDefault("NORMAL"),
            ToolSpec.Param.optional("remark", "备注", "string", "备注")));

    @Test
    void schemaIsStrictAndNullableAndTagsRequiredOptionalInDescription() {
        Map<String, Object> schema = spec.jsonSchema();
        Map<?, ?> properties = (Map<?, ?>) schema.get("properties");

        assertThat(schema).containsEntry("required", List.of("title", "level", "remark"))
                .containsEntry("additionalProperties", false);
        Map<?, ?> title = (Map<?, ?>) properties.get("title");
        assertThat(title.get("type")).isEqualTo(List.of("string", "null"));
        assertThat(title.get("description")).isEqualTo("【必填】标题");
        assertThat(((Map<?, ?>) properties.get("level")).get("description")).isEqualTo("【选填，默认 NORMAL】级别");
        assertThat(((Map<?, ?>) properties.get("remark")).get("description")).isEqualTo("【选填】备注");
    }

    @Test
    void enumAllowsNull() {
        ToolSpec withEnum = new ToolSpec("demo", "演示", "", List.of(ToolSpec.Param.required("type", "类型", "string", "")
                .withOptions(List.of(new ToolSpec.Option("A", "甲")))));
        Map<?, ?> field = (Map<?, ?>) ((Map<?, ?>) withEnum.jsonSchema().get("properties")).get("type");

        assertThat(field.get("enum")).isEqualTo(java.util.Arrays.asList("A", null));
    }

    @Test
    void splitsMissingRequiredFromUnfilledOptional() {
        Map<String, Object> args = spec.withDefaults(Map.of("remark", " "));

        assertThat(args).containsEntry("level", "NORMAL");
        assertThat(spec.missing(args)).extracting(ToolSpec.Param::name).containsExactly("title");
        assertThat(spec.unfilledOptional(args)).extracting(ToolSpec.Param::name).containsExactly("remark");
    }

    @Test
    void requiredParamCannotHaveDefault() {
        assertThatThrownBy(() -> ToolSpec.Param.required("x", "x", "string", "").withDefault("a"))
                .isInstanceOf(IllegalStateException.class);
    }
}
