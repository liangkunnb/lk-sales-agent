package com.lk.sale.agent;

import com.lk.sale.tool.AnomalyDetectionTool;
import com.lk.sale.tool.ChartGeneratorTool;
import com.lk.sale.tool.SalesSummaryTool;
import com.lk.sale.tool.SalesTrendTool;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.util.List;

/**
 * 答案质量评测（LLM-as-judge）——量化 Agent 最终回答的"相关性 / 正确性 / 幻觉"。
 *
 * 与工具调用评测的区别：工具评测看的是"选没选对工具、传没传对参"，
 * 这里看的是"最终说出来的话对不对、有没有编数字"。
 *
 * 关键设计——有据可依（grounded evaluation）：
 *   对每个问题，先用确定性 Java 工具直接算出一份"参考数据"（ground truth），
 *   再让 judge 模型对照参考数据给 Agent 的回答打分。这样能测出真实幻觉，
 *   而不是让两个模型互相吹捧。
 *
 * 评测用例已显式化时间范围（如"本季度"），消除自然语言的时间歧义，
 * 保证参考数据与正确工具调用结果一致——这是评测用例设计的基本要求。
 *
 * 运行前提：MySQL / Redis 可连接 + 通义千问在线（每次约消耗 7 次 Agent 调用 + 7 次 judge 调用）。
 * 手动运行（默认不进常规测试，显式 -DrunEval=true 才执行）：
 *   mvn test -Dtest=SalesAgentAnswerQualityEvalTest -DrunEval=true
 */
@SpringBootTest
@EnabledIfSystemProperty(named = "runEval", matches = "true")
class SalesAgentAnswerQualityEvalTest {

    @Autowired
    private SalesAgent salesAgent;

    @Autowired
    private AnswerJudge answerJudge;

    @Autowired
    private SalesTrendTool salesTrendTool;
    @Autowired
    private SalesSummaryTool salesSummaryTool;
    @Autowired
    private AnomalyDetectionTool anomalyDetectionTool;
    @Autowired
    private ChartGeneratorTool chartGeneratorTool;

    private final String today = LocalDate.now().toString();

    record EvalCase(String id, String question) {}

    private final List<EvalCase> cases = List.of(
            new EvalCase("trend",       "近6个月的月度销售趋势是什么？"),
            new EvalCase("top-reps",    "本季度 Top5 销售员是谁？"),
            new EvalCase("region-rank", "本季度各大区销售业绩排名"),
            new EvalCase("anomaly",     "最近销售数据有没有异常？"),
            new EvalCase("top-prod",    "本季度最畅销的10款产品"),
            new EvalCase("line-chart",  "生成近6个月销售趋势折线图"),
            new EvalCase("summary",     "华东区本月总销售额是多少")
    );

    @Test
    void evaluateAnswerQuality() {
        int n = 0;
        double sumRelevance = 0, sumAccuracy = 0, sumHallucination = 0, sumOverall = 0;

        StringBuilder report = new StringBuilder("\n================ 答案质量评测报告（LLM-as-judge） ================\n");

        for (EvalCase c : cases) {
            String answer;
            try {
                answer = salesAgent.chat("aq-" + c.id, c.question, today);
            } catch (Exception e) {
                report.append(String.format("✗ %-12s 运行异常：%s%n", c.id, e.getMessage()));
                continue;
            }

            String reference = referenceFor(c.id);
            AnswerJudge.JudgeResult r = answerJudge.judge(c.question, answer, reference);

            if (r == null) {
                report.append(String.format("? %-12s 评测解析失败（judge 未返回有效 JSON）%n", c.id));
                continue;
            }

            n++;
            sumRelevance += r.relevance();
            sumAccuracy += r.accuracy();
            sumHallucination += r.hallucination();
            sumOverall += r.overall();

            report.append(String.format("✓ %-12s 相关=%d 正确=%d 幻觉=%d 总分=%d%n",
                    c.id, r.relevance(), r.accuracy(), r.hallucination(), r.overall()));
            report.append(String.format("       问题：%s%n", c.question));
            report.append(String.format("       理由：%s%n", r.reason()));
        }

        report.append("---------------------------------------------------------------\n");
        if (n == 0) {
            report.append("没有成功完成任何一次评测，请检查模型与网络。\n");
        } else {
            report.append(String.format("评测成功：%d/%d 个用例%n", n, cases.size()));
            report.append(String.format("平均 relevance     ：%.2f / 5%n", sumRelevance / n));
            report.append(String.format("平均 accuracy      ：%.2f / 5%n", sumAccuracy / n));
            report.append(String.format("平均 hallucination ：%.2f / 5（越高越无幻觉）%n", sumHallucination / n));
            report.append(String.format("平均 overall       ：%.1f / 100%n", sumOverall / n));
        }
        report.append("（LLM-as-judge 本身有噪声，建议多次采样取均值；总分 < 70 需人工复核）\n");
        report.append("================================================================\n");
        System.out.println(report);

        Assertions.assertTrue(n > 0, "没有成功完成任何一次答案质量评测");
    }

    /** 用确定性工具直接算参考数据（ground truth），时间范围与正确工具调用一致 */
    private String referenceFor(String id) {
        LocalDate today = LocalDate.now();
        LocalDate monthStart = today.withDayOfMonth(1);
        int quarterStartMonth = ((today.getMonthValue() - 1) / 3) * 3 + 1;
        LocalDate quarterStart = LocalDate.of(today.getYear(), quarterStartMonth, 1);
        String qs = quarterStart.toString(), te = today.toString(), ms = monthStart.toString();

        return switch (id) {
            case "trend"       -> salesTrendTool.getMonthlyTrend(6, null);
            case "top-reps"    -> salesSummaryTool.getTopReps(qs, te, null, 5);
            case "region-rank" -> salesSummaryTool.getRegionRanking(qs, te);
            case "anomaly"     -> anomalyDetectionTool.detectAllAnomalies();
            case "top-prod"    -> salesSummaryTool.getTopProducts(qs, te, 10);
            case "line-chart"  -> chartGeneratorTool.generateLineChart(6, null, "近6个月销售趋势");
            case "summary"     -> salesSummaryTool.getSalesSummary(ms, te, "华东区");
            default            -> null;
        };
    }
}
