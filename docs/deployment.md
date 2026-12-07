# 部署文档

> 医院内网Android设备远程监控平台 - 部署指南

## 环境要求

### 机房服务器（Web服务端）
- **操作系统**: Linux / Windows Server 2019+
- **Node.js**: >= 18.0.0
- **内存**: >= 4GB
- **存储**: >= 50GB
- **网络**: 内网静态IP，与床头设备同一网段

### 床头设备（Android Agent）
- **Android版本**: >= 7.0 (API 24+)
- **内存**: >= 2GB RAM
- **存储**: >= 200MB可用空间
- **权限**: 无障碍服务、屏幕录制、悬浮窗

## 部署步骤

### 1. 部署Web服务端

```bash
# 1. 安装Node.js
# 下载: https://nodejs.org/

# 2. 安装依赖
cd web-server/backend
npm install

# 3. 初始化数据库
npm run db:init

# 4. 构建前端
cd ../frontend
npm install
npm run build

# 5. 启动服务（后端会自动服务前端dist目录）
cd ../backend
npm run build
npm start
```

### 2. 配置Nginx（可选，推荐）

```nginx
server {
    listen 80;
    server_name monitor.hospital.local;

    location / {
        proxy_pass http://localhost:3000;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection 'upgrade';
        proxy_set_header Host $host;
        proxy_cache_bypass $http_upgrade;
    }

    location /ws {
        proxy_pass http://localhost:3000;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
    }
}
```

### 3. 部署Android Agent

```bash
# 1. 打开项目
cd android-agent

# 2. 配置服务器地址（修改后重新构建）
# 文件: app/src/main/java/com/hospital/agent/utils/NetworkUtils.kt
# 或者通过UI配置

# 3. 构建APK
./gradlew assembleRelease

# 4. 安装到设备
adb install app/build/outputs/apk/release/app-release.apk
```

### 4. 设备配置

1. 打开Agent应用
2. 开启无障碍服务权限（设置 → 辅助功能 → 医院设备监控Agent）
3. 开启屏幕录制权限（首次启动时会提示）
4. 配置服务器IP地址（点击设置按钮）
5. 点击"启动监控服务"

### 5. 访问Web控制台

打开浏览器访问：
```
http://<服务器IP>:3000
```

默认登录账号：
- 用户名: `admin`
- 密码: `admin123`

## 系统架构图

```
┌─────────────────────────────────────────────────────────────┐
│                        医院内网                                │
│                                                              │
│  ┌──────────┐     ┌──────────────┐     ┌─────────────────┐ │
│  │ Android  │◄───►│  Web Server  │◄───►│  医护工作站      │ │
│  │ 床头设备  │ WS  │  (Node.js)   │ HTTP│  (浏览器)        │ │
│  │  x N     │     │  - 设备管理   │     │  - 实时监控      │ │
│  │          │     │  - 日志存储   │     │  - 远程控制      │ │
│  │ Agent    │     │  - 指令转发   │     │  - 日志查看      │ │
│  │ 8080     │     │  3000        │     │                  │ │
│  └──────────┘     └──────────────┘     └─────────────────┘ │
│                                                              │
└─────────────────────────────────────────────────────────────┘
```

## 安全注意事项

1. **纯内网部署**：确保服务器和设备均在同一内网，不暴露公网端口
2. **防火墙配置**：仅开放必要的端口（80/3000/8080/8081）
3. **定期修改密码**：默认密码仅用于首次登录，请立即修改
4. **操作审计**：所有远程操作都会记录，定期审查操作日志
5. **HTTPS升级**：如需更高安全性，可配置内网自签名证书

## 故障排查

### 设备无法连接
- 检查设备与服务器是否在同一网段
- 检查设备防火墙是否允许8080端口
- 检查Agent是否已启动前台服务

### 屏幕流不显示
- 检查设备是否已授予屏幕录制权限
- 检查WebSocket连接是否正常
- 降低视频质量重试

### 日志不更新
- 检查Agent是否已获取READ_LOGS权限（需系统签名或root）
- 使用`adb shell pm grant com.hospital.agent android.permission.READ_LOGS`

## 更新维护

### 更新Android Agent
```bash
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

### 更新Web服务端
```bash
cd web-server/backend
npm run build
pm2 restart monitor-server
```
