# 技术架构设计

## 系统架构

### 整体架构

```
┌─────────────────────────────────────────────────────────────┐
│                        医院内网                                │
│                                                              │
│   ┌──────────────┐         ┌──────────────┐                 │
│   │  医护工作站    │         │  机房服务器   │                 │
│   │              │         │              │                 │
│   │  Vue3控制台   │◄───────►│  Node.js API │                 │
│   │  - 设备列表   │  HTTP   │  - REST API   │                 │
│   │  - 实时监控   │  WS     │  - WebSocket  │                 │
│   │  - 日志查看   │         │  - SQLite DB  │                 │
│   │  - 远程控制   │         │  - Nginx      │                 │
│   └──────────────┘         └──────┬───────┘                 │
│                                    │                        │
│                                    │ HTTP/WebSocket         │
│                                    │                        │
│                           ┌────────▼──────┐                 │
│                           │  Android床头  │                 │
│                           │    设备 xN     │                 │
│                           │               │                 │
│                           │  - NanoHTTPD  │                 │
│                           │  - MediaProj  │                 │
│                           │  - AccessSvc  │                 │
│                           │  - LogReader  │                 │
│                           └───────────────┘                 │
│                                                              │
└─────────────────────────────────────────────────────────────┘
```

## 数据流

### 1. 设备注册流
```
Agent → HTTP POST /api/devices/register → Server → SQLite
  deviceId, model, ip, port, capabilities
```

### 2. 屏幕流推送
```
Agent(MediaCodec) → WebSocket(binary) → Server → WebSocket → Browser(MSE)
  H.264 NAL units → 实时渲染
```

### 3. 远程控制流
```
Browser → HTTP POST /api/control/tap → Server → HTTP POST /api/control/tap → Agent → AccessibilityService → 设备
```

### 4. 日志采集流
```
Agent(logcat) → WebSocket(text) → Server → SQLite + WebSocket → Browser(实时展示)
```

## 模块设计

### Android Agent 模块

| 模块 | 职责 | 技术 |
|------|------|------|
| MonitorAgentService | 服务协调、前台保活 | Service + Notification |
| AgentHttpServer | REST API服务 | NanoHTTPD |
| WebSocketManager | 实时通信 | Java-WebSocket |
| ScreenCaptureService | 屏幕捕获、H.264编码 | MediaProjection + MediaCodec |
| RemoteControlService | 远程操作 | AccessibilityService |
| LogCollectorService | 日志采集 | Runtime.exec("logcat") |

### Web Server 模块

| 模块 | 职责 | 技术 |
|------|------|------|
| Express Server | HTTP API | Express.js |
| Agent WebSocket | 接收设备流 | ws |
| Client WebSocket | 服务浏览器 | ws |
| Device Service | 设备管理 | SQLite |
| Auth Service | 认证授权 | JWT + bcrypt |

### Web Console 模块

| 模块 | 职责 | 技术 |
|------|------|------|
| Device List | 设备列表管理 | Vue3 + Element Plus |
| Monitor View | 实时画面+远程控制 | Canvas + WebSocket |
| Log Viewer | 日志查看+过滤 | ElTable + WebSocket |
| Auth | 登录认证 | Pinia + Axios |

## 通信协议

### REST API

#### 设备注册
```http
POST /api/devices/register
Content-Type: application/json

{
  "deviceId": "uuid",
  "model": "HL-800",
  "androidVersion": "11",
  "ip": "192.168.1.101",
  "port": 8080,
  "capabilities": ["screen", "control", "logs"]
}
```

#### 心跳保活
```http
POST /api/devices/{deviceId}/heartbeat
```

#### 远程控制
```http
POST /api/control/{deviceId}/tap
Content-Type: application/json

{ "x": 500, "y": 300, "duration": 100 }
```

### WebSocket 协议

#### 客户端 → 服务器
```json
{ "type": "subscribe_device", "deviceId": "xxx", "stream": "screen", "quality": "medium" }
{ "type": "control", "action": "tap", "x": 500, "y": 300 }
{ "type": "ping" }
```

#### 服务器 → 客户端
```json
{ "type": "connected" }
{ "type": "screen_started" }
{ "type": "log_entry", "data": { ... } }
{ "type": "pong", "time": 1234567890 }
```

## 安全设计

1. **JWT认证**：所有API需携带Bearer Token
2. **IP白名单**：可配置允许的设备IP段
3. **HTTPS支持**：内网自签名证书（可选）
4. **操作审计**：所有远程操作记录到数据库
5. **限流保护**：防止恶意请求

## 性能优化

1. **H.264硬编码**：使用MediaCodec硬件编码，降低CPU占用
2. **帧率自适应**：根据网络状况调整帧率（15-30fps）
3. **分辨率缩放**：根据设备性能调整输出分辨率
4. **日志环形缓冲区**：防止内存溢出
5. **WebSocket连接池**：复用连接减少开销

## 扩展性设计

1. **多设备支持**：服务端支持同时连接数百台设备
2. **集群部署**：支持多服务器负载均衡（Nginx反向代理）
3. **插件化**：Agent支持插件扩展新功能
4. **API版本控制**：REST API支持版本管理
