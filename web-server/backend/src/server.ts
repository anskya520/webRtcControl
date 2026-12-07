import express from 'express';
import cors from 'cors';
import compression from 'compression';
import rateLimit from 'express-rate-limit';
import { createServer } from 'http';
import { WebSocketServer } from 'ws';
import path from 'path';
import dotenv from 'dotenv';

import { deviceRoutes } from './routes/devices';
import { controlRoutes } from './routes/control';
import { logRoutes } from './routes/logs';
import { authRoutes } from './routes/auth';
import { handleAgentConnection } from './websocket/agentWebSocket';
import { handleClientConnection } from './websocket/clientWebSocket';
import { authMiddleware } from './middleware/auth';
import { errorHandler } from './middleware/errorHandler';
import { initDatabase } from './services/database';

dotenv.config();

const app = express();
const server = createServer(app);

// 初始化数据库（同步）
initDatabase();

// 中间件
// 注：helmet 已完全移除——内网 HTTP 环境不需要安全头，
// 且 helmet 的 HSTS/COOP 等头会导致浏览器强制升级 HTTPS，造成 ERR_SSL_PROTOCOL_ERROR
app.use(cors({
  origin: process.env.CORS_ORIGIN || '*',
  credentials: true
}));
app.use(compression());
app.use(express.json({ limit: '10mb' }));
app.use(express.urlencoded({ extended: true }));

// 限流
app.use(rateLimit({
  windowMs: 1 * 60 * 1000, // 1分钟
  max: 100, // 每分钟最多100请求
  standardHeaders: true,
  legacyHeaders: false,
}));

// 静态文件（前端构建产物）
app.use(express.static(path.join(__dirname, '../../frontend/dist')));

// 公开路由
app.use('/api/auth', authRoutes);
app.use('/api/devices', deviceRoutes);  // 设备路由内部处理认证（register/heartbeat 公开，其余需认证）

// 受保护路由
app.use('/api/control', authMiddleware, controlRoutes);
app.use('/api/logs', authMiddleware, logRoutes);

// 前端路由兜底
app.get('*', (req, res) => {
  res.sendFile(path.join(__dirname, '../../frontend/dist/index.html'));
});

// 错误处理
app.use(errorHandler);

// WebSocket服务器 - 统一连接入口，根据type参数分发
const wss = new WebSocketServer({ server, path: '/ws' });

wss.on('connection', (ws: any, req: any) => {
  const url = new URL(req.url || '', `http://${req.headers.host}`);
  const clientType = url.searchParams.get('type');
  const deviceId = url.searchParams.get('deviceId');

  if (clientType === 'agent' && deviceId) {
    // Android Agent 连接
    handleAgentConnection(ws, deviceId);
  } else if (clientType === 'client') {
    // Web 浏览器客户端连接
    handleClientConnection(ws);
  } else {
    console.log(`未知WebSocket连接类型: type=${clientType}, deviceId=${deviceId}, 关闭连接`);
    ws.close(1008, 'Invalid connection: missing type or deviceId');
  }
});

// 启动服务器
const PORT = process.env.PORT || 3000;
server.listen(PORT, () => {
  console.log(`========================================`);
  console.log(` 医院设备远程监控平台 - Web服务端`);
  console.log(` 运行地址: http://0.0.0.0:${PORT}`);
  console.log(` WebSocket: ws://0.0.0.0:${PORT}/ws`);
  console.log(`========================================`);
});
