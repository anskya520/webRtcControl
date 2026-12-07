<template>
  <div class="monitor-page">
    <div class="page-header">
      <h1>
        <el-icon><VideoCamera /></el-icon>
        设备监控 - {{ deviceId }}
      </h1>
      <div class="header-actions">
        <el-button-group>
          <el-button :type="isConnected ? 'success' : 'danger'" size="small">
            {{ isConnected ? '已连接' : '未连接' }}
          </el-button>
          <el-button @click="goBack" size="small">
            <el-icon><Back /></el-icon>
            返回
          </el-button>
        </el-button-group>
      </div>
    </div>

    <div class="monitor-container">
      <!-- 屏幕画面区域 -->
      <el-card class="screen-card" shadow="hover">
        <template #header>
          <div class="screen-header">
            <span>实时画面</span>
            <el-radio-group v-model="quality" size="small" @change="changeQuality">
              <el-radio-button label="low">低</el-radio-button>
              <el-radio-button label="medium">中</el-radio-button>
              <el-radio-button label="high">高</el-radio-button>
            </el-radio-group>
          </div>
        </template>

        <div class="screen-container" @click="handleScreenClick">
          <canvas
            ref="screenCanvas"
            class="screen-canvas"
            :width="canvasWidth"
            :height="canvasHeight"
          />
          <div v-if="!isConnected" class="screen-overlay">
            <el-icon :size="48" class="offline-icon"><CircleClose /></el-icon>
            <p>设备未连接</p>
            <el-button type="primary" @click="reconnect">重新连接</el-button>
          </div>
        </div>

        <!-- 截图按钮 -->
        <div class="screen-actions">
          <el-button type="primary" @click="takeScreenshot" :loading="screenshotLoading">
            <el-icon><Camera /></el-icon>
            截图
          </el-button>
        </div>
      </el-card>

      <!-- 控制面板 -->
      <el-card class="control-card" shadow="hover">
        <template #header>
          <span>远程控制</span>
        </template>

        <div class="control-section">
          <h4>导航按键</h4>
          <div class="nav-buttons">
            <el-button @click="pressKey(4)" circle size="large">
              <el-icon><Back /></el-icon>
            </el-button>
            <el-button @click="pressKey(3)" circle size="large">
              <el-icon><HomeFilled /></el-icon>
            </el-button>
            <el-button @click="pressKey(82)" circle size="large">
              <el-icon><Menu /></el-icon>
            </el-button>
          </div>
        </div>

        <div class="control-section">
          <h4>音量控制</h4>
          <div class="volume-buttons">
            <el-button @click="pressKey(24)" circle>
              <el-icon><Plus /></el-icon>
            </el-button>
            <el-button @click="pressKey(25)" circle>
              <el-icon><Minus /></el-icon>
            </el-button>
          </div>
        </div>

        <div class="control-section">
          <h4>文字输入</h4>
          <el-input
            v-model="inputText"
            placeholder="输入文字发送到设备"
            @keyup.enter="sendText"
          >
            <template #append>
              <el-button @click="sendText">
                <el-icon><Promotion /></el-icon>
              </el-button>
            </template>
          </el-input>
        </div>
      </el-card>

      <!-- 设备信息 -->
      <el-card class="info-card" shadow="hover">
        <template #header>
          <span>设备信息</span>
        </template>
        <div v-if="deviceInfo" class="device-info">
          <el-descriptions :column="1" border>
            <el-descriptions-item label="型号">{{ deviceInfo.model }}</el-descriptions-item>
            <el-descriptions-item label="厂商">{{ deviceInfo.manufacturer }}</el-descriptions-item>
            <el-descriptions-item label="Android版本">{{ deviceInfo.android_version }}</el-descriptions-item>
            <el-descriptions-item label="IP地址">{{ deviceInfo.ip }}:{{ deviceInfo.port }}</el-descriptions-item>
            <el-descriptions-item label="分辨率">{{ deviceInfo.screenWidth }} x {{ deviceInfo.screenHeight }}</el-descriptions-item>
          </el-descriptions>
        </div>
      </el-card>

      <!-- 实时日志 -->
      <el-card class="log-card" shadow="hover">
        <template #header>
          <div class="log-header">
            <span>实时日志 <el-badge :value="logs.length" :max="999" type="info" /></span>
            <div class="log-header-actions">
              <el-switch v-model="autoScroll" size="small" active-text="自动滚动" />
              <el-button size="small" @click="clearLogs">清空</el-button>
            </div>
          </div>
        </template>
        <div class="log-container" ref="logContainer">
          <div v-for="(log, index) in logs" :key="index" class="log-entry" :class="'log-level-' + log.level.toLowerCase()">
            <span class="log-time">{{ formatTime(log.timestamp) }}</span>
            <span class="log-level-badge">{{ log.level }}</span>
            <span class="log-tag" v-if="log.tag">[{{ log.tag }}]</span>
            <span class="log-message">{{ log.message }}</span>
          </div>
          <div v-if="logs.length === 0" class="log-empty">
            <el-icon :size="24"><Document /></el-icon>
            <p>暂无日志，等待设备推送...</p>
          </div>
        </div>
      </el-card>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import axios from 'axios'

const route = useRoute()
const router = useRouter()
const deviceId = computed(() => route.params.deviceId as string)

// 状态
const isConnected = ref(false)
const quality = ref('medium')
const inputText = ref('')
const screenshotLoading = ref(false)
const deviceInfo = ref<any>(null)
const frameCount = ref(0)

// 日志
interface LogEntry {
  timestamp: string
  level: string
  tag: string
  message: string
}
const logs = ref<LogEntry[]>([])
const autoScroll = ref(true)
const logContainer = ref<HTMLDivElement>()

// Canvas
const screenCanvas = ref<HTMLCanvasElement>()
const canvasWidth = ref(1280)
const canvasHeight = ref(720)

// WebSocket
let ws: WebSocket | null = null
let ctx: CanvasRenderingContext2D | null = null
let reconnectTimer: ReturnType<typeof setInterval>
let heartbeatTimer: ReturnType<typeof setInterval>

// 初始化WebSocket连接
const connectWebSocket = () => {
  const wsUrl = `${window.location.protocol === 'https:' ? 'wss:' : 'ws:'}//${window.location.host}/ws?type=client`
  
  ws = new WebSocket(wsUrl)
  ws.binaryType = 'blob'  // 关键：设置二进制类型为blob，否则默认arraybuffer无法匹配instanceof Blob
  
  ws.onopen = () => {
    console.log('[Monitor] WebSocket连接成功')
    isConnected.value = true
    
    // 订阅设备屏幕流
    ws?.send(JSON.stringify({
      type: 'subscribe_device',
      deviceId: deviceId.value,
      stream: 'screen',
      quality: quality.value
    }))
    console.log('[Monitor] 已发送屏幕流订阅:', deviceId.value)
    
    // 订阅设备日志流
    ws?.send(JSON.stringify({
      type: 'subscribe_device',
      deviceId: deviceId.value,
      stream: 'logs'
    }))
    console.log('[Monitor] 已发送日志流订阅:', deviceId.value)
  }
  
  ws.onmessage = (event) => {
    if (event.data instanceof Blob) {
      // 二进制帧（JPEG截图）
      handleBinaryFrame(event.data)
    } else {
      try {
        const message = JSON.parse(event.data)
        handleJsonMessage(message)
      } catch (e) {
        console.warn('[Monitor] 收到无法解析的消息:', event.data)
      }
    }
  }
  
  ws.onclose = () => {
    console.log('[Monitor] WebSocket断开')
    isConnected.value = false
  }
  
  ws.onerror = (error) => {
    console.error('[Monitor] WebSocket错误:', error)
    isConnected.value = false
  }
}

const handleBinaryFrame = (blob: Blob) => {
  frameCount.value++
  if (frameCount.value === 1 || frameCount.value % 30 === 0) {
    console.log(`[Monitor] 收到屏幕帧 #${frameCount.value}, 大小: ${blob.size} bytes`)
  }
  const url = URL.createObjectURL(blob)
  const img = new Image()
  img.onload = () => {
    if (!ctx) {
      ctx = screenCanvas.value?.getContext('2d')
    }
    // 按实际图片尺寸调整canvas
    if (img.width !== canvasWidth.value || img.height !== canvasHeight.value) {
      canvasWidth.value = img.width
      canvasHeight.value = img.height
    }
    ctx?.drawImage(img, 0, 0, canvasWidth.value, canvasHeight.value)
    URL.revokeObjectURL(url)
  }
  img.onerror = (e) => {
    console.error('[Monitor] 屏幕帧图片加载失败:', e)
    URL.revokeObjectURL(url)
  }
  img.src = url
}

const handleJsonMessage = (message: any) => {
  switch (message.type) {
    case 'connected':
      console.log('[Monitor] 服务器确认连接:', message.message)
      break
    case 'screen_started':
      ElMessage.success('屏幕流已启动')
      console.log('[Monitor] 屏幕流已启动')
      break
    case 'logs_started':
      console.log('[Monitor] 日志流已启动', message)
      ElMessage.success(`日志流已启动${message.buffered ? '，缓冲 ' + message.buffered + ' 条' : ''}`)
      break
    case 'log_entry':
      addLog(message.data || message)
      break
    case 'heartbeat':
    case 'pong':
      // 心跳响应
      break
    case 'error':
      ElMessage.error(message.message)
      console.error('[Monitor] 服务器错误:', message.message)
      break
    default:
      console.log('[Monitor] 未知消息类型:', message.type, message)
  }
}

const addLog = (data: any) => {
  if (typeof data === 'string') {
    data = { message: data, level: 'I', tag: 'system', timestamp: new Date().toISOString() }
  }
  const entry: LogEntry = {
    timestamp: data.timestamp || new Date().toISOString(),
    level: (data.level || 'I').toString().toUpperCase(),
    tag: (data.tag || '').toString(),
    message: (data.message || '').toString()
  }
  logs.value.push(entry)
  // 保留最近200条
  if (logs.value.length > 200) {
    logs.value = logs.value.slice(-200)
  }
  if (autoScroll.value) {
    nextTick(() => {
      const container = logContainer.value
      if (container) container.scrollTop = container.scrollHeight
    })
  }
}

const clearLogs = () => {
  logs.value = []
}

const formatTime = (ts: string) => {
  try {
    return new Date(ts).toLocaleTimeString('zh-CN', { hour12: false })
  } catch {
    return ts
  }
}

const handleScreenClick = (e: MouseEvent) => {
  if (!isConnected.value || !screenCanvas.value) return
  
  const rect = screenCanvas.value.getBoundingClientRect()
  const x = (e.clientX - rect.left) * (canvasWidth.value / rect.width)
  const y = (e.clientY - rect.top) * (canvasHeight.value / rect.height)
  
  // 发送点击指令
  ws?.send(JSON.stringify({
    type: 'control',
    action: 'tap',
    x, y,
    duration: 100
  }))
  
  ElMessage.success(`已发送点击: (${Math.round(x)}, ${Math.round(y)})`)
}

const pressKey = (keyCode: number) => {
  ws?.send(JSON.stringify({
    type: 'control',
    action: 'key',
    keyCode
  }))
}

const sendText = () => {
  if (!inputText.value) return
  ws?.send(JSON.stringify({
    type: 'control',
    action: 'input',
    text: inputText.value
  }))
  inputText.value = ''
  ElMessage.success('文字已发送')
}

const changeQuality = () => {
  if (isConnected.value) {
    ws?.send(JSON.stringify({
      type: 'subscribe_device',
      deviceId: deviceId.value,
      stream: 'screen',
      quality: quality.value
    }))
  }
}

const takeScreenshot = () => {
  const canvas = screenCanvas.value
  if (!canvas || !isConnected.value) {
    ElMessage.warning('暂无画面可截图')
    return
  }
  try {
    screenshotLoading.value = true
    const url = canvas.toDataURL('image/jpeg', 0.92)
    const a = document.createElement('a')
    a.href = url
    a.download = `screenshot_${deviceId.value}_${Date.now()}.jpg`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    ElMessage.success('截图已保存')
  } catch (error) {
    console.error('[Monitor] 截图失败:', error)
    ElMessage.error('截图失败')
  } finally {
    screenshotLoading.value = false
  }
}

const reconnect = () => {
  connectWebSocket()
}

const goBack = () => {
  router.push('/devices')
}

const fetchDeviceInfo = async () => {
  try {
    const response = await axios.get(`/api/devices/${deviceId.value}`)
    deviceInfo.value = response.data.device
  } catch (error) {
    console.error('获取设备信息失败:', error)
  }
}

onMounted(() => {
  connectWebSocket()
  fetchDeviceInfo()
  
  // 心跳
  heartbeatTimer = setInterval(() => {
    ws?.send(JSON.stringify({ type: 'ping' }))
  }, 30000)
  
  // 自动重连
  reconnectTimer = setInterval(() => {
    if (!isConnected.value) {
      connectWebSocket()
    }
  }, 10000)
})

onUnmounted(() => {
  clearInterval(heartbeatTimer)
  clearInterval(reconnectTimer)
  ws?.close()
})
</script>

<style scoped>
.monitor-page {
  padding: 0;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}

.page-header h1 {
  font-size: 20px;
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 8px;
}

.monitor-container {
  display: grid;
  grid-template-columns: 1fr 300px;
  grid-template-rows: auto auto 320px;
  gap: 20px;
}

.screen-card {
  grid-row: 1 / 3;
}

.screen-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.screen-container {
  position: relative;
  background: #000;
  border-radius: 8px;
  overflow: hidden;
  aspect-ratio: 16/9;
  cursor: crosshair;
}

.screen-canvas {
  width: 100%;
  height: 100%;
  display: block;
}

.screen-overlay {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  background: rgba(0, 0, 0, 0.8);
  color: #fff;
  gap: 16px;
}

.offline-icon {
  color: #f56c6c;
}

.screen-actions {
  margin-top: 12px;
  text-align: center;
}

.control-card {
  .control-section {
    margin-bottom: 16px;
    
    h4 {
      font-size: 14px;
      color: #606266;
      margin-bottom: 8px;
    }
  }
}

.nav-buttons, .volume-buttons {
  display: flex;
  gap: 8px;
  justify-content: center;
}

.device-info {
  font-size: 13px;
}

/* 日志面板 */
.log-card {
  grid-column: 1 / 3;
  grid-row: 3;
}

.log-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.log-header-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.log-container {
  height: 260px;
  overflow-y: auto;
  background: #1e1e1e;
  border-radius: 8px;
  padding: 8px 12px;
  font-family: 'Consolas', 'Monaco', monospace;
  font-size: 12px;
  line-height: 1.6;
}

.log-entry {
  display: flex;
  gap: 6px;
  padding: 2px 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.05);
  color: #d4d4d4;
}

.log-time {
  color: #888;
  flex-shrink: 0;
  white-space: nowrap;
}

.log-level-badge {
  flex-shrink: 0;
  width: 18px;
  text-align: center;
  font-weight: bold;
  border-radius: 3px;
}

.log-level-v, .log-level-v {
  color: #6a9955;
}
.log-level-v .log-level-badge { background: #6a9955; color: #000; }

.log-level-d {
  color: #569cd6;
}
.log-level-d .log-level-badge { background: #569cd6; color: #000; }

.log-level-i {
  color: #d4d4d4;
}
.log-level-i .log-level-badge { background: #888; color: #000; }

.log-level-w {
  color: #dcdcaa;
}
.log-level-w .log-level-badge { background: #dcdcaa; color: #000; }

.log-level-e {
  color: #f44747;
}
.log-level-e .log-level-badge { background: #f44747; color: #fff; }

.log-tag {
  color: #c586c0;
  flex-shrink: 0;
}

.log-message {
  color: #d4d4d4;
  word-break: break-all;
}

.log-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  height: 100%;
  color: #666;
  gap: 8px;
}

@media (max-width: 1200px) {
  .monitor-container {
    grid-template-columns: 1fr;
  }
  
  .screen-card {
    grid-row: auto;
  }
  
  .log-card {
    grid-column: 1;
    grid-row: auto;
  }
}
</style>
