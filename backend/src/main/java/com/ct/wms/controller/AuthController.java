package com.ct.wms.controller;

import com.ct.wms.common.api.Result;
import com.ct.wms.dto.LoginRequest;
import com.ct.wms.service.AuthService;
import com.ct.wms.wechat.WechatProperties;
import java.util.HashMap;
import java.util.Map;
import com.ct.wms.vo.LoginVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import javax.annotation.security.PermitAll;

/**
 * 认证授权Controller
 *
 * @author CT Development Team
 * @since 2025-11-11
 */
@Slf4j
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Tag(name = "认证授权", description = "用户登录、退出、刷新Token等接口")
public class AuthController {

    private final AuthService authService;
    private final WechatProperties wechatProperties;

    @PostMapping("/login")
    @Operation(summary = "用户登录", description = "PC端或小程序用户登录")
    @PermitAll
    public Result<LoginVO> login(@Validated @RequestBody LoginRequest request) {
        log.info("用户登录: username={}, loginType={}", request.getUsername(), request.getLoginType());
        LoginVO loginVO = authService.login(request);
        return Result.success(loginVO, "登录成功");
    }

    @PostMapping("/logout")
    @Operation(summary = "退出登录", description = "清除用户登录状态")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        log.info("用户退出登录");
        String token = null;
        if (authorization != null && authorization.startsWith("Bearer ")) {
            token = authorization.substring(7);
        }
        authService.logout(token);
        return Result.success("退出成功");
    }

    @PostMapping("/refresh-token")
    @Operation(summary = "刷新Token", description = "使用旧Token刷新获取新Token")
    public Result<String> refreshToken(@RequestHeader("Authorization") String authorization) {
        String oldToken = authorization.substring(7); // 去掉"Bearer "前缀
        String newToken = authService.refreshToken(oldToken);
        return Result.success(newToken, "Token刷新成功");
    }

    @GetMapping("/user-info")
    @Operation(summary = "获取当前用户信息", description = "获取当前登录用户的详细信息、角色和权限")
    public Result<Object> getUserInfo() {
        log.info("获取当前用户信息");
        Object userInfo = authService.getCurrentUserInfo();
        return Result.success(userInfo);
    }

    @GetMapping("/health")
    @Operation(summary = "健康检查", description = "检查服务是否正常运行")
    public Result<String> health() {
        return Result.success("OK", "服务正常运行");
    }

    @PostMapping("/wechat-login")
    @Operation(summary = "小程序微信免密登录", description = "传 wx.login 得到的 code；微信未绑定账号时返回 code=1101")
    @PermitAll
    public Result<LoginVO> wechatLogin(@RequestBody Map<String, String> body) {
        return Result.success(authService.wechatLogin(body.get("code")), "登录成功");
    }

    @PostMapping("/wechat-unbind")
    @Operation(summary = "解除微信绑定", description = "小程序退出登录时调用，下次打开需要重新输入账号密码")
    public Result<Void> unbindWechat() {
        authService.unbindWechat();
        return Result.success("已解除微信绑定");
    }

    @GetMapping("/wechat-config")
    @Operation(summary = "微信订阅消息配置", description = "小程序请求用户订阅消息时需要的模板 ID")
    public Result<Map<String, Object>> wechatConfig() {
        Map<String, Object> result = new HashMap<>();
        Map<String, String> templates = new HashMap<>();
        if (wechatProperties.isEnabled()) {
            wechatProperties.getTemplates().forEach((key, tpl) -> {
                if (tpl != null && tpl.getId() != null && !tpl.getId().isEmpty()) {
                    templates.put(key, tpl.getId());
                }
            });
        }
        result.put("enabled", wechatProperties.isEnabled());
        result.put("templates", templates);
        return Result.success(result);
    }
}
