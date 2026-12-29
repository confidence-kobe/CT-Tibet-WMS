<template>
  <view class="login-container">
    <!-- 顶部装饰 -->
    <view class="login-header">
      <view class="logo-container">
        <image class="logo" src="/static/logo.png" mode="aspectFit" />
        <text class="app-name">西藏电信仓库管理系统</text>
        <text class="app-desc">CT-Tibet WMS</text>
      </view>
    </view>

    <!-- 主要内容 -->
    <view class="login-content">
      <view class="welcome-text">
        <text class="title">欢迎使用</text>
        <text class="subtitle">请使用系统账号登录</text>
      </view>

      <!-- 功能特性 -->
      <view class="features">
        <view class="feature-item">
          <text class="feature-icon">📦</text>
          <text class="feature-text">便捷物资申请</text>
        </view>
        <view class="feature-item">
          <text class="feature-icon">✅</text>
          <text class="feature-text">快速审批流程</text>
        </view>
        <view class="feature-item">
          <text class="feature-icon">📊</text>
          <text class="feature-text">实时库存查询</text>
        </view>
      </view>
    </view>

    <!-- 底部登录区域 -->
    <view class="login-footer">
      <!-- 微信免密登录中 -->
      <view v-if="autoLogging" class="auto-login">
        <text class="auto-login-text">正在通过微信自动登录...</text>
      </view>

      <!-- 账号密码登录（与 PC 端账号相同） -->
      <view v-else class="login-form">
        <input
          v-model="form.username"
          class="form-input"
          placeholder="请输入用户名"
          placeholder-class="form-placeholder"
          :disabled="loading"
        />
        <input
          v-model="form.password"
          class="form-input"
          password
          placeholder="请输入密码"
          placeholder-class="form-placeholder"
          :disabled="loading"
          @confirm="handlePasswordLogin"
        />
      </view>

      <button
        v-if="!autoLogging"
        class="login-btn"
        type="primary"
        :loading="loading"
        :disabled="loading"
        @click="handlePasswordLogin"
      >
        <text v-if="!loading">登录</text>
        <text v-else>登录中...</text>
      </button>

      <text v-if="isWechat" class="bind-tip">首次登录后会绑定当前微信，下次打开自动登录</text>

      <view class="tips">
        <text class="tip-text">登录即表示同意</text>
        <text class="tip-link">《用户协议》</text>
        <text class="tip-text">和</text>
        <text class="tip-link">《隐私政策》</text>
      </view>
    </view>
  </view>
</template>

<script>
import api from '@/api'
import { getLoginCode } from '@/utils/wechat.js'

export default {
  data() {
    return {
      loading: false,
      autoLogging: false,
      isWechat: false,
      form: {
        username: '',
        password: ''
      }
    }
  },

  methods: {
    // 账号密码登录；在微信里登录时顺便绑定当前微信
    async handlePasswordLogin() {
      const username = this.form.username.trim()
      if (!username || !this.form.password) {
        uni.showToast({ title: '请输入用户名和密码', icon: 'none' })
        return
      }
      this.loading = true
      try {
        const wxCode = await getLoginCode()
        const res = await api.auth.login({ username, password: this.form.password, wxCode })
        this.onLoginSuccess(res.data, '登录成功')
      } catch (err) {
        // 错误提示（如用户名或密码错误）已由 request.js 展示
        this.loading = false
        console.error('登录失败', err)
      }
    },

    // 打开小程序时尝试微信免密登录；没绑定或失败就显示账号密码登录
    async tryWechatLogin() {
      const code = await getLoginCode()
      if (!code) {
        return
      }
      this.autoLogging = true
      try {
        const res = await api.auth.wechatLogin(code)
        this.onLoginSuccess(res.data, '欢迎回来')
      } catch (err) {
        this.autoLogging = false
      }
    },

    onLoginSuccess(data, message) {
      const { token, user } = data
      this.$store.commit('SET_TOKEN', token)
      this.$store.commit('SET_USER_INFO', user)
      uni.showToast({ title: message, icon: 'success', duration: 800 })
      setTimeout(() => {
        this.loading = false
        uni.switchTab({ url: '/pages/index/index' })
      }, 800)
    }
  },

  onLoad() {
    // #ifdef MP-WEIXIN
    this.isWechat = true
    // #endif

    const token = uni.getStorageSync('token')
    if (token) {
      uni.switchTab({ url: '/pages/index/index' })
      return
    }
    this.tryWechatLogin()
  }
}
</script>

<style lang="scss" scoped>
.login-container {
  min-height: 100vh;
  background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 0 48rpx;
}

.login-header {
  padding-top: 120rpx;
  display: flex;
  justify-content: center;
}

.logo-container {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.logo {
  width: 160rpx;
  height: 160rpx;
  border-radius: 32rpx;
  background-color: #ffffff;
  box-shadow: 0 8rpx 32rpx rgba(0, 0, 0, 0.1);
  margin-bottom: 32rpx;
}

.app-name {
  font-size: 48rpx;
  font-weight: 600;
  color: #ffffff;
  margin-bottom: 16rpx;
}

.app-desc {
  font-size: 28rpx;
  color: rgba(255, 255, 255, 0.8);
  letter-spacing: 2rpx;
}

.login-content {
  flex: 1;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 80rpx 0;
}

.welcome-text {
  text-align: center;
  margin-bottom: 120rpx;
}

.title {
  display: block;
  font-size: 56rpx;
  font-weight: 600;
  color: #ffffff;
  margin-bottom: 24rpx;
}

.subtitle {
  display: block;
  font-size: 32rpx;
  color: rgba(255, 255, 255, 0.9);
}

.features {
  display: flex;
  justify-content: space-around;
  padding: 0 32rpx;
}

.feature-item {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.feature-icon {
  font-size: 64rpx;
  margin-bottom: 16rpx;
}

.feature-text {
  font-size: 24rpx;
  color: rgba(255, 255, 255, 0.9);
}

.login-footer {
  padding-bottom: 80rpx;
  padding-bottom: calc(80rpx + constant(safe-area-inset-bottom));
  padding-bottom: calc(80rpx + env(safe-area-inset-bottom));
}

.login-btn {
  width: 100%;
  height: 96rpx;
  background-color: #ffffff;
  color: #667eea;
  border-radius: 48rpx;
  font-size: 32rpx;
  font-weight: 500;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 8rpx 32rpx rgba(0, 0, 0, 0.15);
  border: none;

  &::after {
    border: none;
  }

  &:active {
    opacity: 0.9;
    transform: scale(0.98);
  }
}

.login-form {
  width: 100%;
  margin-bottom: 32rpx;
}

.form-input {
  width: 100%;
  height: 96rpx;
  margin-bottom: 24rpx;
  padding: 0 40rpx;
  box-sizing: border-box;
  background-color: rgba(255, 255, 255, 0.95);
  border-radius: 48rpx;
  font-size: 30rpx;
  color: #333333;
}

.form-placeholder {
  color: #999999;
}

.auto-login {
  display: flex;
  justify-content: center;
  padding: 48rpx 0;
}

.auto-login-text {
  color: #ffffff;
  font-size: 30rpx;
}

.bind-tip {
  display: block;
  text-align: center;
  color: rgba(255, 255, 255, 0.8);
  font-size: 24rpx;
  margin-top: 24rpx;
}

.wechat-btn {
  margin-top: 24rpx;
}

.tips {
  margin-top: 32rpx;
  text-align: center;
  font-size: 24rpx;
  color: rgba(255, 255, 255, 0.7);
}

.tip-text {
  color: rgba(255, 255, 255, 0.7);
}

.tip-link {
  color: #ffffff;
  text-decoration: underline;
}
</style>
