package com.lk.sale.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具调用评测（Eval）——量化 Agent 是否"选对工具 + 传对参数"。
 *
 * 两级指标：
 *   1. 工具选择准确率：模型是否调用了期望的工具；
 *   2. 参数准确率：在期望工具的那次调用里，关键入参（months/topN/regionName）是否正确。
 *
 * 参数比对策略：
 *   - 数值做"容忍比较"：模型可能输出 6 或 6.0，用 BigDecimal 归一后对比；
 *   - 字符串做精确匹配；
 *   - 未检查的参数（如日期、null 大区）不参与评分。
 *
 * 运行前提（两处外部依赖，缺一不可）：
 *   1. MySQL / Redis 可连接（application.yml 中的地址）；
 *   2. 通义千问 DashScope 在线且 API Key 有效（每次运行约消耗 7 次 LLM 调用）。
 *
 * 手动运行（默认不进常规测试，显式 -DrunEval=true 才执行）：
 *   mvn test -Dtest=SalesAgentToolCallEvalTest -DrunEval=true
 *
 * 说明：模型输出非确定性，温度已设 0.1 降低波动；阈值可自行收紧。
 */
@SpringBootTest
@EnabledIfSystemProperty(named = "runEval", matches = "true")
class SalesAgentToolCallEvalTest {

    @Autowired
    private SalesAgent salesAgent;

    @Autowired
    private ToolCallRecorder recorder;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String today = LocalDate.now().toString();

    /** 期望工具名与 LangChain4j 的 @Tool 方法名一致；expectedParams 为空表示只评工具选择 */
    record EvalCase(String id, String question, String expectedTool, Map<String, String> expectedParams) {}

    /** 便捷构造 key=value 参数对 */
    private static Map<String, String> params(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    private final List<EvalCase> cases = List.of(
            new EvalCase("trend",       "近6个月的月度销售趋势是什么？", "getMonthlyTrend",    params("months", "6")),
            new EvalCase("top-reps",    "本季度 Top5 销售员是谁？",      "getTopReps",         params("topN", "5")),
            new EvalCase("region-rank", "各大区销售业绩排名",            "getRegionRanking",   params()),
            new EvalCase("anomaly",     "最近销售数据有没有异常？",      "detectAllAnomalies", params()),
            new EvalCase("top-prod",    "最畅销的10款产品",             "getTopProducts",     params("topN", "10")),
            new EvalCase("line-chart",  "生成近6个月销售趋势折线图",      "generateLineChart",  params("months", "6")),
            new EvalCase("summary",     "华东区本月总销售额是多少",       "getSalesSummary",    params("regionName", "华东区"))
    );

    @Test
    void evaluateToolSelectionAndParams() {
        int toolPass = 0;
        int paramCases = 0;
        int paramPass = 0;

        StringBuilder report = new StringBuilder("\n================ 工具调用评测报告 ================\n");

        for (EvalCase c : cases) {
            recorder.begin();
            try {
                salesAgent.chat("eval-" + c.id, c.question, today);
            } catch (Exception e) {
                report.append(String.format("✗ %-12s 运行异常：%s%n", c.id, e.getMessage()));
                recorder.clear();
                continue;
            }
            List<ToolCallRecorder.ToolCall> calls = recorder.snapshot();

            // 1) 工具选择：是否调用过期望工具
            ToolCallRecorder.ToolCall target = calls.stream()
                    .filter(t -> t.name().equals(c.expectedTool()))
                    .findFirst()
                    .orElse(null);
            boolean toolHit = target != null;
            if (toolHit) toolPass++;

            // 2) 参数：仅在"选对工具"的基础上，对关键入参做比对
            boolean paramHit = true;
            String paramMark = "";
            if (!c.expectedParams().isEmpty()) {
                paramCases++;
                paramHit = target != null && checkParams(target.arguments(), c.expectedParams());
                if (paramHit) paramPass++;
                paramMark = paramHit ? "参数✓" : "参数✗";
            }

            String actual = calls.isEmpty()
                    ? "(未调用工具)"
                    : String.join(", ", calls.stream().map(ToolCallRecorder.ToolCall::name).toList());

            report.append(String.format("%s %-12s 期望=%-18s 实际=[%s] %s%n",
                    toolHit ? "✓" : "✗", c.id, c.expectedTool(), actual, paramMark));

            for (ToolCallRecorder.ToolCall call : calls) {
                report.append(String.format("       └─ %s(%s)%n", call.name(), call.arguments()));
            }
            recorder.clear();
        }

        double toolAccuracy = toolPass * 100.0 / cases.size();
        report.append("--------------------------------------------------\n");
        report.append(String.format("工具选择准确率：%d/%d = %.1f%%%n", toolPass, cases.size(), toolAccuracy));
        if (paramCases > 0) {
            double paramAccuracy = paramPass * 100.0 / paramCases;
            report.append(String.format("参数准确率    ：%d/%d = %.1f%%%n", paramPass, paramCases, paramAccuracy));
        }
        report.append("（温度 0.1，结果仍存在随机性；工具选择阈值建议 ≥ 80%，参数阈值建议 ≥ 80%）\n");
        report.append("==================================================\n");
        System.out.println(report);

        // 硬断言只约束"工具选择"这一稳定指标；参数准确率因模型随机性只做报告、不硬断言
        Assertions.assertTrue(toolAccuracy >= 60,
                "工具选择准确率过低：" + toolAccuracy + "%");
    }

    /** 解析工具入参 JSON，逐项校验期望参数 */
    private boolean checkParams(String argumentsJson, Map<String, String> expected) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return false;
        }
        try {
            Map<String, Object> args = objectMapper.readValue(argumentsJson, new TypeReference<>() {});
            for (Map.Entry<String, String> e : expected.entrySet()) {
                if (!paramMatches(args.get(e.getKey()), e.getValue())) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 单参数比对：数值容忍 6 == 6.0，字符串精确匹配 */
    private boolean paramMatches(Object actual, String expected) {
        if (actual == null) {
            return false;
        }
        if (actual instanceof Number) {
            try {
                return new BigDecimal(actual.toString()).compareTo(new BigDecimal(expected)) == 0;
            } catch (NumberFormatException e) {
                return actual.toString().equals(expected);
            }
        }
        return actual.toString().equals(expected);
    }
}
