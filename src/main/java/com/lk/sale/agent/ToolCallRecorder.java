package com.lk.sale.agent;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 记录一次对话过程中 Agent 实际调用的工具及其入参。
 *
 * 用途：工具调用评测（Eval）。大模型的输出是非确定性的，改完 System Prompt、
 * 换模型、增删工具后，Agent 是否还"选对工具"需要一个可量化的依据——
 * 本类在工具执行钩子里把"选了哪个工具 + 传了什么参数"捕获下来，供评测用例对比期望值。
 *
 * 设计说明：用 ThreadLocal 隔离每次对话的记录，避免并发串号；生产环境未主动 begin() 时
 * 只是空操作（record 不落任何数据），对主流程零影响。
 */
@Component
public class ToolCallRecorder {

    private final ThreadLocal<List<ToolCall>> holder = new ThreadLocal<>();

    /** 一次工具调用的快照：工具名 + 原始入参（JSON 字符串） */
    public record ToolCall(String name, String arguments) {}

    /** 开始一次记录（评测用例在调用 Agent 前触发） */
    public void begin() {
        holder.set(new ArrayList<>());
    }

    /** 由 SalesAgentConfig 的 beforeToolExecution 钩子回调 */
    public void record(String name, String arguments) {
        List<ToolCall> list = holder.get();
        if (list != null) {
            list.add(new ToolCall(name, arguments));
        }
    }

    /** 返回本次捕获到的工具调用快照（不可变） */
    public List<ToolCall> snapshot() {
        List<ToolCall> list = holder.get();
        return list == null ? List.of() : List.copyOf(list);
    }

    /** 结束并清理本次记录 */
    public void clear() {
        holder.remove();
    }
}
