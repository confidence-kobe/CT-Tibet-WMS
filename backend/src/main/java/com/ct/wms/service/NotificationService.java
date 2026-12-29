package com.ct.wms.service;

import com.ct.wms.entity.Apply;
import com.ct.wms.entity.Outbound;

import java.math.BigDecimal;

/**
 * 业务通知：每条通知都会写一条站内消息；收件人绑定了微信并订阅过对应模板时，再推送一条微信订阅消息。
 * 通知在业务事务提交后异步发送，发送失败不影响业务操作。
 */
public interface NotificationService {

    /** 员工提交申请 → 通知仓库仓管员 */
    void notifyApplySubmit(Apply apply);

    /** 申请审批通过 → 通知申请人去领取 */
    void notifyApplyApproved(Apply apply);

    /** 申请被拒绝 → 通知申请人 */
    void notifyApplyRejected(Apply apply);

    /** 申请超过 24 小时未审批 → 提醒仓管员 */
    void notifyApprovalOverdue(Apply apply);

    /** 申请超过 7 天没人审批被系统自动取消 → 通知申请人 */
    void notifyApplyAutoCanceled(Apply apply);

    /** 待领取快到 7 天期限 → 提醒领用人 */
    void notifyPickupReminder(Outbound outbound, long daysRemaining);

    /** 超过 7 天未领取被系统自动取消 → 通知领用人 */
    void notifyPickupTimeoutCanceled(Outbound outbound);

    /** 库存低于下限 → 通知仓库仓管员（仅站内消息） */
    void notifyLowStockAlert(Long warehouseId, Long materialId, String materialName,
                             BigDecimal currentStock, BigDecimal minStock);
}
