package com.ct.wms.service.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("微信订阅消息内容填充与截断")
class NotificationTemplateTest {

    @Test
    void renderReplacesVariables() {
        Map<String, String> vars = new HashMap<>();
        vars.put("applyId", "12");
        vars.put("applyNo", "SQ_001");
        assertThat(NotificationServiceImpl.render("pages/apply/detail?id={applyId}", vars))
                .isEqualTo("pages/apply/detail?id=12");
        assertThat(NotificationServiceImpl.render("{applyNo}-{missing}", vars)).isEqualTo("SQ_001-");
    }

    @Test
    void fitFieldTruncatesByWechatFieldType() {
        assertThat(NotificationServiceImpl.fitField("thing2", "一二三四五六七八九十一二三四五六七八九十一二")).hasSize(20).endsWith("…");
        assertThat(NotificationServiceImpl.fitField("phrase3", "已通过")).isEqualTo("已通过");
        assertThat(NotificationServiceImpl.fitField("phrase3", "超过五个字的词语")).hasSize(5);
        assertThat(NotificationServiceImpl.fitField("name1", "")).isEqualTo("-");
        assertThat(NotificationServiceImpl.fitField("time5", "2026-12-07 10:00")).isEqualTo("2026-12-07 10:00");
    }
}
