package com.ct.wms.wechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.HashMap;
import java.util.Map;

/**
 * 调用微信服务端 API 的实现
 *
 * 文档：
 * - 登录 code2Session：https://developers.weixin.qq.com/miniprogram/dev/OpenApiDoc/user-login/code2Session.html
 * - 接口调用凭证 getStableAccessToken
 * - 发送订阅消息 subscribeMessage.send
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WechatApiClient implements WechatClient {

    private static final String API = "https://api.weixin.qq.com";

    private final WechatProperties properties;
    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate = createRestTemplate();

    /** access_token 缓存（有效期 2 小时，提前 5 分钟刷新） */
    private volatile String accessToken;
    private volatile long accessTokenExpireAt;

    private static RestTemplate createRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        return new RestTemplate(factory);
    }

    @Override
    public String code2OpenId(String code) {
        requireEnabled();
        String url = UriComponentsBuilder.fromHttpUrl(API + "/sns/jscode2session")
                .queryParam("appid", properties.getAppId())
                .queryParam("secret", properties.getAppSecret())
                .queryParam("js_code", code)
                .queryParam("grant_type", "authorization_code")
                .toUriString();
        JsonNode res = getJson(url);
        if (res.hasNonNull("errcode") && res.get("errcode").asInt() != 0) {
            log.warn("微信 code2Session 失败: errcode={}, errmsg={}", res.get("errcode"), res.path("errmsg").asText());
            throw new WechatException("微信登录凭证无效，请重试");
        }
        String openId = res.path("openid").asText(null);
        if (openId == null) {
            throw new WechatException("微信登录失败，请重试");
        }
        return openId;
    }

    @Override
    public boolean sendSubscribeMessage(String openId, String templateId, String page, Map<String, String> data) {
        if (!properties.isEnabled()) {
            return false;
        }
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("touser", openId);
            body.put("template_id", templateId);
            if (page != null) {
                body.put("page", page);
            }
            body.put("miniprogram_state", properties.getMiniprogramState());
            body.put("lang", "zh_CN");
            Map<String, Object> fields = new HashMap<>();
            data.forEach((k, v) -> fields.put(k, java.util.Collections.singletonMap("value", v)));
            body.put("data", fields);

            JsonNode res = postJson(API + "/cgi-bin/message/subscribe/send?access_token=" + getAccessToken(), body);
            int errcode = res.path("errcode").asInt(0);
            if (errcode == 40001 || errcode == 42001) {
                // access_token 失效，清缓存，下次重新获取
                accessToken = null;
            }
            if (errcode != 0) {
                // 43101 = 用户没有订阅或订阅次数已用完，属于正常情况
                log.info("微信订阅消息未发送: errcode={}, errmsg={}", errcode, res.path("errmsg").asText());
                return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("发送微信订阅消息失败: {}", e.getMessage());
            return false;
        }
    }

    private synchronized String getAccessToken() {
        if (accessToken != null && System.currentTimeMillis() < accessTokenExpireAt) {
            return accessToken;
        }
        Map<String, Object> body = new HashMap<>();
        body.put("grant_type", "client_credential");
        body.put("appid", properties.getAppId());
        body.put("secret", properties.getAppSecret());
        JsonNode res = postJson(API + "/cgi-bin/stable_token", body);
        String token = res.path("access_token").asText(null);
        if (token == null) {
            throw new WechatException("获取微信 access_token 失败: " + res.path("errmsg").asText());
        }
        accessToken = token;
        accessTokenExpireAt = System.currentTimeMillis() + (res.path("expires_in").asLong(7200) - 300) * 1000;
        return token;
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new WechatException("系统未配置微信小程序，暂不支持微信登录");
        }
    }

    private JsonNode getJson(String url) {
        try {
            // 微信接口返回的 Content-Type 是 text/plain，按字节读取再解析
            return objectMapper.readTree(restTemplate.getForObject(url, byte[].class));
        } catch (Exception e) {
            log.warn("调用微信接口失败: {}", e.getMessage());
            throw new WechatException("连接微信服务器失败，请稍后重试");
        }
    }

    private JsonNode postJson(String url, Object body) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            // 用字节收发，避免默认字符集把中文模板内容变成乱码
            byte[] json = objectMapper.writeValueAsBytes(body);
            return objectMapper.readTree(restTemplate.postForObject(url, new HttpEntity<>(json, headers), byte[].class));
        } catch (WechatException e) {
            throw e;
        } catch (Exception e) {
            log.warn("调用微信接口失败: {}", e.getMessage());
            throw new WechatException("连接微信服务器失败，请稍后重试");
        }
    }
}
