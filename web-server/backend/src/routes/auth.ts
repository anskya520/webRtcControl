import { Router } from 'express';
import { generateToken } from '../middleware/auth';

const router = Router();

// 临时硬编码管理员账号（生产环境请使用数据库）
const TEMP_ADMIN = {
  id: 1,
  username: 'admin',
  password: 'admin',  // 明文密码，仅用于临时测试
  role: 'admin'
};

// 登录
router.post('/login', (req, res) => {
  try {
    const { username, password } = req.body;
    console.log(`[登录请求] 用户名: ${username}`);
    
    if (username !== TEMP_ADMIN.username) {
      console.log(`[登录失败] 用户不存在: ${username}`);
      return res.status(401).json({ error: '用户名或密码错误' });
    }

    if (password !== TEMP_ADMIN.password) {
      console.log(`[登录失败] 密码不匹配: ${username}`);
      return res.status(401).json({ error: '用户名或密码错误' });
    }

    const token = generateToken({
      id: TEMP_ADMIN.id,
      username: TEMP_ADMIN.username,
      role: TEMP_ADMIN.role
    });

    console.log(`[登录成功] 用户: ${username}`);

    res.json({
      token,
      user: {
        id: TEMP_ADMIN.id,
        username: TEMP_ADMIN.username,
        role: TEMP_ADMIN.role
      }
    });
  } catch (error) {
    console.error('[登录错误]', error);
    res.status(500).json({ error: '登录失败' });
  }
});

// 验证Token
router.get('/verify', (req, res) => {
  res.json({ valid: true });
});

export { router as authRoutes };
