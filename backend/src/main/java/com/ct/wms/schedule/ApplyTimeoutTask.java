package com.ct.wms.schedule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ct.wms.common.enums.ApplyStatus;
import com.ct.wms.entity.Apply;
import com.ct.wms.mapper.ApplyMapper;
import com.ct.wms.service.NotificationService;
import com.ct.wms.utils.RedisLockUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;

/**
 * 申请超时定时任务
 * <ul>
 *   <li>每小时：提醒仓管员审批刚满 24 小时还没审批的申请（每张申请只提醒一次）</li>
 *   <li>每天凌晨 3 点：超过 7 天仍未审批的申请自动取消，并通知申请人</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ApplyTimeoutTask {

    private static final String LOCK_PREFIX = "wms:lock:apply_timeout_task:";

    private final ApplyMapper applyMapper;
    private final NotificationService notificationService;

    // 测试环境没有 Redis 时为 null，跳过分布式锁
    @Autowired(required = false)
    private RedisLockUtils redisLockUtils;

    @Scheduled(cron = "0 0 * * * ?")
    public void remindTimeoutApply() {
        withLock("remind", 60, () -> remindOverdueApplies(LocalDateTime.now()));
    }

    @Scheduled(cron = "0 0 3 * * ?")
    public void cancelLongTimeoutApply() {
        withLock("cancel", 300, () -> cancelLongTimeoutApplies(LocalDateTime.now()));
    }

    /**
     * 提醒审批：只查"提交时间在 25~24 小时前"的申请。任务每小时执行一次，
     * 所以每张申请正好落在一次查询窗口里，只提醒一次。
     *
     * @return 提醒的申请数
     */
    public int remindOverdueApplies(LocalDateTime now) {
        List<Apply> applies = applyMapper.selectList(new LambdaQueryWrapper<Apply>()
                .eq(Apply::getStatus, ApplyStatus.PENDING)
                .gt(Apply::getApplyTime, now.minusHours(25))
                .le(Apply::getApplyTime, now.minusHours(24)));
        for (Apply apply : applies) {
            try {
                notificationService.notifyApprovalOverdue(apply);
            } catch (Exception e) {
                log.error("发送审批超时提醒失败: applyNo={}", apply.getApplyNo(), e);
            }
        }
        if (!applies.isEmpty()) {
            log.info("审批超时提醒：{} 张申请", applies.size());
        }
        return applies.size();
    }

    /**
     * 超过 7 天未审批的申请自动取消（待审批状态还没有锁定库存，不需要解锁）
     *
     * @return 取消的申请数
     */
    public int cancelLongTimeoutApplies(LocalDateTime now) {
        List<Apply> applies = applyMapper.selectList(new LambdaQueryWrapper<Apply>()
                .eq(Apply::getStatus, ApplyStatus.PENDING)
                .le(Apply::getApplyTime, now.minusDays(7)));
        int count = 0;
        for (Apply apply : applies) {
            try {
                int updated = applyMapper.update(null, new LambdaUpdateWrapper<Apply>()
                        .eq(Apply::getId, apply.getId())
                        .eq(Apply::getStatus, ApplyStatus.PENDING)
                        .set(Apply::getStatus, ApplyStatus.CANCELED)
                        .set(Apply::getCancelReason, "系统自动取消：超过7天未审批")
                        .set(Apply::getCancelTime, now));
                if (updated > 0) {
                    count++;
                    notificationService.notifyApplyAutoCanceled(apply);
                    log.info("申请超过7天未审批，已自动取消: applyNo={}", apply.getApplyNo());
                }
            } catch (Exception e) {
                log.error("自动取消申请失败: applyNo={}", apply.getApplyNo(), e);
            }
        }
        return count;
    }

    private void withLock(String name, long seconds, Supplier<Integer> job) {
        if (redisLockUtils == null) {
            job.get();
            return;
        }
        String lockKey = LOCK_PREFIX + name;
        String lockValue = redisLockUtils.tryLock(lockKey, seconds);
        if (lockValue == null) {
            log.info("申请定时任务 {} 正在其他实例执行，跳过", name);
            return;
        }
        try {
            job.get();
        } finally {
            redisLockUtils.unlock(lockKey, lockValue);
        }
    }
}
