package com.ct.wms.wechat;

import java.util.Map;

/**
 * 微信服务端接口
 */
public interface WechatClient {

    /**
     * 用 wx.login 得到的 code 换取 openid
     *
     * @return openid；code 无效或微信未配置时抛 WechatException
     */
    String code2OpenId(String code);

    /**
     * 发送订阅消息
     *
     * @return 是否发送成功（用户没有订阅、模板错误等返回 false，不抛异常）
     */
    boolean sendSubscribeMessage(String openId, String templateId, String page, Map<String, String> data);

    class WechatException extends RuntimeException {
        public WechatException(String message) {
            super(message);
        }
    }
}
