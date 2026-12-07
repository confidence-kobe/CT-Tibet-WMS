package com.ct.wms.wechat;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信小程序配置（application.yml 中 wechat.miniapp.*）
 *
 * AppSecret 属于密钥，只能通过环境变量 WECHAT_APP_SECRET 提供，不要写进代码或配置文件。
 * 没有配置 AppSecret 时，微信登录和微信推送自动关闭，账号密码登录和站内消息不受影响。
 */
@Data
@Component
@ConfigurationProperties(prefix = "wechat.miniapp")
public class WechatProperties {

    /** 小程序 AppID */
    private String appId;

    /** 小程序 AppSecret（环境变量 WECHAT_APP_SECRET） */
    private String appSecret;

    /** 点击订阅消息打开的小程序版本：developer 开发版 / trial 体验版 / formal 正式版 */
    private String miniprogramState = "formal";

    /** 订阅消息模板，key 为模板用途：approval-result、new-apply、pickup-reminder */
    private Map<String, Template> templates = new LinkedHashMap<>();

    public boolean isEnabled() {
        return StringUtils.hasText(appId) && StringUtils.hasText(appSecret);
    }

    public Template template(String key) {
        Template t = templates.get(key);
        return t != null && StringUtils.hasText(t.getId()) ? t : null;
    }

    @Data
    public static class Template {
        /** 微信公众平台「订阅消息」里选用模板后得到的模板 ID */
        private String id;
        /** 点击消息打开的页面，可用 {变量} 占位 */
        private String page;
        /**
         * 模板字段 → 内容。字段名（如 thing1、phrase2）以公众平台模板详情为准，
         * 内容里可用 {变量} 占位，见 WechatNotifier 中每种消息提供的变量
         */
        private Map<String, String> data = new LinkedHashMap<>();
    }
}
