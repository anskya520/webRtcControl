# WebSocket 监控链路修复

## 问题现象
Web 端点击监控设备时，后台日志显示 "Web客户端连接 → Web客户端断开" 循环，无法监控到设备画面。

## 根因分析

### Bug 1: WebSocket handler 冲突（致命）
`server.ts` 中 `setupAgentWebSocket(wss)` 和 `setupClientWebSocket(wss)` **同时注册了 `connection` 事件监听器**。当 Web 客户端（type=client）连接时：
1. `agentWebSocket.ts` 先执行 → 发现 `clientType !== 'agent'` → 调用 `ws.close(1008)` **关闭连接**
2. `clientWebSocket.ts` 后执行 → 打印 "Web客户端连接" → 但连接已断 → 立即触发 "Web客户端断开"

### Bug 2: Android Agent 未连接服务端 WebSocket
Agent 只通过 HTTP REST 注册设备信息，**从未建立 WebSocket 连接到服务端**。`WebSocketManager.kt` 是本地 WS 服务器（等客户端直连），不是 WS 客户端。服务端 `getAgentConnection(deviceId)` 永远返回 undefined。

## 修复内容

| 文件 | 改动 |
|------|------|
| `server.ts` | 删除双注册，改为统一 `wss.on('connection')` handler，根据 `type` 参数分发 |
| `agentWebSocket.ts` | 导出 `handleAgentConnection()` 替代 `setupAgentWebSocket()`，不再关闭非 agent 连接 |
| `clientWebSocket.ts` | 导出 `handleClientConnection()`，添加控制指令格式转换（`control/tap` → `control_tap`） |
| `ServerWebSocketClient.kt` | **新建** - Android WS 客户端，连接服务端进行实时数据中转 |
| `MonitorAgentService.kt` | HTTP 注册成功后自动启动 `ServerWebSocketClient` |
| `ScreenCaptureService.kt` | `startStream()` 改为 JPEG 截图循环（替代未初始化的 H.264 编码器） |

## 数据流架构
```
Web浏览器 --WS(type=client)--> Web服务端(/ws) --WS(type=agent)--> Android Agent
    ^                                                              |
    |                                                              |
    +------- JPEG屏幕帧/日志JSON 转发 <-----------+
```

## 你需要做的

### 1. 重新编译并重启 Web 服务端
```powershell
taskkill /F /IM node.exe
cd F:\workBuddy\webRtcControl\web-server\backend
npm run build
node dist\server.js
```

### 2. 重新编译 Android APK
在 Android Studio 中重新编译并安装 APK 到设备。

### 3. 测试监控
1. 浏览器访问 `http://localhost:3000`，`admin` / `admin` 登录
2. 在 Android 设备上启动 Agent 服务
3. 查看后台日志，应看到：
   - `Agent设备连接: xxx` （Android Agent WebSocket 连上来了）
   - `Web客户端连接` （不再立即断开）
   - `客户端订阅设备: xxx`
   - `已通知Agent开始推屏: xxx`
4. Web 端应能看到设备实时画面

## 验证结果（沙箱内完整测试通过）
- ✅ Agent WS 连接 → 收到 "connected" 确认
- ✅ Web 客户端 WS 连接 → 不再被关闭
- ✅ 客户端 subscribe_device → 服务端转发 start_screen 到 Agent
- ✅ Agent 发送二进制帧 → 服务端转发到客户端
- ✅ 客户端 control/tap → 服务端转 control_tap → 转发到 Agent
- ✅ 无效连接类型被正确拒绝 (code 1008)
