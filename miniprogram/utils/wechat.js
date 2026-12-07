/**
 * 微信登录 / 订阅消息工具
 *
 * - getLoginCode()：获取 wx.login 的 code（非微信小程序环境返回 null）
 * - loadWechatConfig()：预先加载订阅消息模板 ID（页面 onShow 时调用）
 * - requestSubscribe(keys)：请求用户允许接收微信通知
 *
 * 注意：微信要求 requestSubscribeMessage 必须在用户点击事件里直接调用，
 * 所以模板 ID 要提前加载好，点击时同步发起请求，不能先 await 网络请求再调用。
 */
import { $uRequest } from '@/utils/request.js'

let config = null

export function getLoginCode() {
  return new Promise((resolve) => {
    // #ifdef MP-WEIXIN
    uni.login({
      provider: 'weixin',
      success: (res) => resolve(res.code || null),
      fail: () => resolve(null)
    })
    // #endif
    // #ifndef MP-WEIXIN
    resolve(null)
    // #endif
  })
}

export function loadWechatConfig() {
  // #ifdef MP-WEIXIN
  if (config || !uni.getStorageSync('token')) {
    return Promise.resolve(config)
  }
  return $uRequest({ url: '/api/auth/wechat-config', method: 'GET', silent: true })
    .then((res) => {
      config = res.data || null
      return config
    })
    .catch(() => null)
  // #endif
  // #ifndef MP-WEIXIN
  return Promise.resolve(null)
  // #endif
}

/**
 * 请求订阅消息。keys 为模板用途：approval-result、new-apply、pickup-reminder
 * 用户拒绝或未配置模板时静默返回，不影响后续操作。
 */
export function requestSubscribe(keys) {
  return new Promise((resolve) => {
    // #ifdef MP-WEIXIN
    const templates = (config && config.enabled && config.templates) || {}
    const tmplIds = keys.map((k) => templates[k]).filter(Boolean)
    if (!tmplIds.length) {
      resolve()
      return
    }
    uni.requestSubscribeMessage({
      tmplIds,
      complete: () => resolve()
    })
    // #endif
    // #ifndef MP-WEIXIN
    resolve()
    // #endif
  })
}

export function clearWechatConfig() {
  config = null
}
