package com.lk.sale;

import com.lk.sale.agent.SalesAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;

/**
 * 冒烟测试：需要 MySQL / Redis / 通义千问在线，默认不进常规测试。
 * 手动运行：mvn test -Dtest=SalesAgentSmokeTest -DrunSmoke=true
 */
@SpringBootTest
@EnabledIfSystemProperty(named = "runSmoke", matches = "true")
class SalesAgentSmokeTest {

    @Autowired
    private SalesAgent salesAgent;

    // chat() 的第三个参数 today 对应 System Prompt 里的 {{today}} 变量
    private final String today = LocalDate.now().toString();

    @Test
    void smokeTest() {
        String response = salesAgent.chat(
                "test-session-001",
                "你好，你能做什么？",
                today);
        System.out.println("Agent 回答：" + response);
    }

    @Test
    void toolCallTest() {
        String response = salesAgent.chat(
                "test-session-002",
                "近6个月的月度销售趋势是什么？",
                today);
        System.out.println("Agent 回答：" + response);
    }
}