import { Router } from 'express';
import { getDatabase } from '../services/database';
import { authMiddleware } from '../middleware/auth';

const router = Router();

// 公开路由：设备注册（Agent 端调用，无需认证）
router.post('/register', (req, res) => {
  try {
    const { deviceId, model, manufacturer, androidVersion, sdkVersion, ip, port, wsPort, capabilities, screenWidth, screenHeight } = req.body;
    const db = getDatabase();

    const existing = db.prepare('SELECT * FROM devices WHERE device_id = ?').get(deviceId) as any;
    
    if (existing) {
      // 更新设备信息
      db.prepare(`
        UPDATE devices SET
          model = ?, manufacturer = ?, android_version = ?, sdk_version = ?,
          ip = ?, port = ?, ws_port = ?, capabilities = ?,
          screen_width = ?, screen_height = ?,
          status = 'online', last_heartbeat = unixepoch(), updated_at = unixepoch()
        WHERE device_id = ?
      `).run(
        model, manufacturer, androidVersion, sdkVersion,
        ip, port || 7080, wsPort || 7081, JSON.stringify(capabilities || []),
        screenWidth || null, screenHeight || null,
        deviceId
      );
    } else {
      // 新设备
      db.prepare(`
        INSERT INTO devices (device_id, model, manufacturer, android_version, sdk_version, ip, port, ws_port, capabilities, screen_width, screen_height, status, last_heartbeat)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'online', unixepoch())
      `).run(
        deviceId, model, manufacturer, androidVersion, sdkVersion,
        ip, port || 7080, wsPort || 7081, JSON.stringify(capabilities || []),
        screenWidth || null, screenHeight || null
      );
    }

    console.log(`[设备注册] deviceId=${deviceId}, ip=${ip}, status=online`);
    res.json({ success: true, deviceId });
  } catch (error) {
    console.error('设备注册失败:', error);
    res.status(500).json({ error: '设备注册失败' });
  }
});

// 公开路由：设备心跳（Agent 端调用，无需认证）
router.post('/:deviceId/heartbeat', (req, res) => {
  try {
    const { deviceId } = req.params;
    const db = getDatabase();

    const result = db.prepare(`
      UPDATE devices SET
        status = 'online',
        last_heartbeat = unixepoch(),
        updated_at = unixepoch()
      WHERE device_id = ?
    `).run(deviceId);

    if (result.changes === 0) {
      return res.status(404).json({ error: '设备未找到' });
    }

    res.json({ success: true });
  } catch (error) {
    console.error('心跳处理失败:', error);
    res.status(500).json({ error: '心跳处理失败' });
  }
});

// 公开路由：诊断接口（检查数据库状态，无需认证）
router.get('/debug/list', (req, res) => {
  try {
    const db = getDatabase();
    const devices = db.prepare('SELECT * FROM devices').all();
    res.json({
      totalDevices: devices.length,
      devices: devices.map((d: any) => ({
        device_id: d.device_id,
        status: d.status,
        ip: d.ip,
        last_heartbeat: d.last_heartbeat,
        isOnline: isDeviceOnline(d.last_heartbeat),
        registered_at: d.registered_at
      })),
      serverTime: Math.floor(Date.now() / 1000)
    });
  } catch (error) {
    res.status(500).json({ error: '诊断失败', detail: String(error) });
  }
});

// 以下路由需要认证
router.use(authMiddleware);

// 获取所有设备
router.get('/', (req, res) => {
  try {
    const db = getDatabase();
    const devices = db.prepare(`
      SELECT device_id, model, manufacturer, android_version, ip, port, ws_port, status, capabilities, last_heartbeat, registered_at
      FROM devices
      ORDER BY last_heartbeat DESC
    `).all();

    // 解析capabilities JSON（防御性处理）
    const parsedDevices = (devices || []).map((d: any) => ({
      ...d,
      capabilities: safeParseCapabilities(d.capabilities),
      isOnline: isDeviceOnline(d.last_heartbeat)
    }));

    console.log(`[获取设备列表] 数据库原始数量: ${devices?.length || 0}, 返回数量: ${parsedDevices.length}`);
    if (parsedDevices.length > 0) {
      console.log(`[获取设备列表] 设备: ${parsedDevices.map((d: any) => `${d.device_id}(${d.isOnline ? '在线' : '离线'})`).join(', ')}`);
    }
    res.json({ devices: parsedDevices });
  } catch (error) {
    console.error('获取设备列表失败:', error);
    res.status(500).json({ error: '获取设备列表失败' });
  }
});

// 获取单个设备
router.get('/:deviceId', (req, res) => {
  try {
    const { deviceId } = req.params;
    const db = getDatabase();

    const device = db.prepare('SELECT * FROM devices WHERE device_id = ?').get(deviceId) as any;
    if (!device) {
      return res.status(404).json({ error: '设备未找到' });
    }

    device.capabilities = safeParseCapabilities(device.capabilities);
    device.isOnline = isDeviceOnline(device.last_heartbeat);
    // 映射下划线字段为驼峰，方便前端使用
    device.screenWidth = device.screen_width;
    device.screenHeight = device.screen_height;

    res.json({ device });
  } catch (error) {
    console.error('获取设备失败:', error);
    res.status(500).json({ error: '获取设备失败' });
  }
});

// 更新设备状态
router.patch('/:deviceId', (req, res) => {
  try {
    const { deviceId } = req.params;
    const { status } = req.body;
    const db = getDatabase();

    db.prepare('UPDATE devices SET status = ?, updated_at = unixepoch() WHERE device_id = ?')
      .run(status, deviceId);

    res.json({ success: true });
  } catch (error) {
    console.error('更新设备失败:', error);
    res.status(500).json({ error: '更新设备失败' });
  }
});

// 删除设备
router.delete('/:deviceId', (req, res) => {
  try {
    const { deviceId } = req.params;
    const db = getDatabase();

    db.prepare('DELETE FROM devices WHERE device_id = ?').run(deviceId);
    db.prepare('DELETE FROM device_logs WHERE device_id = ?').run(deviceId);

    res.json({ success: true });
  } catch (error) {
    console.error('删除设备失败:', error);
    res.status(500).json({ error: '删除设备失败' });
  }
});

// 获取设备健康状态
router.get('/:deviceId/health', async (req, res) => {
  try {
    const { deviceId } = req.params;
    const db = getDatabase();

    const device = db.prepare('SELECT ip, port FROM devices WHERE device_id = ?').get(deviceId) as any;
    if (!device) {
      return res.status(404).json({ error: '设备未找到' });
    }

    // 转发请求到设备Agent
    const response = await fetch(`http://${device.ip}:${device.port}/api/device/health`);
    const healthData = await response.json();

    res.json(healthData);
  } catch (error) {
    console.error('获取设备健康状态失败:', error);
    res.status(500).json({ error: '获取设备健康状态失败' });
  }
});

// 辅助函数
function isDeviceOnline(lastHeartbeat: number | null): boolean {
  if (!lastHeartbeat) return false;
  // 60秒内有心跳视为在线
  return (Date.now() / 1000 - lastHeartbeat) < 60;
}

/**
 * 安全解析 capabilities 字段
 * 处理: 字符串JSON、数组、对象、null、undefined、畸形值
 */
function safeParseCapabilities(val: any): any[] {
  if (!val) return [];
  if (Array.isArray(val)) return val;
  if (typeof val === 'string') {
    try {
      const parsed = JSON.parse(val);
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      console.warn('[capabilities解析] 非法JSON:', val);
      return [];
    }
  }
  // 其他类型（数字、对象等）返回空数组
  return [];
}

export { router as deviceRoutes };
