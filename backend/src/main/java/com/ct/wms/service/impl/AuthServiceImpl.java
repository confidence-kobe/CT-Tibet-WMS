package com.ct.wms.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ct.wms.common.exception.BusinessException;
import com.ct.wms.dto.LoginRequest;
import com.ct.wms.entity.Dept;
import com.ct.wms.entity.Role;
import com.ct.wms.entity.User;
import com.ct.wms.mapper.DeptMapper;
import com.ct.wms.mapper.RoleMapper;
import com.ct.wms.mapper.UserMapper;
import com.ct.wms.service.AuthService;
import com.ct.wms.common.enums.UserStatus;
import com.ct.wms.utils.JwtUtils;
import com.ct.wms.wechat.WechatClient;
import com.ct.wms.wechat.WechatProperties;
import com.ct.wms.utils.RedisUtils;
import com.ct.wms.vo.LoginVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 认证Service实现类
 *
 * @author CT Development Team
 * @since 2025-11-11
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private static final String LOGIN_FAIL_PREFIX = "login:fail:";
    private static final String TOKEN_BLACKLIST_PREFIX = "token:blacklist:";
    private static final int MAX_LOGIN_FAIL = 5;
    private static final long LOGIN_LOCK_SECONDS = 15 * 60L; // 15分钟

    private final AuthenticationManager authenticationManager;
    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final DeptMapper deptMapper;
    private final JwtUtils jwtUtils;
    private final Environment environment;
    private final WechatClient wechatClient;
    private final WechatProperties wechatProperties;

    /** 微信未绑定账号 */
    public static final int CODE_WECHAT_NOT_BOUND = 1101;

    @Value("${jwt.expiration}")
    private Long jwtExpiration;

    // 测试环境通过 autoconfigure.exclude 禁用 Redis，生产环境 Redis 必须可用
    @Autowired(required = false)
    private RedisUtils redisUtils;

    @Override
    public LoginVO login(LoginRequest request) {
        String username = request.getUsername();

        // 检查登录失败次数（防暴力破解）
        // 生产环境 Redis 不可用时 fail-closed，防止防护静默失效；测试环境 redisUtils 为 null 时跳过
        if (redisUtils != null) {
            Object failCount = redisUtils.get(LOGIN_FAIL_PREFIX + username);
            if (failCount != null && ((Integer) failCount) >= MAX_LOGIN_FAIL) {
                throw new BadCredentialsException("登录失败次数过多，账号已被锁定15分钟，请稍后重试");
            }
        } else if (isProductionProfile()) {
            log.error("Redis 不可用，拒绝登录请求以保障安全");
            throw new BadCredentialsException("服务暂时不可用，请联系管理员");
        }

        // 认证用户
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(username, request.getPassword())
            );
        } catch (AuthenticationException e) {
            // 记录失败次数，然后重新抛出让 GlobalExceptionHandler 处理（返回 HTTP 401）
            recordLoginFail(username);
            throw e;
        }

        // 设置到Security上下文
        SecurityContextHolder.getContext().setAuthentication(authentication);

        // 查询用户完整信息
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username)
        );

        if (user == null) {
            throw new BusinessException(401, "用户不存在");
        }

        // 查询角色信息
        Role role = roleMapper.selectById(user.getRoleId());
        if (role == null) {
            throw new BusinessException(401, "用户角色不存在");
        }

        // 生成JWT Token
        String token = jwtUtils.generateToken(user.getId(), user.getUsername());

        // 登录成功：清除失败计数、更新登录时间和IP
        clearLoginFail(username);
        updateLoginInfo(user.getId());

        // 小程序首次用账号密码登录时顺便绑定微信，之后打开小程序可免密登录
        if (StringUtils.hasText(request.getWxCode())) {
            bindWechat(user, request.getWxCode());
        }

        // 构建响应
        LoginVO.UserInfo userInfo = buildUserInfo(user, role);

        return LoginVO.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(jwtExpiration)
                .user(userInfo)
                .build();
    }

    @Override
    public void logout(String token) {
        // 将token加入Redis黑名单，TTL为token剩余有效期
        if (token != null && !token.isEmpty() && redisUtils != null) {
            long remainingSeconds = jwtUtils.getExpirationInSeconds(token);
            if (remainingSeconds > 0) {
                redisUtils.set(TOKEN_BLACKLIST_PREFIX + token, "true", remainingSeconds);
                log.info("Token已加入黑名单，剩余有效期: {}秒", remainingSeconds);
            }
        }
        // 清除Security上下文
        SecurityContextHolder.clearContext();
    }

    @Override
    public String refreshToken(String oldToken) {
        if (jwtUtils.isTokenExpired(oldToken)) {
            throw new BusinessException(401, "Token已过期");
        }
        if (redisUtils != null && Boolean.TRUE.equals(
                redisUtils.hasKey(TOKEN_BLACKLIST_PREFIX + oldToken))) {
            throw new BusinessException(401, "Token已失效，请重新登录");
        }
        return jwtUtils.refreshToken(oldToken);
    }

    @Override
    public Object getCurrentUserInfo() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new BusinessException(401, "未登录或登录已过期");
        }

        String username = authentication.getName();

        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username)
        );

        if (user == null) {
            throw new BusinessException(401, "用户不存在");
        }

        Role role = roleMapper.selectById(user.getRoleId());
        if (role == null) {
            throw new BusinessException(401, "用户角色不存在");
        }

        LoginVO.UserInfo userInfo = buildUserInfo(user, role);

        Map<String, Object> result = new HashMap<>();
        result.put("user", userInfo);
        result.put("roles", Arrays.asList(role.getRoleCode()));
        result.put("permissions", Collections.emptyList());

        return result;
    }

    // ==================== 私有方法 ====================

    /**
     * 构建返回给前端的用户信息（登录和获取当前用户共用）
     */
    @Override
    public LoginVO wechatLogin(String code) {
        if (!StringUtils.hasText(code)) {
            throw new BusinessException(400, "缺少微信登录凭证");
        }
        String openId;
        try {
            openId = wechatClient.code2OpenId(code);
        } catch (WechatClient.WechatException e) {
            throw new BusinessException(CODE_WECHAT_NOT_BOUND, e.getMessage());
        }
        User user = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getWechatOpenid, openId));
        if (user == null) {
            throw new BusinessException(CODE_WECHAT_NOT_BOUND, "该微信还没有绑定账号，请用账号密码登录一次完成绑定");
        }
        if (user.getStatus() == UserStatus.DISABLED) {
            throw new BusinessException(403, "账号已停用，请联系管理员");
        }
        Role role = roleMapper.selectById(user.getRoleId());
        if (role == null) {
            throw new BusinessException(401, "用户角色不存在");
        }
        String token = jwtUtils.generateToken(user.getId(), user.getUsername());
        updateLoginInfo(user.getId());
        log.info("微信免密登录: userId={}", user.getId());
        return LoginVO.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(jwtExpiration)
                .user(buildUserInfo(user, role))
                .build();
    }

    @Override
    public void unbindWechat() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            return;
        }
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getUsername, authentication.getName())
                .set(User::getWechatOpenid, null));
        log.info("解除微信绑定: username={}", authentication.getName());
    }

    /**
     * 绑定微信。一个微信只能绑定一个账号：如果这个微信之前绑定了别的账号，转到当前账号
     * （能输对当前账号密码，说明是本人在用这台手机）。绑定失败不影响本次登录。
     */
    private void bindWechat(User user, String code) {
        if (!wechatProperties.isEnabled()) {
            return;
        }
        try {
            String openId = wechatClient.code2OpenId(code);
            if (openId.equals(user.getWechatOpenid())) {
                return;
            }
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getWechatOpenid, openId)
                    .ne(User::getId, user.getId())
                    .set(User::getWechatOpenid, null));
            userMapper.update(null, new LambdaUpdateWrapper<User>()
                    .eq(User::getId, user.getId())
                    .set(User::getWechatOpenid, openId));
            user.setWechatOpenid(openId);
            log.info("绑定微信成功: userId={}", user.getId());
        } catch (Exception e) {
            log.warn("绑定微信失败（不影响登录）: userId={}, {}", user.getId(), e.getMessage());
        }
    }

    private LoginVO.UserInfo buildUserInfo(User user, Role role) {
        Dept dept = user.getDeptId() != null ? deptMapper.selectById(user.getDeptId()) : null;
        return LoginVO.UserInfo.builder()
                .id(user.getId())
                .username(user.getUsername())
                .realName(user.getRealName())
                .phone(user.getPhone())
                .email(user.getEmail())
                .deptId(user.getDeptId())
                .deptName(dept != null ? dept.getDeptName() : null)
                .roleId(user.getRoleId())
                .roleName(role.getRoleName())
                .roleCode(role.getRoleCode())
                .avatar(user.getAvatar())
                .lastLoginTime(user.getLastLoginTime())
                .lastLoginIp(user.getLastLoginIp())
                .wechatBound(StringUtils.hasText(user.getWechatOpenid()))
                .build();
    }

    private boolean isProductionProfile() {
        return Arrays.asList(environment.getActiveProfiles()).contains("prod");
    }

    private void recordLoginFail(String username) {
        if (redisUtils == null) {
            return;
        }
        String key = LOGIN_FAIL_PREFIX + username;
        Object current = redisUtils.get(key);
        if (current == null) {
            redisUtils.set(key, 1, LOGIN_LOCK_SECONDS);
        } else {
            redisUtils.incr(key, 1);
            // 重置TTL
            redisUtils.expire(key, LOGIN_LOCK_SECONDS);
        }
    }

    private void clearLoginFail(String username) {
        if (redisUtils != null) {
            redisUtils.delete(LOGIN_FAIL_PREFIX + username);
        }
    }

    private void updateLoginInfo(Long userId) {
        try {
            String ip = null;
            ServletRequestAttributes attrs =
                    (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attrs != null) {
                HttpServletRequest req = attrs.getRequest();
                ip = req.getHeader("X-Forwarded-For");
                if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
                    ip = req.getHeader("X-Real-IP");
                }
                if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
                    ip = req.getRemoteAddr();
                }
                // 取第一个IP（X-Forwarded-For可能包含多个）
                if (ip != null && ip.contains(",")) {
                    ip = ip.split(",")[0].trim();
                }
            }

            LambdaUpdateWrapper<User> update = new LambdaUpdateWrapper<>();
            update.eq(User::getId, userId)
                  .set(User::getLastLoginTime, LocalDateTime.now())
                  .set(User::getLastLoginIp, ip);
            userMapper.update(null, update);
        } catch (Exception e) {
            log.warn("更新登录信息失败: userId={}", userId, e);
        }
    }
}
