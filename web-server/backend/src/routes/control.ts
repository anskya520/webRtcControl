import { Router } from 'express';
import { getDatabase } from '../services/database';
import type { AuthRequest } from '../middleware/auth';

const router = Router();

// 发送远程控制指令
router.post('/:deviceId/tap', async (req: AuthRequest, res) => {
  try {
    const { deviceId } = req.params;
    const { x, y, duration } = req.body;

    const result = await sendControlRequest(deviceId, '/api/control/tap', { x, y, duration });
    logOperation(deviceId, req.user?.id, 'tap', `坐标: (${x}, ${y})`, result.success ? '成功' : '失败');

    res.json(result);
  } catch (error) {
    res.status(500).json({ error: '发送控制指令失败' });
  }
});

router.post('/:deviceId/swipe', async (req: AuthRequest, res) => {
  try {
    const { deviceId } = req.params;
    const { x1, y1, x2, y2, duration } = req.body;

    const result = await sendControlRequest(deviceId, '/api/control/swipe', { x1, y1, x2, y2, duration });
    logOperation(deviceId, req.user?.id, 'swipe', `(${x1},${y1}) -> (${x2},${y2})`, result.success ? '成功' : '失败');

    res.json(result);
  } catch (error) {
    res.status(500).json({ error: '发送控制指令失败' });
  }
});

router.post('/:deviceId/input', async (req: AuthRequest, res) => {
  try {
    const { deviceId } = req.params;
    const { text } = req.body;

    const result = await sendControlRequest(deviceId, '/api/control/input', { text });
    logOperation(deviceId, req.user?.id, 'input', `输入: ${text.substring(0, 50)}`, result.success ? '成功' : '失败');

    res.json(result);
  } catch (error) {
    res.status(500).json({ error: '发送控制指令失败' });
  }
});

router.post('/:deviceId/key', async (req: AuthRequest, res) => {
  try {
    const { deviceId } = req.params;
    const { keyCode } = req.body;

    const result = await sendControlRequest(deviceId, '/api/control/key', { keyCode });
    logOperation(deviceId, req.user?.id, 'key', `按键码: ${keyCode}`, result.success ? '成功' : '失败');

    res.json(result);
  } catch (error) {
    res.status(500).json({ error: '发送控制指令失败' });
  }
});

// 获取屏幕截图
router.get('/:deviceId/screenshot', async (req, res) => {
  try {
    const { deviceId } = req.params;
    const db = getDatabase();

    const device = db.prepare('SELECT ip, port FROM devices WHERE device_id = ?').get(deviceId) as any;
    if (!device) {
      return res.status(404).json({ error: '设备未找到' });
    }

    const response = await fetch(`http://${device.ip}:${device.port}/api/screen/screenshot`);
    const imageBuffer = Buffer.from(await response.arrayBuffer());

    res.set('Content-Type', 'image/jpeg');
    res.send(imageBuffer);
  } catch (error) {
    console.error('获取截图失败:', error);
    res.status(500).json({ error: '获取截图失败' });
  }
});

// 辅助函数：发送控制请求到设备
async function sendControlRequest(deviceId: string, endpoint: string, data: any): Promise<any> {
  const db = getDatabase();
  const device = db.prepare('SELECT ip, port FROM devices WHERE device_id = ?').get(deviceId) as any;
  
  if (!device) {
    throw new Error('设备未找到');
  }

  const response = await fetch(`http://${device.ip}:${device.port}${endpoint}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data)
  });

  return await response.json();
}

// 记录操作日志
function logOperation(deviceId: string, operatorId: number | undefined, type: string, detail: string, result: string) {
  try {
    const db = getDatabase();
    db.prepare(`
      INSERT INTO operations (device_id, operator_id, operation_type, operation_detail, result)
      VALUES (?, ?, ?, ?, ?)
    `).run(deviceId, operatorId || null, type, detail, result);
  } catch (error) {
    console.error('记录操作日志失败:', error);
  }
}

export { router as controlRoutes };
