# 医院内网Android设备远程监控平台

> 基于 droidVNC-NG 设计思想，为医院床头Android设备提供内网远程监控解决方案。

## 架构概览

```
┌─────────────────────────────────────────────────────────────────────────┐
│                            医院内网环境                                   │
│                                                                         │
│  ┌──────────────┐      ┌─────────────────┐      ┌──────────────┐        │
│  │  Android床头  │◄────►│   机房服务器     │◄────►│  医护工作站   │        │
│  │   设备 xN     │ HTTP │  (Web服务端)    │ Web  │  (浏览器)     │        │
│  │              │ WS   │                 │      │              │        │
│  └──────────────┘      └─────────────────┘      └──────────────┘        │
│                                                                         │
│  Android Agent: 内嵌HTTP服务 + VNC屏幕推送 + 日志采集 + 远程控制         │
│  Web Server:    设备管理 + 实时监控 + 日志查看 + 指令下发               │
└─────────────────────────────────────────────────────────────────────────┘
```

## 项目结构

```
remote-monitor-platform/
├── android-agent/          # Android Agent端 (床头设备)
│   ├── app/src/main/       # 源码
│   │   ├── java/com/hospital/agent/
│   │   │   ├── MainActivity.kt
│   │   │   ├── service/
│   │   │   │   ├── MonitorAgentService.kt      # 主服务
│   │   │   │   ├── HttpServerService.kt        # NanoHTTPD服务
│   │   │   │   ├── ScreenCaptureService.kt     # 屏幕捕获
│   │   │   │   ├── RemoteControlService.kt     # 远程控制
│   │   │   │   └── LogCollectorService.kt      # 日志采集
│   │   │   ├── http/
│   │   │   │   └── AgentHttpServer.kt          # HTTP路由处理
│   │   │   ├── websocket/
│   │   │   │   └── WebSocketManager.kt         # WebSocket连接管理
│   │   │   ├── capture/
│   │   │   │   ├── ScreenEncoder.kt            # H.264硬编码
│   │   │   │   └── FrameBuffer.kt             # 帧缓冲区
│   │   │   ├── utils/
│   │   │   │   ├── LogcatReader.kt
│   │   │   │   ├── DeviceInfoCollector.kt
│   │   │   │   └── NetworkUtils.kt
│   │   │   └── api/
│   │   │       ├── DeviceApi.kt
│   │   │       ├── LogApi.kt
│   │   │       ├── ScreenApi.kt
│   │   │       └── ControlApi.kt
│   │   ├── res/
│   │   └── AndroidManifest.xml
│   ├── build.gradle.kts
│   └── gradle.properties
│
├── web-server/             # Web服务端 (机房服务器)
│   ├── backend/            # Node.js后端
│   │   ├── src/
│   │   │   ├── server.ts
│   │   │   ├── routes/
│   │   │   ├── services/
│   │   │   ├── websocket/
│   │   │   ├── models/
│   │   │   └── middleware/
│   │   ├── package.json
│   │   └── tsconfig.json
│   └── frontend/           # Vue3前端
│       ├── src/
│       │   ├── main.ts
│       │   ├── App.vue
│       │   ├── views/
│       │   ├── components/
│       │   └── api/
│       ├── package.json
│       └── vite.config.ts
│
└── docs/                   # 文档
    ├── architecture.md
    ├── deployment.md
    └── api-reference.md
```

## 技术栈

### Android Agent
| 模块 | 技术 | 说明 |
|------|------|------|
| HTTP服务 | NanoHTTPD | 轻量级内嵌HTTP Server，处理REST API请求 |
| WebSocket | Java-WebSocket | 实时推送屏幕帧和日志流 |
| 屏幕捕获 | MediaProjection + MediaCodec | 硬编码H.264，低延迟 |
| 远程控制 | AccessibilityService | 模拟点击、滑动、输入 |
| 日志采集 | Runtime.exec("logcat") + FileObserver | 系统日志和应用日志 |
| 后台保活 | ForegroundService + START_STICKY | 防止被系统清理 |
| 设备发现 | mDNS / 心跳广播 | 局域网自动发现 |

### Web Server
| 模块 | 技术 | 说明 |
|------|------|------|
| 前端 | Vue3 + Vite + Element Plus | 现代化UI，极速构建 |
| 视频流 | MSE (Media Source Extensions) + flv.js | 浏览器播放H.264流 |
| 后端 | Node.js + Express + ws | 轻量级REST + WebSocket |
| 数据存储 | SQLite / MySQL | 设备信息、日志存储 |
| 会话管理 | JWT + Session | 内网安全认证 |
| 反向代理 | Nginx | 静态资源 + API转发 |

## 通信协议

### 设备注册
```
POST /api/agent/register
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

### 心跳保活
```
GET /api/agent/heartbeat?deviceId=xxx
```

### 日志流 (WebSocket)
```json
// Client → Server
{"type": "subscribe_logs", "deviceId": "xxx", "filter": "tag:MainActivity level:W"}

// Server → Client
{"type": "log_entry", "timestamp": "...", "tag": "...", "level": "W", "message": "..."}
```

### 屏幕流 (WebSocket)
```json
// Client → Server
{"type": "start_screen", "deviceId": "xxx", "quality": "medium"}

// Server → Client (binary frame)
// H.264 NAL units
```

## 安全设计

- **纯内网部署**：无需公网暴露，零外网依赖
- **IP白名单**：服务端可配置允许访问的设备IP段
- **Token认证**：Agent注册后获取token，后续请求带token
- **HTTPS支持**：内网自签名证书（可选）
- **操作审计**：所有远程操作记录日志

## 部署方案

### 1. Android Agent部署
- 床头设备安装APK
- 配置服务器地址（内网IP）
- 开启无障碍服务权限
- 开启悬浮窗权限（屏幕捕获）

### 2. Web Server部署
- 机房服务器安装Node.js + Nginx
- 配置内网IP和端口
- 启动后端服务
- 配置Nginx反向代理

## 下一步开发计划

1. [ ] Android Agent核心服务开发
2. [ ] Web服务端API开发
3. [ ] Vue3前端控制台开发
4. [ ] 屏幕捕获与视频流推送
5. [ ] 远程控制功能（点击、滑动）
6. [ ] 日志实时采集与展示
7. [ ] 设备自动发现与注册
8. [ ] 集成测试与部署文档
