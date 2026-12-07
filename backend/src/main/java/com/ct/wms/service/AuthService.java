package com.ct.wms.service;

import com.ct.wms.dto.LoginRequest;
import com.ct.wms.vo.LoginVO;

/**
 * 认证Service接口
 *
 * @author CT Development Team
 * @since 2025-11-11
 */
public interface AuthService {

    /**
     * 用户登录
     *
     * @param request 登录请求
     * @return 登录响应
     */
    LoginVO login(LoginRequest request);

    /**
     * 退出登录（将token加入黑名单）
     *
     * @param token 当前token
     */
    void logout(String token);

    /**
     * 刷新Token
     *
     * @param oldToken 旧Token
     * @return 新Token
     */
    String refreshToken(String oldToken);

    /**
     * 获取当前登录用户信息
     *
     * @return 用户信息（包含user、roles、permissions）
     */
    Object getCurrentUserInfo();

    /**
     * 小程序微信免密登录：用 wx.login 的 code 找到已绑定的账号
     * 没有绑定时抛出 BusinessException(1101)，前端改为显示账号密码登录
     */
    LoginVO wechatLogin(String code);

    /**
     * 解除当前登录账号的微信绑定（小程序退出登录时调用，下次需要重新输入密码）
     */
    void unbindWechat();
}
