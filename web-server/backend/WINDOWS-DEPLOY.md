# 医院设备远程监控平台 - Windows 本机部署指南

## 环境要求

- Windows 7/10/11
- Node.js 18+（已确认本机有 v22.22.2）
- 有网络连接（用于下载 npm 依赖）

## 部署步骤

### 1. 确认编译产物已生成

以下目录必须存在（代码已编译完成）：

```
web-server/backend/dist/        ← 后端编译产物
web-server/frontend/dist/        ← 前端编译产物
```

### 2. 在本机安装后端依赖

**重要：** 当前沙箱环境没有编译工具链，无法编译 `better-sqlite3` 原生模块。你需要**在自己的电脑上**执行以下步骤：

打开 PowerShell 或 CMD，进入 backend 目录：

```powershell
cd F:\workBuddy\webRtcControl\web-server\backend
```

删除沙箱中的占位模块（如果有）：

```powershell
Remove-Item -Path "node_modules\better-sqlite3" -Recurse -Force -ErrorAction SilentlyContinue
```

安装所有依赖（better-sqlite3 会自动下载预编译二进制或就地编译）：

```powershell
npm install
```

> 说明：你的电脑有 Android 编译环境，通常也带 Visual Studio Build Tools，`better-sqlite3` 会自动编译成功。

### 3. 配置环境变量

backend 目录下已有 `.env` 文件，内容如下：

```
PORT=3000
DB_PATH=./data/monitor.db
JWT_SECRET=hospital-monitor-secret-key-2026
CORS_ORIGIN=*
NODE_ENV=production
```

如需修改端口或密钥，直接编辑 `.env` 即可。

### 4. 启动服务端

**方式一：双击运行（推荐）**

进入 `web-server\backend` 文件夹，**双击 `start-server.bat`** 即可。

**方式二：命令行启动**

```powershell
cd F:\workBuddy\webRtcControl\web-server\backend
node dist\server.js
```

**方式三：PowerShell 启动**

```powershell
cd F:\workBuddy\webRtcControl\web-server\backend
$env:PORT="3000"
$env:JWT_SECRET="hospital-monitor-secret-key-2026"
$env:NODE_ENV="production"
node dist\server.js
```

### 5. 访问控制台

服务启动后，打开浏览器访问：

```
http://localhost:3000
```

默认登录账号：
- 用户名：`admin`
- 密码：`admin123`

### 6. 停止服务

按 `Ctrl + C` 即可停止，或关闭命令行窗口。

## 常见问题

### 端口被占用

如果提示 `EADDRINUSE: address already in use :::3000`，说明 3000 端口被其他程序占用。

修改 `.env` 文件中的端口：
```
PORT=3001
```

然后重新启动。

### 防火墙拦截

Windows 防火墙可能会拦截 3000 端口。

**解决方法：** 第一次启动时，Windows 会弹出防火墙提示，选择「允许访问」。

或在 PowerShell 中以管理员身份运行：
```powershell
New-NetFirewallRule -DisplayName "HospitalMonitor" -Direction Inbound -LocalPort 3000 -Protocol TCP -Action Allow
```

### 局域网内其他电脑访问

如果想让局域网内其他电脑访问（比如 Android 设备或同事的电脑），需要：

1. 确保本机防火墙已放行对应端口
2. 使用本机局域网 IP 访问，例如：
   ```
   http://192.168.1.100:3000
   ```
   （把 `192.168.1.100` 换成你本机的实际内网 IP）

### 查看本机内网 IP

在 PowerShell 中运行：
```powershell
ipconfig | findstr "IPv4"
```

### better-sqlite3 编译失败

如果在 `npm install` 时 better-sqlite3 编译失败，通常是因为缺少 Visual Studio Build Tools 或 Python。

**解决方法：** 安装 Windows 构建工具

```powershell
npm install --global windows-build-tools
```

然后重新运行 `npm install`。

## 重新编译（如需修改代码）

**后端重新编译：**
```powershell
cd web-server\backend
npm run build
# 或 npx tsc
```

**前端重新编译：**
```powershell
cd web-server\frontend
npm install   # 如果尚未安装依赖
npx vite build
```
