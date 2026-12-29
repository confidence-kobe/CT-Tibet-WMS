package com.ct.wms.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ct.wms.common.enums.MessageType;
import com.ct.wms.entity.Apply;
import com.ct.wms.entity.ApplyDetail;
import com.ct.wms.entity.Outbound;
import com.ct.wms.entity.OutboundDetail;
import com.ct.wms.entity.User;
import com.ct.wms.entity.Warehouse;
import com.ct.wms.mapper.ApplyDetailMapper;
import com.ct.wms.mapper.OutboundDetailMapper;
import com.ct.wms.mapper.UserMapper;
import com.ct.wms.mapper.WarehouseMapper;
import com.ct.wms.service.MessageService;
import com.ct.wms.service.NotificationService;
import com.ct.wms.wechat.WechatClient;
import com.ct.wms.wechat.WechatProperties;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通知服务：站内消息 + 微信订阅消息（不依赖 RabbitMQ）
 */
@Slf4j
@Service
public class NotificationServiceImpl implements NotificationService {

    /** 微信订阅消息模板用途，对应 application.yml 中 wechat.miniapp.templates 的 key */
    public static final String TPL_NEW_APPLY = "new-apply";
    public static final String TPL_APPROVAL_RESULT = "approval-result";
    public static final String TPL_PICKUP_REMINDER = "pickup-reminder";

    private static final int RELATED_OUTBOUND = 2;
    private static final int RELATED_APPLY = 3;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Pattern VAR = Pattern.compile("\\{(\\w+)}");

    private final MessageService messageService;
    private final WechatClient wechatClient;
    private final WechatProperties wechatProperties;
    private final UserMapper userMapper;
    private final WarehouseMapper warehouseMapper;
    private final ApplyDetailMapper applyDetailMapper;
    private final OutboundDetailMapper outboundDetailMapper;
    private final TaskExecutor taskExecutor;

    /** false 时同步立即发送（测试环境用） */
    @Value("${wms.notify.async:true}")
    private boolean async;

    public NotificationServiceImpl(MessageService messageService, WechatClient wechatClient,
                                   WechatProperties wechatProperties, UserMapper userMapper,
                                   WarehouseMapper warehouseMapper, ApplyDetailMapper applyDetailMapper,
                                   OutboundDetailMapper outboundDetailMapper,
                                   @Qualifier("applicationTaskExecutor") TaskExecutor taskExecutor) {
        this.messageService = messageService;
        this.wechatClient = wechatClient;
        this.wechatProperties = wechatProperties;
        this.userMapper = userMapper;
        this.warehouseMapper = warehouseMapper;
        this.applyDetailMapper = applyDetailMapper;
        this.outboundDetailMapper = outboundDetailMapper;
        this.taskExecutor = taskExecutor;
    }

    // ==================== 业务通知 ====================

    @Override
    public void notifyApplySubmit(Apply apply) {
        if (apply == null) {
            return;
        }
        Long managerId = warehouseManager(apply.getWarehouseId());
        if (managerId == null) {
            log.warn("申请单 {} 所在仓库没有设置仓管员，跳过新申请通知", apply.getApplyNo());
            return;
        }
        String materials = applyMaterials(apply.getId());
        dispatch(Notice.builder()
                .receiverId(managerId)
                .messageType(MessageType.APPLY_SUBMIT.getValue())
                .title("新的物资申请待审批")
                .content(String.format("%s 提交了物资申请 %s（%s），请及时审批。",
                        apply.getApplicantName(), apply.getApplyNo(), materials))
                .relatedId(apply.getId()).relatedType(RELATED_APPLY)
                .template(TPL_NEW_APPLY)
                .vars(applyVars(apply, materials))
                .build());
    }

    @Override
    public void notifyApplyApproved(Apply apply) {
        if (apply == null) {
            return;
        }
        String materials = applyMaterials(apply.getId());
        Map<String, String> vars = applyVars(apply, materials);
        vars.put("result", "已通过");
        vars.put("remark", StringUtils.hasText(apply.getApprovalOpinion())
                ? apply.getApprovalOpinion() : "请在7天内到仓库领取");
        dispatch(Notice.builder()
                .receiverId(apply.getApplicantId())
                .messageType(MessageType.APPLY_APPROVED.getValue())
                .title("物资申请已通过")
                .content(String.format("您的物资申请 %s（%s）已审批通过，请在7天内到仓库领取。%s",
                        apply.getApplyNo(), materials,
                        StringUtils.hasText(apply.getApprovalOpinion()) ? "审批意见：" + apply.getApprovalOpinion() : ""))
                .relatedId(apply.getId()).relatedType(RELATED_APPLY)
                .template(TPL_APPROVAL_RESULT)
                .vars(vars)
                .build());
    }

    @Override
    public void notifyApplyRejected(Apply apply) {
        if (apply == null) {
            return;
        }
        String materials = applyMaterials(apply.getId());
        String reason = StringUtils.hasText(apply.getRejectReason()) ? apply.getRejectReason() : "未填写原因";
        Map<String, String> vars = applyVars(apply, materials);
        vars.put("result", "未通过");
        vars.put("remark", reason);
        dispatch(Notice.builder()
                .receiverId(apply.getApplicantId())
                .messageType(MessageType.APPLY_REJECTED.getValue())
                .title("物资申请未通过")
                .content(String.format("您的物资申请 %s（%s）未通过审批。原因：%s", apply.getApplyNo(), materials, reason))
                .relatedId(apply.getId()).relatedType(RELATED_APPLY)
                .template(TPL_APPROVAL_RESULT)
                .vars(vars)
                .build());
    }

    @Override
    public void notifyApprovalOverdue(Apply apply) {
        if (apply == null) {
            return;
        }
        Long managerId = warehouseManager(apply.getWarehouseId());
        if (managerId == null) {
            log.warn("申请单 {} 所在仓库没有设置仓管员，跳过审批超时提醒", apply.getApplyNo());
            return;
        }
        String materials = applyMaterials(apply.getId());
        dispatch(Notice.builder()
                .receiverId(managerId)
                .messageType(MessageType.APPLY_REMINDER.getValue())
                .title("申请审批超时提醒")
                .content(String.format("%s 的物资申请 %s 已提交超过24小时，请及时审批。",
                        apply.getApplicantName(), apply.getApplyNo()))
                .relatedId(apply.getId()).relatedType(RELATED_APPLY)
                .template(TPL_NEW_APPLY)
                .vars(applyVars(apply, materials))
                .build());
    }

    @Override
    public void notifyApplyAutoCanceled(Apply apply) {
        if (apply == null) {
            return;
        }
        String materials = applyMaterials(apply.getId());
        Map<String, String> vars = applyVars(apply, materials);
        vars.put("result", "已取消");
        vars.put("remark", "超过7天未审批，系统自动取消");
        dispatch(Notice.builder()
                .receiverId(apply.getApplicantId())
                .messageType(MessageType.TIMEOUT_CANCEL.getValue())
                .title("申请已超时取消")
                .content(String.format("您的物资申请 %s（%s）超过7天未审批，已被系统自动取消，如仍需要请重新申请。",
                        apply.getApplyNo(), materials))
                .relatedId(apply.getId()).relatedType(RELATED_APPLY)
                .template(TPL_APPROVAL_RESULT)
                .vars(vars)
                .build());
    }

    @Override
    public void notifyPickupReminder(Outbound outbound, long daysRemaining) {
        if (outbound == null) {
            return;
        }
        String notice = String.format("请在%d天内领取，逾期自动取消", Math.max(daysRemaining, 1));
        dispatch(Notice.builder()
                .receiverId(outbound.getReceiverId())
                .messageType(MessageType.PICKUP_REMINDER.getValue())
                .title("物资待领取提醒")
                .content(String.format("您申请的物资（%s）还没有领取，%s。",
                        outboundMaterials(outbound.getId()), notice))
                .relatedId(outbound.getApplyId() != null ? outbound.getApplyId() : outbound.getId())
                .relatedType(outbound.getApplyId() != null ? RELATED_APPLY : RELATED_OUTBOUND)
                .template(TPL_PICKUP_REMINDER)
                .vars(outboundVars(outbound, notice))
                .build());
    }

    @Override
    public void notifyPickupTimeoutCanceled(Outbound outbound) {
        if (outbound == null) {
            return;
        }
        String notice = "超过7天未领取，已自动取消";
        dispatch(Notice.builder()
                .receiverId(outbound.getReceiverId())
                .messageType(MessageType.TIMEOUT_CANCEL.getValue())
                .title("申请已超时取消")
                .content(String.format("您申请的物资（%s）%s，如仍需要请重新申请。",
                        outboundMaterials(outbound.getId()), notice))
                .relatedId(outbound.getApplyId() != null ? outbound.getApplyId() : outbound.getId())
                .relatedType(outbound.getApplyId() != null ? RELATED_APPLY : RELATED_OUTBOUND)
                .template(TPL_PICKUP_REMINDER)
                .vars(outboundVars(outbound, notice))
                .build());
    }

    @Override
    public void notifyLowStockAlert(Long warehouseId, Long materialId, String materialName,
                                    BigDecimal currentStock, BigDecimal minStock) {
        Warehouse warehouse = warehouseId != null ? warehouseMapper.selectById(warehouseId) : null;
        if (warehouse == null || warehouse.getManagerId() == null) {
            return;
        }
        dispatch(Notice.builder()
                .receiverId(warehouse.getManagerId())
                .messageType(MessageType.STOCK_ALERT.getValue())
                .title("库存预警")
                .content(String.format("仓库 %s 的物资 %s 库存偏低：当前 %s，下限 %s，请及时补货。",
                        warehouse.getWarehouseName(), materialName,
                        currentStock.stripTrailingZeros().toPlainString(),
                        minStock.stripTrailingZeros().toPlainString()))
                .relatedId(materialId).relatedType(1)
                .build());
    }

    // ==================== 发送 ====================

    /**
     * 业务事务提交后再发送；事务回滚则不发送
     */
    private void dispatch(Notice notice) {
        if (notice.receiverId == null) {
            return;
        }
        Runnable task = () -> send(notice);
        if (!async) {
            task.run();
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    taskExecutor.execute(task);
                }
            });
        } else {
            taskExecutor.execute(task);
        }
    }

    private void send(Notice notice) {
        try {
            messageService.sendMessage(notice.receiverId, notice.messageType, notice.title, notice.content,
                    notice.relatedId, notice.relatedType);
        } catch (Exception e) {
            log.error("写入站内消息失败: receiverId={}, title={}", notice.receiverId, notice.title, e);
        }
        if (notice.template != null) {
            sendWechat(notice);
        }
    }

    private void sendWechat(Notice notice) {
        if (!wechatProperties.isEnabled()) {
            return;
        }
        WechatProperties.Template tpl = wechatProperties.template(notice.template);
        if (tpl == null) {
            log.debug("未配置微信订阅消息模板 {}，跳过微信推送", notice.template);
            return;
        }
        User user = userMapper.selectById(notice.receiverId);
        if (user == null || !StringUtils.hasText(user.getWechatOpenid())) {
            return; // 未绑定微信
        }
        Map<String, String> data = new LinkedHashMap<>();
        tpl.getData().forEach((field, pattern) -> data.put(field, fitField(field, render(pattern, notice.vars))));
        String page = StringUtils.hasText(tpl.getPage()) ? render(tpl.getPage(), notice.vars) : null;
        boolean ok = wechatClient.sendSubscribeMessage(user.getWechatOpenid(), tpl.getId(), page, data);
        log.info("微信订阅消息{}: userId={}, template={}", ok ? "已发送" : "未发送", notice.receiverId, notice.template);
    }

    /** 把 {变量} 替换成实际内容 */
    static String render(String pattern, Map<String, String> vars) {
        Matcher m = VAR.matcher(pattern);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String v = vars.getOrDefault(m.group(1), "");
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? "" : v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 按微信模板字段类型截断内容，超长会导致整条消息发送失败
     * （thing 20 字、phrase 5 字、name 10 字、character_string / number / letter 32 位）
     */
    static String fitField(String field, String value) {
        String type = field.replaceAll("\\d+$", "");
        int max;
        switch (type) {
            case "thing": max = 20; break;
            case "phrase": max = 5; break;
            case "name": max = 10; break;
            case "character_string":
            case "number":
            case "letter":
            case "car_number": max = 32; break;
            default: max = 0;
        }
        if (value == null || value.isEmpty()) {
            return "-";
        }
        if (max > 0 && value.length() > max) {
            return max > 3 ? value.substring(0, max - 1) + "…" : value.substring(0, max);
        }
        return value;
    }

    // ==================== 内容变量 ====================

    private Map<String, String> applyVars(Apply apply, String materials) {
        Map<String, String> vars = new HashMap<>();
        vars.put("applyId", String.valueOf(apply.getId()));
        vars.put("applyNo", apply.getApplyNo());
        vars.put("applicant", apply.getApplicantName());
        vars.put("materials", materials);
        vars.put("reason", StringUtils.hasText(apply.getApplyReason()) ? apply.getApplyReason() : "-");
        vars.put("approver", apply.getApproverName());
        LocalDateTime time = apply.getApprovalTime() != null ? apply.getApprovalTime() : apply.getApplyTime();
        vars.put("time", (time != null ? time : LocalDateTime.now()).format(TIME_FMT));
        vars.put("applyTime", apply.getApplyTime() != null ? apply.getApplyTime().format(TIME_FMT) : "");
        return vars;
    }

    private Map<String, String> outboundVars(Outbound outbound, String notice) {
        Map<String, String> vars = new HashMap<>();
        vars.put("applyId", outbound.getApplyId() != null ? String.valueOf(outbound.getApplyId()) : "");
        vars.put("applyNo", StringUtils.hasText(outbound.getApplyNo()) ? outbound.getApplyNo() : outbound.getOutboundNo());
        vars.put("outboundNo", outbound.getOutboundNo());
        vars.put("materials", outboundMaterials(outbound.getId()));
        vars.put("notice", notice);
        LocalDateTime start = outbound.getOutboundTime() != null ? outbound.getOutboundTime() : LocalDateTime.now();
        vars.put("deadline", start.plusDays(7).format(TIME_FMT));
        vars.put("time", LocalDateTime.now().format(TIME_FMT));
        return vars;
    }

    private Long warehouseManager(Long warehouseId) {
        if (warehouseId == null) {
            return null;
        }
        Warehouse warehouse = warehouseMapper.selectById(warehouseId);
        return warehouse != null ? warehouse.getManagerId() : null;
    }

    /** 物资摘要，如 "网线 等3项" */
    private String applyMaterials(Long applyId) {
        if (applyId == null) {
            return "";
        }
        List<ApplyDetail> details = applyDetailMapper.selectList(
                new LambdaQueryWrapper<ApplyDetail>().eq(ApplyDetail::getApplyId, applyId));
        return summary(details.isEmpty() ? null : details.get(0).getMaterialName(), details.size());
    }

    private String outboundMaterials(Long outboundId) {
        if (outboundId == null) {
            return "";
        }
        List<OutboundDetail> details = outboundDetailMapper.selectList(
                new LambdaQueryWrapper<OutboundDetail>().eq(OutboundDetail::getOutboundId, outboundId));
        return summary(details.isEmpty() ? null : details.get(0).getMaterialName(), details.size());
    }

    private static String summary(String first, int count) {
        if (first == null) {
            return "物资";
        }
        return count > 1 ? first + " 等" + count + "项" : first;
    }

    @Builder
    static class Notice {
        Long receiverId;
        Integer messageType;
        String title;
        String content;
        Long relatedId;
        Integer relatedType;
        /** 微信订阅消息模板用途；为空表示只发站内消息 */
        String template;
        Map<String, String> vars;
    }
}
