package com.ct.wms.schedule;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ct.wms.common.enums.OutboundSource;
import com.ct.wms.common.enums.OutboundStatus;
import com.ct.wms.entity.Outbound;
import com.ct.wms.mapper.OutboundMapper;
import com.ct.wms.service.NotificationService;
import com.ct.wms.service.OutboundService;
import com.ct.wms.utils.RedisLockUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * 待领取超时定时任务
 * <ul>
 *   <li>每天上午 10 点：审批通过满 5 天还没领取的，提醒领用人</li>
 *   <li>每天凌晨 2 点：满 7 天还没领取的自动取消（释放锁定库存），并通知领用人</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboundTimeoutTask {

    private static final String LOCK_PREFIX = "wms:lock:outbound_timeout_task:";
    private static final int PICKUP_DAYS = 7;
    private static final int REMIND_AFTER_DAYS = 5;

    private final OutboundMapper outboundMapper;
    private final OutboundService outboundService;
    private final NotificationService notificationService;

    // 测试环境没有 Redis 时为 null，跳过分布式锁
    @Autowired(required = false)
    private RedisLockUtils redisLockUtils;

    @Scheduled(cron = "0 0 2 * * ?")
    public void cancelTimeoutOutbound() {
        withLock("cancel", 300, () -> cancelTimeoutPickups(LocalDateTime.now()));
    }

    @Scheduled(cron = "0 0 10 * * ?")
    public void remindPendingOutbound() {
        withLock("remind", 60, () -> remindPendingPickups(LocalDateTime.now()));
    }

    /**
     * @return 取消的出库单数
     */
    public int cancelTimeoutPickups(LocalDateTime now) {
        List<Outbound> outbounds = outboundMapper.selectList(new LambdaQueryWrapper<Outbound>()
                .eq(Outbound::getStatus, OutboundStatus.PENDING_PICKUP)
                .eq(Outbound::getSource, OutboundSource.FROM_APPLY)
                .le(Outbound::getOutboundTime, now.minusDays(PICKUP_DAYS)));
        if (outbounds.isEmpty()) {
            return 0;
        }
        // 定时任务线程没有登录用户，注入系统账户，避免下游 getCurrentUserId() 报错
        boolean injected = SecurityContextHolder.getContext().getAuthentication() == null;
        if (injected) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    "system", null, Collections.singletonList(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        }
        int count = 0;
        try {
            for (Outbound outbound : outbounds) {
                try {
                    // 同一事务内：释放锁定库存 + 出库单取消 + 关联申请单取消
                    outboundService.cancelOutbound(outbound.getId(), "系统自动取消：超过7天未领取");
                    notificationService.notifyPickupTimeoutCanceled(outbound);
                    count++;
                    log.info("超过7天未领取，已自动取消: outboundNo={}", outbound.getOutboundNo());
                } catch (Exception e) {
                    log.error("自动取消出库单失败: outboundNo={}", outbound.getOutboundNo(), e);
                }
            }
        } finally {
            if (injected) {
                SecurityContextHolder.clearContext();
            }
        }
        return count;
    }

    /**
     * @return 提醒的出库单数
     */
    public int remindPendingPickups(LocalDateTime now) {
        List<Outbound> outbounds = outboundMapper.selectList(new LambdaQueryWrapper<Outbound>()
                .eq(Outbound::getStatus, OutboundStatus.PENDING_PICKUP)
                .eq(Outbound::getSource, OutboundSource.FROM_APPLY)
                .le(Outbound::getOutboundTime, now.minusDays(REMIND_AFTER_DAYS))
                .gt(Outbound::getOutboundTime, now.minusDays(PICKUP_DAYS)));
        for (Outbound outbound : outbounds) {
            try {
                long daysPassed = Duration.between(outbound.getOutboundTime(), now).toDays();
                notificationService.notifyPickupReminder(outbound, PICKUP_DAYS - daysPassed);
            } catch (Exception e) {
                log.error("发送待领取提醒失败: outboundNo={}", outbound.getOutboundNo(), e);
            }
        }
        if (!outbounds.isEmpty()) {
            log.info("待领取提醒：{} 张出库单", outbounds.size());
        }
        return outbounds.size();
    }

    private void withLock(String name, long seconds, Supplier<Integer> job) {
        if (redisLockUtils == null) {
            job.get();
            return;
        }
        String lockKey = LOCK_PREFIX + name;
        String lockValue = redisLockUtils.tryLock(lockKey, seconds);
        if (lockValue == null) {
            log.info("出库定时任务 {} 正在其他实例执行，跳过", name);
            return;
        }
        try {
            job.get();
        } finally {
            redisLockUtils.unlock(lockKey, lockValue);
        }
    }
}
