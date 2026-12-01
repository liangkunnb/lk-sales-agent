package com.lk.sale.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * LLM-as-judge：用另一个模型对 Agent 的最终回答做质量打分。
 *
 * 关键设计——"有据可依"：评测必须给参考数据（ground truth）。参考数据来自
 * 确定性 Java 工具的直接输出（如 getMonthlyTrend(6,null)），而非再让模型自由发挥。
 * 这样评测的是"Agent 回答里的数字是否与真实数据一致、是否编造"，而不是两个模型互相吹捧。
 *
 * 打分维度（1-5 分，5 分最好）：
 *   relevance     —— 是否准确回应问题、不跑题；
 *   accuracy      —— 数字/事实是否与参考数据一致；
 *   hallucination —— 是否出现参考数据之外的编造数字或臆断（5 = 无幻觉）；
 *   overall       —— 综合 0-100 分。
 *
 * 注：理想情况下评测模型应与被评测模型隔离（用不同的、便宜的模型），这里为最小实现
 * 复用同一个 ChatModel，仅演示评测链路。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AnswerJudge {

    private final ChatModel chatModel;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public record JudgeResult(int relevance, int accuracy, int hallucination, int overall, String reason) {}

    /**
     * @param question  用户问题
     * @param answer    Agent 的最终回答
     * @param reference 参考数据（确定性工具输出）；传 null 表示本题无 ground truth，
     *                  此时 accuracy 维度退化为评估回答的内部一致性
     */
    public JudgeResult judge(String question, String answer, String reference) {
        String refBlock = (reference == null || reference.isBlank())
                ? "（本题未提供参考数据，请基于回答的内部一致性、具体性与格式合规性打分；" +
                  "若回答包含无法核实的精确数字，请在 accuracy 上适当扣分。）"
                : "【参考数据（系统确定性查询结果，视为 ground truth）】\n" + reference;

        String prompt = """
                你是一名严格、客观的 AI 质量评审员。请对下面「销售数据分析 Agent」的回答质量打分。

                【用户问题】
                %s

                %s

                【Agent 回答】
                %s

                请从以下维度打分（1-5 分，5 分最好）：
                1. relevance：是否准确回应了用户问题，没有跑题、没有遗漏关键诉求
                2. accuracy：回答中的数字/事实是否与参考数据一致（无参考时评估内部一致性）
                3. hallucination：是否出现参考数据之外的编造数字或臆断（5 分 = 完全无幻觉）

                最后给出 overall 总分（0-100）。

                严格只输出一行 JSON，不要用代码块包裹，不要输出任何解释文字：
                {"relevance":5,"accuracy":5,"hallucination":5,"overall":90,"reason":"一句话说明"}
                """.formatted(question, refBlock, answer);

        try {
            List<ChatMessage> messages = List.of(
                    new SystemMessage("你是严格的 AI 评测员，只输出一行 JSON，绝不添加解释或 Markdown。"),
                    new UserMessage(prompt));
            String text = chatModel.chat(messages).aiMessage().text();
            return parse(text);
        } catch (Exception e) {
            log.error("LLM-as-judge 评测失败", e);
            return null;
        }
    }

    private JudgeResult parse(String text) {
        try {
            String json = text == null ? "" : text.trim();
            // 容错：剥离可能的 ```json 代码块包裹，再截取首个 { 到最后一个 }
            json = json.replaceAll("^```[a-zA-Z]*\\s*", "").replaceAll("\\s*```$", "");
            int start = json.indexOf('{');
            int end = json.lastIndexOf('}');
            if (start >= 0 && end > start) {
                json = json.substring(start, end + 1);
            }
            JsonNode node = objectMapper.readTree(json);
            return new JudgeResult(
                    node.path("relevance").asInt(0),
                    node.path("accuracy").asInt(0),
                    node.path("hallucination").asInt(0),
                    node.path("overall").asInt(0),
                    node.path("reason").asText(""));
        } catch (Exception e) {
            log.warn("解析评测结果失败，原文：{}", text);
            return null;
        }
    }
}
