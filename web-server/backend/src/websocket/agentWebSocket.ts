import { WebSocket } from 'ws';

/**
 * Agent WebSocket处理器
 * 处理Android设备Agent的连接，接收屏幕帧和日志流
 */

const agentConnections = new Map<string, WebSocket>(); // deviceId -> WebSocket
let agentFrameCount = 0; // 统计转发的帧数

/**
 * 处理Agent WebSocket连接（由 server.ts 统一分发调用）
 */
export function handleAgentConnection(ws: WebSocket, deviceId: string) {
  console.log(`[Agent] 设备连接: ${deviceId}`);
  agentConnections.set(deviceId, ws);

  // 更新设备状态为在线
  updateDeviceStatus(deviceId, 'online');

  ws.on('message', (data: Buffer, isBinary: boolean) => {
    try {
      // 判断是否为二进制数据（JPEG帧）
      // isBinary标志在ws库中明确区分二进制和文本消息
      if (isBinary) {
        // 二进制帧（JPEG截图），直接转发到客户端
        forwardToClients(deviceId, data);
      } else {
        // 文本消息，尝试解析JSON
        const message = data.toString();
        if (message.startsWith('{')) {
          const json = JSON.parse(message);
          handleAgentMessage(deviceId, json, ws);
        } else {
          // 非JSON文本，当作二进制转发
          forwardToClients(deviceId, data);
        }
      }
    } catch (error) {
      // 解析失败，可能是二进制帧，直接转发
      forwardToClients(deviceId, data);
    }
  });

  ws.on('close', () => {
    console.log(`Agent设备断开: ${deviceId}`);
    agentConnections.delete(deviceId);
    updateDeviceStatus(deviceId, 'offline');
  });

  ws.on('error', (error) => {
    console.error(`Agent WebSocket错误 (${deviceId}):`, error.message);
  });

  // 发送欢迎消息
  ws.send(JSON.stringify({
    type: 'connected',
    message: 'Agent connected to monitor server'
  }));
}

function handleAgentMessage(deviceId: string, json: any, ws: WebSocket) {
  switch (json.type) {
    case 'heartbeat':
      updateDeviceHeartbeat(deviceId);
      break;
    case 'log_entry':
      // 保存日志到数据库，并转发给客户端
      saveLogEntry(deviceId, json.data);
      forwardLogToClients(deviceId, json);
      break;
    case 'screen_frame':
      // Agent发送的屏幕帧（JSON包装的base64或二进制标记）
      forwardToClients(deviceId, Buffer.from(JSON.stringify(json)));
      break;
    case 'device_status':
      // 更新设备状态
      updateDeviceStatus(deviceId, 'online', json.data);
      break;
    case 'screen_started':
    case 'screen_stopped':
    case 'logs_started':
    case 'logs_stopped':
      // 转发状态确认给客户端
      forwardToClients(deviceId, Buffer.from(JSON.stringify(json)));
      break;
    default:
      // 未知类型，转发给客户端
      forwardToClients(deviceId, Buffer.from(JSON.stringify(json)));
  }
}

function forwardToClients(deviceId: string, data: Buffer) {
  // 将屏幕帧转发给所有订阅该设备的客户端
  const clientWs = require('./clientWebSocket').getClientConnections();
  if (clientWs.length > 0) {
    agentFrameCount++;
    if (agentFrameCount === 1 || agentFrameCount % 50 === 0) {
      console.log(`[Agent] 转发帧 #${agentFrameCount} 到 ${clientWs.length} 个客户端, 设备: ${deviceId}, 大小: ${data.length} bytes`);
    }
  }
  clientWs.forEach((conn: any) => {
    if (conn.deviceId === deviceId && conn.ws.readyState === WebSocket.OPEN) {
      conn.ws.send(data);
    }
  });
}

function forwardLogToClients(deviceId: string, logData: any) {
  const clientWs = require('./clientWebSocket').getClientConnections();
  let sent = 0;
  clientWs.forEach((conn: any) => {
    if (conn.deviceId === deviceId && conn.ws.readyState === WebSocket.OPEN) {
      conn.ws.send(JSON.stringify(logData));
      sent++;
    }
  });
  if (sent > 0) {
    console.log(`[Agent] 转发日志到 ${sent} 个客户端, 设备: ${deviceId}`);
  }
}

function updateDeviceStatus(deviceId: string, status: string, extraData?: any) {
  try {
    const { getDatabase } = require('../services/database');
    const db = getDatabase();

    if (extraData) {
      db.prepare(`
        UPDATE devices SET
          status = ?,
          ip = COALESCE(?, ip),
          updated_at = unixepoch()
        WHERE device_id = ?
      `).run(status, extraData.ip, deviceId);
    } else {
      db.prepare('UPDATE devices SET status = ?, updated_at = unixepoch() WHERE device_id = ?')
        .run(status, deviceId);
    }
  } catch (error) {
    console.error('更新设备状态失败:', error);
  }
}

function updateDeviceHeartbeat(deviceId: string) {
  try {
    const { getDatabase } = require('../services/database');
    const db = getDatabase();
    db.prepare('UPDATE devices SET last_heartbeat = unixepoch(), status = ? WHERE device_id = ?')
      .run('online', deviceId);
  } catch (error) {
    console.error('更新心跳失败:', error);
  }
}

function saveLogEntry(deviceId: string, logEntry: any) {
  try {
    const { getDatabase } = require('../services/database');
    const db = getDatabase();
    db.prepare(`
      INSERT INTO device_logs (device_id, timestamp, pid, tid, level, tag, message)
      VALUES (?, ?, ?, ?, ?, ?, ?)
    `).run(
      deviceId,
      logEntry.timestamp || new Date().toISOString(),
      logEntry.pid || 0,
      logEntry.tid || 0,
      logEntry.level || 'I',
      logEntry.tag || '',
      logEntry.message || ''
    );
  } catch (error) {
    console.error('保存日志失败:', error);
  }
}

export function getAgentConnection(deviceId: string): WebSocket | undefined {
  return agentConnections.get(deviceId);
}

export function getAllAgentConnections(): Map<string, WebSocket> {
  return new Map(agentConnections);
}
