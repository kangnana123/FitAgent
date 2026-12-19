<script setup lang="ts">
import { ref } from 'vue'

import Chat from './Chat.vue'
import VideoUpload from './VideoUpload.vue'

const uploading = ref(false)
const userId = ref(0)

const chatting = ref(false)

function expired() {
  uploading.value = false
  chatting.value = false
  signedIn.value = ''
  error.value = '请先登录'
}

const registering = ref(false)
const username = ref('')
const password = ref('')
const confirmation = ref('')
const busy = ref(false)
const notice = ref('')
const error = ref('')
const signedIn = ref('')

function switchMode() {
  registering.value = !registering.value
  password.value = confirmation.value = notice.value = error.value = ''
}

async function submit() {
  if (busy.value) return
  notice.value = error.value = ''
  if (registering.value && password.value !== confirmation.value) {
    error.value = '两次输入的密码不一致'
    return
  }
  busy.value = true
  try {
    const action = registering.value ? 'register' : 'login'
    const response = await fetch('/api/auth/' + action, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: username.value, password: password.value })
    })
    const data = await response.json()
    if (!response.ok) {
      const messages: Record<string, string> = {
        '400:INVALID_REQUEST': '请求格式或用户名、密码不符合要求',
        '409:USERNAME_EXISTS': '用户名已存在',
        '401:INVALID_CREDENTIALS': '用户名或密码错误'
      }
      error.value = messages[response.status + ':' + data.code] ?? '服务异常，请稍后重试'
      return
    }
    username.value = data.username
    password.value = ''
    if (registering.value) {
      switchMode()
      notice.value = '注册成功，请输入密码登录'
    } else {
      userId.value = data.id
      signedIn.value = data.username
    }
  } catch {
    error.value = '暂时无法连接服务，请稍后重试'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <main :class="{ chatting }">
    <strong><span>◢</span> FitAgent</strong>
    <Chat v-if="chatting" @back="chatting = false" @expired="expired" />
    <VideoUpload v-else-if="uploading" :user-id="userId" @back="uploading = false" @expired="expired" />
    <section v-else-if="signedIn">
      <h1>欢迎回来，{{ signedIn }}</h1>
      <button @click="chatting = true">正常对话<small>流式回答，支持私人知识库检索 →</small></button>
      <button @click="uploading = true">健身视频分析<small>上传训练视频，支持断点续传 →</small></button>
    </section>
    <form v-else @submit.prevent="submit">
      <h1>{{ registering ? '创建账号' : '登录' }}</h1>
      <p v-if="notice" role="status">{{ notice }}</p>
      <label>用户名
        <input v-model="username" autocomplete="username" placeholder="1～64 个字符，区分大小写" required :disabled="busy">
      </label>
      <label>密码
        <input v-model="password" type="password" :autocomplete="registering ? 'new-password' : 'current-password'"
               placeholder="8～128 个字符，不能全为空白" required :disabled="busy">
      </label>
      <label v-if="registering">确认密码
        <input v-model="confirmation" type="password" autocomplete="new-password" required :disabled="busy">
      </label>
      <p v-if="error" role="alert">{{ error }}</p>
      <button :disabled="busy">{{ busy ? '提交中…' : registering ? '注册' : '登录' }}</button>
      <button type="button" :disabled="busy" @click="switchMode">
        {{ registering ? '已有账号？去登录' : '没有账号？去注册' }}
      </button>
    </form>
  </main>
</template>

<style>
* { box-sizing: border-box; }
body { margin: 0; background: #edf4ef; color: #142f27; font-family: system-ui, sans-serif; }
#app { min-height: 100dvh; display: grid; place-items: center; padding: 20px; }
main { width: min(100%, 420px); background: white; border-radius: 24px; padding: clamp(24px, 6vw, 42px);
       box-shadow: 0 18px 60px #10392a12; overflow-wrap: anywhere; }
strong { font-size: 21px; letter-spacing: -1px; }
span, p { color: #087452; }
h1 { margin: 32px 0 24px; }
label { display: block; margin: 18px 0; font-size: 14px; }
input, button { width: 100%; padding: 14px; margin-top: 8px; border-radius: 10px; font-size: 16px; }
input { border: 1px solid #cad8d1; outline-color: #087452; }
button { cursor: pointer; border: none; background: #124d3b; color: white; font-weight: bold; }
button[type=button] { background: transparent; color: #126148; font-size: 14px; }
button:hover { opacity: .85; }
button:disabled { opacity: .6; cursor: wait; }
[role=alert] { color: #ae2e25; }
main.chatting { width: min(100%, 760px); padding: 24px; }
section button { padding: 22px; text-align: left; border-radius: 16px; }
section small { display: block; margin-top: 8px; font-weight: normal; }
section button:disabled { background: #edf4ef; color: #142f27; cursor: default; }
</style>
