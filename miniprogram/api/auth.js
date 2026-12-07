/**
 * 认证授权相关API
 */
import { $uRequest } from '@/utils/request.js'

/**
 * 用户登录
 * @param {Object} data - 登录信息
 * @param {string} data.username - 用户名
 * @param {string} data.password - 密码
 * @param {number} data.loginType - 登录类型：1=PC端 2=小程序
 * @returns {Promise} 返回token和用户信息
 */
export function login(data) {
  return $uRequest({
    url: '/api/auth/login',
    method: 'POST',
    data: {
      ...data,
      loginType: 'PASSWORD'
    }
  })
}

/**
 * 微信免密登录（静默请求，失败不弹提示）
 * 微信还没绑定账号时返回 code=1101，此时显示账号密码登录
 * @param {string} code - wx.login 得到的登录凭证
 */
export function wechatLogin(code) {
  return $uRequest({
    url: '/api/auth/wechat-login',
    method: 'POST',
    data: { code },
    silent: true
  })
}

/**
 * 解除当前账号的微信绑定（退出登录时调用）
 */
export function wechatUnbind() {
  return $uRequest({
    url: '/api/auth/wechat-unbind',
    method: 'POST',
    silent: true
  })
}

/**
 * 刷新Token
 * @returns {Promise} 返回新的token
 */
export function refreshToken() {
  return $uRequest({
    url: '/api/auth/refresh-token',
    method: 'POST'
  })
}

/**
 * 退出登录
 * @returns {Promise} 返回退出结果
 */
export function logout() {
  return $uRequest({
    url: '/api/auth/logout',
    method: 'POST'
  })
}

/**
 * 获取当前用户信息
 * @returns {Promise} 返回用户详细信息
 */
export function getCurrentUser() {
  return $uRequest({
    url: '/api/auth/user-info',
    method: 'GET'
  })
}

export default {
  login,
  wechatLogin,
  wechatUnbind,
  refreshToken,
  logout,
  getCurrentUser
}
