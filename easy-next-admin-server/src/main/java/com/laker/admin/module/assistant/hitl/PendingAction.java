package com.laker.admin.module.assistant.hitl;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.laker.admin.module.assistant.agent.AgentResult;
import com.laker.admin.module.assistant.tool.ToolSpec;
import com.laker.admin.module.assistant.tool.WriteTool;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 等用户处理的一次 Tool 调用，保存在 {@code ai_conversation.pending_action_json}，每个会话最多一个。
 *
 * <ul>
 *   <li>{@code missing} 非空（NEED_INPUT）：缺必填参数，读 / 写 Tool 都可能出现；
 *       用户补充后模型合并 {@code args} 再次调用同一个 Tool。</li>
 *   <li>{@code missing} 为空（NEED_CONFIRM）：写 Tool 草稿完整，按钮直接调后端，不经过模型。</li>
 *   <li>{@code optional}：还没填的选填参数，只做提示，不影响确认。</li>
 * </ul>
 *
 * @param id         动作 ID，确认/取消时必须带上，防止点到旧卡片
 * @param write      是否写 Tool；读 Tool 只会处于 NEED_INPUT
 * @param args       本次 Tool 调用的参数（含默认值），与参数 Schema 同形；模型补充/修改时在它基础上合并
 * @param commitArgs 仅 NEED_CONFIRM：{@link WriteTool.Draft#args()}，确认后原样交给 commit，不再经过模型
 */
public record PendingAction(String id, String tool, String title, boolean write, Map<String, Object> args,
                            Map<String, Object> commitArgs, List<WriteTool.Field> fields,
                            List<Input> missing, List<Input> optional, LocalDateTime expiresAt) {

    /** 有效期。 */
    public static final int EXPIRE_MINUTES = 30;

    public PendingAction {
        args = args == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(args));
        commitArgs = commitArgs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(commitArgs));
        fields = fields == null ? List.of() : List.copyOf(fields);
        missing = missing == null ? List.of() : List.copyOf(missing);
        optional = optional == null ? List.of() : List.copyOf(optional);
    }

    /** 一个待填参数；options 非空时前端渲染成可点选项。 */
    public record Input(String name, String label, List<ToolSpec.Option> options) {
        static List<Input> of(List<ToolSpec.Param> params) {
            return params.stream().map(p -> new Input(p.name(), p.label(), p.options())).toList();
        }
    }

    /** 缺必填参数：fields 展示已经拿到的参数。 */
    public static PendingAction needInput(ToolSpec spec, boolean write, Map<String, Object> args, LocalDateTime now) {
        List<WriteTool.Field> fields = spec.params().stream()
                .filter(p -> args.get(p.name()) != null)
                .map(p -> new WriteTool.Field(p.label(), p.display(args.get(p.name()))))
                .toList();
        return new PendingAction(newId(), spec.name(), spec.title(), write, args, Map.of(), fields,
                Input.of(spec.missing(args)), Input.of(spec.unfilledOptional(args)), now.plusMinutes(EXPIRE_MINUTES));
    }

    /** 写 Tool 草稿完整，等待确认。{@code args} 为调用参数，用于计算还没填的选填项。 */
    public static PendingAction needConfirm(ToolSpec spec, Map<String, Object> args, WriteTool.Draft draft,
                                            LocalDateTime now) {
        return new PendingAction(newId(), spec.name(), spec.title(), true, args, draft.args(), draft.fields(), List.of(),
                Input.of(spec.unfilledOptional(args)), now.plusMinutes(EXPIRE_MINUTES));
    }

    /** 写 Tool 且参数齐全才能确认；读 Tool 只会处于 NEED_INPUT。 */
    public boolean confirmable() {
        return write && missing.isEmpty();
    }

    /** 卡片所处状态，唯一推导处（不序列化进 JSON）。 */
    @JsonIgnore
    public AgentResult.Status status() {
        return confirmable() ? AgentResult.Status.NEED_CONFIRM : AgentResult.Status.NEED_INPUT;
    }

    public boolean expired(LocalDateTime now) {
        return expiresAt != null && now.isAfter(expiresAt);
    }

    public String missingLabels() {
        return missing.stream().map(Input::label).collect(Collectors.joining("、"));
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
