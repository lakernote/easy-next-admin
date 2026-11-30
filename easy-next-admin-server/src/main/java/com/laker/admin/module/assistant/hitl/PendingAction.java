package com.laker.admin.module.assistant.hitl;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.laker.admin.module.assistant.tool.ToolSpec;
import com.laker.admin.module.assistant.tool.WriteTool;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Human in the Loop 的唯一抽象：一张等用户处理的卡片，Agent Loop 在此暂停（状态 WAITING）。
 * 保存在 {@code ai_conversation.pending_action_json}，每个会话最多一张。
 *
 * <p>不分类型，卡片能做什么由字段组合决定，前端统一渲染成「问题 + 选项 + 自定义输入 + 按钮」：</p>
 * <pre>
 *              来源                         options   missing   fields   confirmable
 * 选择题       模型调用 ask_user_choice      有         -         -        否
 * 补参数       Tool 缺必填参数              枚举值     有        已填的    否
 * 确认         写 Tool prepare 通过          -         -         预览     是（按钮直接调后端，不经过模型）
 * </pre>
 * 选项和自定义输入都作为下一条普通消息发给模型；若卡片属于某个 Tool，模型再次调用它时参数在 {@code args} 上合并，
 * 生成新版卡片（新 id，{@code changed} 标出改动字段），旧卡片随之失效。
 *
 * @param question 要用户做什么：选择题是模型的问题，其余由系统固定生成（模型不能改写）
 * @param tool     卡片所属 Tool；选择题为 null
 * @param write    是否写 Tool 的草稿：写草稿保留到确认 / 取消 / 过期，其余卡片下一轮回答后即清除
 * @param args     Tool 参数（含默认值）：补充 / 修改时在它上面合并；确认时原样交给 commit
 * @param missing  缺的必填参数名
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record PendingAction(String id, String title, String question,
                            String tool, boolean write, Map<String, Object> args, List<String> missing,
                            List<WriteTool.Field> fields, List<String> changed,
                            List<String> options, boolean multiple,
                            LocalDateTime expiresAt) {

    /** 有效期。 */
    public static final int EXPIRE_MINUTES = 30;

    public PendingAction {
        args = args == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(args));
        missing = missing == null ? List.of() : List.copyOf(missing);
        fields = fields == null ? List.of() : List.copyOf(fields);
        changed = changed == null ? List.of() : List.copyOf(changed);
        options = options == null ? List.of() : List.copyOf(options);
    }

    /** Tool 缺必填参数：展示已拿到的参数；第一个可枚举的缺项直接给出选项。 */
    public static PendingAction needInput(ToolSpec spec, boolean write, Map<String, Object> args, LocalDateTime now) {
        List<ToolSpec.Param> missing = spec.missing(args);
        List<WriteTool.Field> fields = spec.params().stream()
                .filter(p -> args.get(p.name()) != null)
                .map(p -> new WriteTool.Field(p.label(), p.display(args.get(p.name()))))
                .toList();
        List<String> options = missing.stream().filter(p -> !p.options().isEmpty()).findFirst()
                .map(p -> p.options().stream().map(ToolSpec.Option::label).toList())
                .orElse(List.of());
        String question = "「" + spec.title() + "」还需要补充："
                + missing.stream().map(ToolSpec.Param::label).collect(Collectors.joining("、")) + "。";
        return new PendingAction(newId(), spec.title(), question, spec.name(), write, args,
                missing.stream().map(ToolSpec.Param::name).toList(), fields, List.of(), options, false,
                now.plusMinutes(EXPIRE_MINUTES));
    }

    /** 写 Tool 参数齐全、prepare 通过，等待确认。 */
    public static PendingAction needConfirm(ToolSpec spec, Map<String, Object> args, List<WriteTool.Field> fields,
                                            LocalDateTime now) {
        String question = "已生成「" + spec.title() + "」草稿，请核对后点击“确认”，确认前不会提交。";
        return new PendingAction(newId(), spec.title(), question, spec.name(), true, args, List.of(), fields,
                List.of(), List.of(), false, now.plusMinutes(EXPIRE_MINUTES));
    }

    /** 模型发起的选择题。 */
    public static PendingAction ask(String question, List<String> options, boolean multiple, LocalDateTime now) {
        return new PendingAction(newId(), "请选择", question, null, false, Map.of(), List.of(), List.of(),
                List.of(), options, multiple, now.plusMinutes(EXPIRE_MINUTES));
    }

    /** 作为 previous 的新版本：标出新增或值变化的字段。不是同一个 Tool 时原样返回。 */
    public PendingAction revisionOf(PendingAction previous) {
        if (previous == null || tool == null || !tool.equals(previous.tool())) {
            return this;
        }
        Map<String, String> before = previous.fields().stream()
                .collect(Collectors.toMap(WriteTool.Field::label, WriteTool.Field::value, (a, b) -> a));
        List<String> diff = fields.stream()
                .filter(f -> !Objects.equals(f.value(), before.get(f.label())))
                .map(WriteTool.Field::label)
                .toList();
        return new PendingAction(id, title, question, tool, write, args, missing, fields, diff, options, multiple,
                expiresAt);
    }

    /** 写草稿且参数齐全才显示「确认」。 */
    public boolean confirmable() {
        return write && missing.isEmpty();
    }

    public boolean expired(LocalDateTime now) {
        return expiresAt != null && now.isAfter(expiresAt);
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
