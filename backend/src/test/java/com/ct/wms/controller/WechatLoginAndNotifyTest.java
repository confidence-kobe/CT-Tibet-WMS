package com.ct.wms.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ct.wms.common.enums.ApplyStatus;
import com.ct.wms.common.enums.MessageType;
import com.ct.wms.common.enums.OutboundStatus;
import com.ct.wms.entity.Apply;
import com.ct.wms.entity.Message;
import com.ct.wms.entity.Outbound;
import com.ct.wms.entity.User;
import com.ct.wms.mapper.ApplyMapper;
import com.ct.wms.mapper.InventoryMapper;
import com.ct.wms.mapper.MessageMapper;
import com.ct.wms.mapper.OutboundMapper;
import com.ct.wms.mapper.UserMapper;
import com.ct.wms.schedule.ApplyTimeoutTask;
import com.ct.wms.schedule.OutboundTimeoutTask;
import com.ct.wms.wechat.WechatClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 微信免密登录（首次账号密码登录时绑定）、站内消息与微信订阅消息推送
 * 微信服务端接口用 Mock 代替
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@DisplayName("微信登录与消息推送")
class WechatLoginAndNotifyTest {

    private static final long MANAGER = 3L;   // 仓库1的仓管员
    private static final long EMPLOYEE = 4L;  // 部门2员工 employee1

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private ApplyMapper applyMapper;
    @Autowired
    private OutboundMapper outboundMapper;
    @Autowired
    private MessageMapper messageMapper;
    @Autowired
    private InventoryMapper inventoryMapper;
    @Autowired
    private ApplyTimeoutTask applyTimeoutTask;
    @Autowired
    private OutboundTimeoutTask outboundTimeoutTask;

    @MockBean
    private WechatClient wechatClient;

    @BeforeEach
    void setUp() {
        when(wechatClient.code2OpenId("code-emp")).thenReturn("openid-emp");
        when(wechatClient.code2OpenId("code-mgr")).thenReturn("openid-mgr");
        when(wechatClient.code2OpenId("code-new")).thenReturn("openid-new");
        when(wechatClient.code2OpenId("bad")).thenThrow(new WechatClient.WechatException("微信登录凭证无效，请重试"));
        when(wechatClient.sendSubscribeMessage(anyString(), anyString(), any(), anyMap())).thenReturn(true);
    }

    private String passwordLogin(String username, String wxCode) throws Exception {
        String body = wxCode == null
                ? String.format("{\"username\":\"%s\",\"password\":\"123456\"}", username)
                : String.format("{\"username\":\"%s\",\"password\":\"123456\",\"wxCode\":\"%s\"}", username, wxCode);
        String response = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        int start = response.indexOf("\"token\":\"") + 9;
        return response.substring(start, response.indexOf('"', start));
    }

    private String openIdOf(long userId) {
        return userMapper.selectById(userId).getWechatOpenid();
    }

    private void bindOpenId(long userId, String openId) {
        userMapper.update(null, new LambdaUpdateWrapper<User>().eq(User::getId, userId).set(User::getWechatOpenid, openId));
    }

    private List<Message> messagesOf(long userId) {
        return messageMapper.selectList(new LambdaQueryWrapper<Message>().eq(Message::getUserId, userId));
    }

    private Long createApply(String employeeToken) throws Exception {
        String body = "{\"warehouseId\":1,\"applyReason\":\"测试\",\"details\":[{\"materialId\":1,\"quantity\":2}]}";
        String json = mockMvc.perform(post("/api/applies")
                        .header("Authorization", "Bearer " + employeeToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return Long.valueOf(json.replaceAll(".*\"data\":(\\d+).*", "$1"));
    }

    // ==================== 登录与绑定 ====================

    @Test
    @DisplayName("未绑定的微信免密登录返回 1101，前端改为显示账号密码登录")
    void wechatLoginNotBound() throws Exception {
        mockMvc.perform(post("/api/auth/wechat-login")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"code-new\"}"))
                .andExpect(jsonPath("$.code").value(1101));
        mockMvc.perform(post("/api/auth/wechat-login")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"bad\"}"))
                .andExpect(jsonPath("$.code").value(1101));
    }

    @Test
    @DisplayName("首次账号密码登录时绑定微信，之后可免密登录；退出时解绑")
    void bindThenWechatLoginThenUnbind() throws Exception {
        String token = passwordLogin("employee1", "code-emp");
        assertThat(openIdOf(EMPLOYEE)).isEqualTo("openid-emp");

        mockMvc.perform(post("/api/auth/wechat-login")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"code-emp\"}"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.user.username").value("employee1"))
                .andExpect(jsonPath("$.data.user.wechatBound").value(true));

        mockMvc.perform(post("/api/auth/wechat-unbind").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.code").value(200));
        assertThat(openIdOf(EMPLOYEE)).isNull();
        mockMvc.perform(post("/api/auth/wechat-login")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"code-emp\"}"))
                .andExpect(jsonPath("$.code").value(1101));
    }

    @Test
    @DisplayName("同一个微信登录了另一个账号：绑定转到新账号")
    void rebindMovesToNewAccount() throws Exception {
        bindOpenId(EMPLOYEE, "openid-emp");
        passwordLogin("warehouse", "code-emp");
        assertThat(openIdOf(MANAGER)).isEqualTo("openid-emp");
        assertThat(openIdOf(EMPLOYEE)).isNull();
    }

    @Test
    @DisplayName("不带 wxCode 的登录（PC 端）不改变绑定；微信接口出错也不影响登录")
    void pcLoginKeepsBinding() throws Exception {
        bindOpenId(EMPLOYEE, "openid-emp");
        passwordLogin("employee1", null);
        assertThat(openIdOf(EMPLOYEE)).isEqualTo("openid-emp");
        passwordLogin("employee1", "bad");
        assertThat(openIdOf(EMPLOYEE)).isEqualTo("openid-emp");
    }

    @Test
    @DisplayName("订阅消息配置接口返回模板 ID")
    void wechatConfig() throws Exception {
        String token = passwordLogin("employee1", null);
        mockMvc.perform(get("/api/auth/wechat-config").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.templates.approval-result").value("TPL_RESULT"))
                .andExpect(jsonPath("$.data.templates.new-apply").value("TPL_NEW"));
    }

    // ==================== 推送 ====================

    @Test
    @DisplayName("员工提交申请 → 仓管员收到站内消息和微信推送")
    @SuppressWarnings("unchecked")
    void applySubmitNotifiesManager() throws Exception {
        bindOpenId(MANAGER, "openid-mgr");
        createApply(passwordLogin("employee1", null));

        assertThat(messagesOf(MANAGER)).anySatisfy(m -> {
            assertThat(m.getType()).isEqualTo(MessageType.APPLY_SUBMIT);
            assertThat(m.getTitle()).contains("待审批");
        });
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(wechatClient).sendSubscribeMessage(eq("openid-mgr"), eq("TPL_NEW"), any(), data.capture());
        assertThat(data.getValue().get("name1")).isEqualTo("Emp Zhang");
        assertThat(data.getValue().get("thing2")).isNotBlank();
    }

    @Test
    @DisplayName("审批通过 / 拒绝 → 申请人收到站内消息和微信推送；没绑定微信只收站内消息")
    @SuppressWarnings("unchecked")
    void approvalResultNotifiesApplicant() throws Exception {
        String employeeToken = passwordLogin("employee1", null);
        String managerToken = passwordLogin("warehouse", null);

        // 未绑定：只有站内消息
        Long first = createApply(employeeToken);
        mockMvc.perform(post("/api/applies/approve").header("Authorization", "Bearer " + managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(String.format("{\"applyId\":%d,\"approvalResult\":2,\"approvalRemark\":\"预算不足\"}", first)))
                .andExpect(jsonPath("$.code").value(200));
        assertThat(messagesOf(EMPLOYEE)).anySatisfy(m -> {
            assertThat(m.getType()).isEqualTo(MessageType.APPLY_REJECTED);
            assertThat(m.getContent()).contains("预算不足");
        });
        verify(wechatClient, never()).sendSubscribeMessage(eq("openid-emp"), anyString(), any(), anyMap());

        // 绑定后：通过时推送微信，点击打开申请详情
        bindOpenId(EMPLOYEE, "openid-emp");
        Long second = createApply(employeeToken);
        mockMvc.perform(post("/api/applies/approve").header("Authorization", "Bearer " + managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(String.format("{\"applyId\":%d,\"approvalResult\":1}", second)))
                .andExpect(jsonPath("$.code").value(200));
        ArgumentCaptor<Map<String, String>> data = ArgumentCaptor.forClass(Map.class);
        verify(wechatClient).sendSubscribeMessage(eq("openid-emp"), eq("TPL_RESULT"),
                eq("pages/apply/detail?id=" + second), data.capture());
        assertThat(data.getValue().get("phrase3")).isEqualTo("已通过");
        assertThat(data.getValue().get("thing4")).isEqualTo("请在7天内到仓库领取");
        assertThat(messagesOf(EMPLOYEE)).anySatisfy(m -> assertThat(m.getType()).isEqualTo(MessageType.APPLY_APPROVED));
    }

    @Test
    @DisplayName("24 小时未审批只提醒一次；7 天未审批自动取消并记录原因、通知申请人")
    void approvalTimeouts() throws Exception {
        Long applyId = createApply(passwordLogin("employee1", null));
        LocalDateTime now = LocalDateTime.now();

        setApplyTime(applyId, now.minusHours(24).minusMinutes(30));
        assertThat(applyTimeoutTask.remindOverdueApplies(now)).isEqualTo(1);
        assertThat(messagesOf(MANAGER)).anySatisfy(m -> assertThat(m.getType()).isEqualTo(MessageType.APPLY_REMINDER));
        // 下一个小时不会重复提醒
        assertThat(applyTimeoutTask.remindOverdueApplies(now.plusHours(1))).isZero();

        setApplyTime(applyId, now.minusDays(8));
        assertThat(applyTimeoutTask.cancelLongTimeoutApplies(now)).isEqualTo(1);
        Apply apply = applyMapper.selectById(applyId);
        assertThat(apply.getStatus()).isEqualTo(ApplyStatus.CANCELED);
        assertThat(apply.getCancelReason()).contains("7天未审批");
        assertThat(apply.getCancelTime()).isNotNull();
        assertThat(messagesOf(EMPLOYEE)).anySatisfy(m -> assertThat(m.getType()).isEqualTo(MessageType.TIMEOUT_CANCEL));
    }

    @Test
    @DisplayName("待领取第 5 天提醒；满 7 天自动取消、释放库存并通知")
    void pickupTimeouts() throws Exception {
        String managerToken = passwordLogin("warehouse", null);
        Long applyId = createApply(passwordLogin("employee1", null));
        BigDecimal lockedBefore = inventoryMapper.selectById(1L).getLockedQuantity();
        mockMvc.perform(post("/api/applies/approve").header("Authorization", "Bearer " + managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(String.format("{\"applyId\":%d,\"approvalResult\":1}", applyId)))
                .andExpect(jsonPath("$.code").value(200));
        Long outboundId = applyMapper.selectById(applyId).getOutboundId();
        LocalDateTime now = LocalDateTime.now();

        setOutboundTime(outboundId, now.minusDays(5).minusHours(1));
        assertThat(outboundTimeoutTask.remindPendingPickups(now)).isEqualTo(1);
        assertThat(messagesOf(EMPLOYEE)).anySatisfy(m -> {
            assertThat(m.getType()).isEqualTo(MessageType.PICKUP_REMINDER);
            assertThat(m.getContent()).contains("2天内领取");
        });

        setOutboundTime(outboundId, now.minusDays(8));
        assertThat(outboundTimeoutTask.cancelTimeoutPickups(now)).isEqualTo(1);
        assertThat(outboundMapper.selectById(outboundId).getStatus()).isEqualTo(OutboundStatus.CANCELED);
        assertThat(applyMapper.selectById(applyId).getStatus()).isEqualTo(ApplyStatus.CANCELED);
        assertThat(inventoryMapper.selectById(1L).getLockedQuantity()).isEqualByComparingTo(lockedBefore.subtract(BigDecimal.ZERO));
        assertThat(messagesOf(EMPLOYEE)).anySatisfy(m -> assertThat(m.getType()).isEqualTo(MessageType.TIMEOUT_CANCEL));
    }

    private void setApplyTime(Long applyId, LocalDateTime time) {
        applyMapper.update(null, new LambdaUpdateWrapper<Apply>().eq(Apply::getId, applyId).set(Apply::getApplyTime, time));
    }

    private void setOutboundTime(Long outboundId, LocalDateTime time) {
        outboundMapper.update(null, new LambdaUpdateWrapper<Outbound>().eq(Outbound::getId, outboundId).set(Outbound::getOutboundTime, time));
    }
}
