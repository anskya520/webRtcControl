import { Router } from 'express';
import { getDatabase } from '../services/database';

const router = Router();

// 获取设备日志
router.get('/:deviceId', (req, res) => {
  try {
    const { deviceId } = req.params;
    const { tag, level, limit = '100' } = req.query;
    const db = getDatabase();

    let sql = `
      SELECT timestamp, pid, tid, level, tag, message
      FROM device_logs
      WHERE device_id = ?
    `;
    const params: any[] = [deviceId];

    if (tag) {
      sql += ' AND tag LIKE ?';
      params.push(`%${tag}%`);
    }
    if (level) {
      sql += ' AND level = ?';
      params.push(level);
    }

    sql += ' ORDER BY received_at DESC LIMIT ?';
    params.push(parseInt(limit as string, 10));

    const logs = db.prepare(sql).all(...params);
    res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
    res.setHeader('Pragma', 'no-cache');
    res.setHeader('Expires', '0');
    res.json({ logs });
  } catch (error) {
    console.error('获取日志失败:', error);
    res.status(500).json({ error: '获取日志失败' });
  }
});

// 转发设备日志请求到Agent
router.get('/:deviceId/remote', async (req, res) => {
  try {
    const { deviceId } = req.params;
    const { tag, level, limit } = req.query;
    const db = getDatabase();

    const device = db.prepare('SELECT ip, port FROM devices WHERE device_id = ?').get(deviceId) as any;
    if (!device) {
      return res.status(404).json({ error: '设备未找到' });
    }

    const queryParams = new URLSearchParams();
    if (tag) queryParams.append('tag', tag as string);
    if (level) queryParams.append('level', level as string);
    if (limit) queryParams.append('limit', limit as string);

    const response = await fetch(`http://${device.ip}:${device.port}/api/logs?${queryParams}`);
    const data = await response.json();

    res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
    res.setHeader('Pragma', 'no-cache');
    res.setHeader('Expires', '0');
    res.json(data);
  } catch (error) {
    console.error('获取远程日志失败:', error);
    res.status(500).json({ error: '获取远程日志失败' });
  }
});

// 保存日志（WebSocket推送时保存）
router.post('/:deviceId', (req, res) => {
  try {
    const { deviceId } = req.params;
    const { logs } = req.body;
    const db = getDatabase();

    const insert = db.prepare(`
      INSERT INTO device_logs (device_id, timestamp, pid, tid, level, tag, message)
      VALUES (?, ?, ?, ?, ?, ?, ?)
    `);

    const insertMany = db.transaction((items: any[]) => {
      for (const item of items) {
        insert.run(deviceId, item.timestamp, item.pid, item.tid, item.level, item.tag, item.message);
      }
    });

    insertMany(logs);

    res.json({ success: true, count: logs.length });
  } catch (error) {
    console.error('保存日志失败:', error);
    res.status(500).json({ error: '保存日志失败' });
  }
});

export { router as logRoutes };
