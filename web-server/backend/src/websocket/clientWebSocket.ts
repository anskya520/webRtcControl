import { WebSocket } from 'ws';

/**
 * 客户端WebSocket处理器
 * 处理Web浏览器控制台的连接，订阅设备屏幕流和日志
 */

interface ClientConnection {
  ws: WebSocket;
  deviceId: string | null;
  userId: string | null;
}

const clientConnections: ClientConnection[] = [];

/**
 * 处理Client WebSocket连接（由 server.ts 统一分发调用）
 */
export function handleClientConnection(ws: WebSocket) {
  console.log('[Client] Web客户端连接');
  const conn: ClientConnection = { ws, deviceId: null, userId: null };
  clientConnections.push(conn);

  ws.on('message', (data: Buffer) => {
    try {
      const message = JSON.parse(data.toString());
      handleClientMessage(conn, message);
    } catch (error) {
      console.error('[Client] 消息解析失败:', error);
    }
  });

  ws.on('close', () => {
    console.log('[Client] Web客户端断开, 已订阅设备:', conn.deviceId);
    const index = clientConnections.indexOf(conn);
    if (index > -1) {
      clientConnections.splice(index, 1);
    }
  });

  ws.on('error', (error) => {
    console.error('[Client] WebSocket错误:', error.message);
  });

  // 发送欢迎消息
  ws.send(JSON.stringify({
    type: 'connected',
    message: 'WebSocket connected to monitor server'
  }));
}

function handleClientMessage(conn: ClientConnection, message: any) {
  switch (message.type) {
    case 'subscribe_device': {
      // 订阅设备屏幕和日志流
      conn.deviceId = message.deviceId;
      console.log(`[Client] 订阅设备: ${message.deviceId}, 流类型: ${message.stream || 'screen'}`);

      // 通知Agent开始推送
      const { getAgentConnection } = require('./agentWebSocket');
      const agentWs = getAgentConnection(message.deviceId);
      if (agentWs && agentWs.readyState === WebSocket.OPEN) {
        if (message.stream === 'screen') {
          agentWs.send(JSON.stringify({ type: 'start_screen', quality: message.quality || 'medium' }));
          console.log(`[Client] 已通知Agent开始推屏: ${message.deviceId}`);
        } else if (message.stream === 'logs') {
          agentWs.send(JSON.stringify({ type: 'start_logs', filter: message.filter }));
          console.log(`[Client] 已通知Agent开始推日志: ${message.deviceId}`);
        }
      } else {
        console.log(`[Client] Agent未连接，无法订阅设备: ${message.deviceId}`);
        conn.ws.send(JSON.stringify({
          type: 'error',
          message: `设备 ${message.deviceId} 未连接，无法监控`
        }));
      }
      break;
    }

    case 'unsubscribe_device': {
      // 取消订阅
      if (conn.deviceId) {
        const { getAgentConnection } = require('./agentWebSocket');
        const agentWs = getAgentConnection(conn.deviceId);
        if (agentWs && agentWs.readyState === WebSocket.OPEN) {
          if (message.stream === 'screen') {
            agentWs.send(JSON.stringify({ type: 'stop_screen' }));
          } else if (message.stream === 'logs') {
            agentWs.send(JSON.stringify({ type: 'stop_logs' }));
          }
        }
        conn.deviceId = null;
      }
      break;
    }

    case 'control': {
      // 转发控制指令到Agent
      if (conn.deviceId) {
        const { getAgentConnection } = require('./agentWebSocket');
        const agentWs = getAgentConnection(conn.deviceId);
        if (agentWs && agentWs.readyState === WebSocket.OPEN) {
          // 将前端 control 消息转换为 Agent 能识别的格式
          const agentMessage: any = { type: message.type };
          if (message.action === 'tap') {
            agentMessage.type = 'control_tap';
            agentMessage.x = message.x;
            agentMessage.y = message.y;
            agentMessage.duration = message.duration || 100;
          } else if (message.action === 'swipe') {
            agentMessage.type = 'control_swipe';
            agentMessage.x1 = message.x1;
            agentMessage.y1 = message.y1;
            agentMessage.x2 = message.x2;
            agentMessage.y2 = message.y2;
            agentMessage.duration = message.duration || 300;
          } else if (message.action === 'key') {
            agentMessage.type = 'control_key';
            agentMessage.keyCode = message.keyCode;
          } else if (message.action === 'input') {
            agentMessage.type = 'control_input';
            agentMessage.text = message.text;
          } else {
            // 直接转发
            Object.assign(agentMessage, message);
          }
          agentWs.send(JSON.stringify(agentMessage));
        } else {
          conn.ws.send(JSON.stringify({
            type: 'error',
            message: '设备未连接，无法执行控制指令'
          }));
        }
      }
      break;
    }

    case 'ping':
      conn.ws.send(JSON.stringify({ type: 'pong', time: Date.now() }));
      break;
  }
}

export function getClientConnections(): ClientConnection[] {
  return clientConnections;
}
