/**
 * 内存数据库模拟（替代 SQLite，用于临时部署）
 * 提供兼容 better-sqlite3 的 API
 * 
 * 核心改进：使用统一的参数计数器，按 SQL 中 ? 出现的顺序绑定参数
 */

interface MemoryTable {
  [key: string]: any[];
}

const memoryDB: { tables: MemoryTable } = {
  tables: {}
};

let db: MockDatabase | null = null;

// ─── 辅助函数：解析 SQL 中的值占位符 ───

/**
 * 解析单个值表达式，返回对应的实际值
 * 支持: ? (参数占位), 'literal' (字符串字面量), unixepoch(), NULL, 数字
 */
function resolveValue(expr: string, nextParam: () => any): any {
  expr = expr.trim();
  if (expr === '?') return nextParam();
  if (expr.toUpperCase() === 'NULL') return null;
  if (expr === 'unixepoch()') return Math.floor(Date.now() / 1000);
  if (expr.startsWith("'") && expr.endsWith("'")) return expr.slice(1, -1);
  // COALESCE(?, col) → 如果参数非null用参数，否则用现有值
  const coalesceMatch = expr.match(/^COALESCE\s*\(\s*\?\s*,\s*(\w+)\s*\)$/i);
  if (coalesceMatch) {
    const paramVal = nextParam();
    return { __coalesce__: true, param: paramVal, fallbackCol: coalesceMatch[1] };
  }
  // 纯数字
  if (/^-?\d+$/.test(expr)) return parseInt(expr, 10);
  if (/^-?\d+\.\d+$/.test(expr)) return parseFloat(expr);
  return expr;
}

/**
 * 从 SET 子句中解析列值对
 * 输入: "model = ?, status = 'online', updated_at = unixepoch()"
 * 输出: { model: paramValue, status: 'online', updated_at: timestamp }
 */
function parseSetClause(setClause: string, nextParam: () => any): Record<string, any> {
  const result: Record<string, any> = {};
  // 按逗号分割，但要小心不在引号内的逗号
  const parts = splitByComma(setClause);
  for (const part of parts) {
    const match = part.match(/^(\w+)\s*=\s*(.+)$/s);
    if (match) {
      const col = match[1].trim();
      const val = resolveValue(match[2], nextParam);
      if (val && typeof val === 'object' && val.__coalesce__) {
        // COALESCE 特殊处理：在 matchConditions 中不会用到，在 UPDATE 时单独处理
        result[col] = val;
      } else {
        result[col] = val;
      }
    }
  }
  return result;
}

/**
 * 从 WHERE 子句中解析条件
 * 输入: "device_id = ? AND status = ?"
 * 输出: [{ column: 'device_id', value: 'xxx' }, { column: 'status', value: 'online' }]
 */
function parseWhereClause(whereClause: string, nextParam: () => any): Array<{ column: string; value: any; operator: string }> {
  const conditions: Array<{ column: string; value: any; operator: string }> = [];
  const parts = whereClause.split(/\s+AND\s+/i);
  for (const part of parts) {
    const match = part.match(/^(\w+)\s*(=|LIKE|>|<|>=|<=|!=)\s*(.+)$/s);
    if (match) {
      const column = match[1].trim();
      const operator = match[2].toUpperCase();
      const val = resolveValue(match[3], nextParam);
      conditions.push({ column, value: val, operator });
    }
  }
  return conditions;
}

/**
 * 找到匹配的闭括号位置（处理嵌套括号）
 * @param str 字符串
 * @param start 开始括号 '(' 的位置
 * @returns 匹配的 ')' 位置，找不到返回 -1
 */
function findMatchingParen(str: string, start: number): number {
  let depth = 0;
  for (let i = start; i < str.length; i++) {
    if (str[i] === '(') depth++;
    if (str[i] === ')') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

/**
 * 安全地按逗号分割（不分割引号内的逗号）
 */
function splitByComma(str: string): string[] {
  const parts: string[] = [];
  let current = '';
  let inQuotes = false;
  let parenDepth = 0;
  for (let i = 0; i < str.length; i++) {
    const ch = str[i];
    if (ch === "'" && str[i - 1] !== '\\') inQuotes = !inQuotes;
    if (ch === '(') parenDepth++;
    if (ch === ')') parenDepth--;
    if (ch === ',' && !inQuotes && parenDepth === 0) {
      parts.push(current.trim());
      current = '';
    } else {
      current += ch;
    }
  }
  if (current.trim()) parts.push(current.trim());
  return parts;
}

// ─── MockStatement ───

class MockStatement {
  private sql: string;

  constructor(sql: string) {
    // 规范化空白，便于正则匹配
    this.sql = sql.trim().replace(/\s+/g, ' ');
  }

  get(...params: any[]): any {
    const results = this.executeQuery(params);
    return results.length > 0 ? results[0] : undefined;
  }

  all(...params: any[]): any[] {
    return this.executeQuery(params);
  }

  run(...params: any[]): { changes: number; lastInsertRowid: number } {
    return this.executeUpdate(params);
  }

  transaction(fn: Function): Function {
    return fn;
  }

  // ─── 查询执行（SELECT） ───

  private executeQuery(params: any[]): any[] {
    const sql = this.sql;
    let paramIdx = 0;
    const nextParam = () => params[paramIdx++];

    // SELECT COUNT(*) as count FROM table
    const countMatch = sql.match(/^SELECT\s+COUNT\(\*\)\s+as\s+(\w+)\s+FROM\s+(\w+)(?:\s+WHERE\s+(.+))?$/i);
    if (countMatch) {
      const alias = countMatch[1];
      const table = countMatch[2];
      let tableData = memoryDB.tables[table] || [];
      if (countMatch[3]) {
        const conditions = parseWhereClause(countMatch[3], nextParam);
        tableData = tableData.filter(row => this.matchConditions(row, conditions));
      }
      return [{ [alias]: tableData.length }];
    }

    // SELECT cols FROM table WHERE conditions ORDER BY col DESC LIMIT n/?
    // 先尝试带 WHERE 的查询
    const selectWhereMatch = sql.match(/^SELECT\s+(.+?)\s+FROM\s+(\w+)\s+WHERE\s+(.+?)(?:\s+ORDER\s+BY\s+(\w+)\s+(ASC|DESC))?(?:\s+LIMIT\s+(\d+|\?))?$/i);
    if (selectWhereMatch) {
      const cols = selectWhereMatch[1];
      const table = selectWhereMatch[2];
      const whereClause = selectWhereMatch[3];
      const orderCol = selectWhereMatch[4];
      const orderDir = selectWhereMatch[5]?.toUpperCase() || 'DESC';

      let tableData = [...(memoryDB.tables[table] || [])];
      const conditions = parseWhereClause(whereClause, nextParam);
      tableData = tableData.filter(row => this.matchConditions(row, conditions));

      if (orderCol) {
        tableData.sort((a, b) => {
          const aVal = a[orderCol];
          const bVal = b[orderCol];
          if (typeof aVal === 'number' && typeof bVal === 'number') {
            return orderDir === 'DESC' ? bVal - aVal : aVal - bVal;
          }
          return orderDir === 'DESC'
            ? String(bVal).localeCompare(String(aVal))
            : String(aVal).localeCompare(String(bVal));
        });
      }

      // LIMIT 可以是数字或 ? 参数
      let limit: number | undefined;
      if (selectWhereMatch[6]) {
        if (selectWhereMatch[6] === '?') {
          const limitVal = nextParam();
          limit = typeof limitVal === 'number' ? limitVal : parseInt(limitVal, 10);
        } else {
          limit = parseInt(selectWhereMatch[6], 10);
        }
      }
      if (limit !== undefined) tableData = tableData.slice(0, limit);
      return this.selectColumns(tableData, cols);
    }

    // SELECT cols FROM table ORDER BY col DESC LIMIT n/? (无 WHERE)
    const selectMatch = sql.match(/^SELECT\s+(.+?)\s+FROM\s+(\w+)(?:\s+ORDER\s+BY\s+(\w+)\s+(ASC|DESC))?(?:\s+LIMIT\s+(\d+|\?))?$/i);
    if (selectMatch) {
      const cols = selectMatch[1];
      const table = selectMatch[2];
      const orderCol = selectMatch[3];
      const orderDir = selectMatch[4]?.toUpperCase() || 'DESC';

      let tableData = [...(memoryDB.tables[table] || [])];

      if (orderCol) {
        tableData.sort((a, b) => {
          const aVal = a[orderCol];
          const bVal = b[orderCol];
          if (typeof aVal === 'number' && typeof bVal === 'number') {
            return orderDir === 'DESC' ? bVal - aVal : aVal - bVal;
          }
          return orderDir === 'DESC'
            ? String(bVal).localeCompare(String(aVal))
            : String(aVal).localeCompare(String(bVal));
        });
      }

      let limit: number | undefined;
      if (selectMatch[5]) {
        if (selectMatch[5] === '?') {
          const limitVal = nextParam();
          limit = typeof limitVal === 'number' ? limitVal : parseInt(limitVal, 10);
        } else {
          limit = parseInt(selectMatch[5], 10);
        }
      }
      if (limit !== undefined) tableData = tableData.slice(0, limit);
      return this.selectColumns(tableData, cols);
    }

    console.warn('[MockDB] 未识别的SQL:', sql);
    return [];
  }

  // ─── 更新执行（INSERT / UPDATE / DELETE） ───

  private executeUpdate(params: any[]): { changes: number; lastInsertRowid: number } {
    const sql = this.sql;
    let paramIdx = 0;
    const nextParam = () => params[paramIdx++];

    // INSERT INTO table (cols) VALUES (vals)
    // 手动解析以处理嵌套括号（如 unixepoch()）
    const insertMatch = sql.match(/^INSERT\s+INTO\s+(\w+)\s*\(/i);
    if (insertMatch) {
      const table = insertMatch[1];
      // 找到列定义的匹配括号
      const colsStart = insertMatch[0].length - 1; // '(' 的位置
      const colsEnd = findMatchingParen(sql, colsStart);
      if (colsEnd === -1) {
        console.warn('[MockDB] INSERT 列括号不匹配:', sql);
        return { changes: 0, lastInsertRowid: 0 };
      }
      const columnsStr = sql.substring(colsStart + 1, colsEnd);

      // 找 VALUES 关键字
      const valuesIdx = sql.indexOf('VALUES', colsEnd);
      if (valuesIdx === -1) {
        console.warn('[MockDB] INSERT 缺少 VALUES:', sql);
        return { changes: 0, lastInsertRowid: 0 };
      }
      // 找 VALUES 后的 '('
      const valsParenStart = sql.indexOf('(', valuesIdx);
      const valsParenEnd = findMatchingParen(sql, valsParenStart);
      if (valsParenEnd === -1) {
        console.warn('[MockDB] INSERT 值括号不匹配:', sql);
        return { changes: 0, lastInsertRowid: 0 };
      }
      const valuesStr = sql.substring(valsParenStart + 1, valsParenEnd);

      const columns = columnsStr.split(',').map(c => c.trim());
      const valueStrs = splitByComma(valuesStr);

      const row: any = {};
      columns.forEach((col, i) => {
        row[col] = resolveValue(valueStrs[i], nextParam);
      });

      // 自动生成 id
      const tableData = memoryDB.tables[table] || [];
      row.id = tableData.length > 0 ? Math.max(...tableData.map(r => r.id || 0)) + 1 : 1;

      // 默认时间戳
      const now = Math.floor(Date.now() / 1000);
      if (row.created_at === undefined) row.created_at = now;
      if (row.updated_at === undefined) row.updated_at = now;
      if (row.registered_at === undefined) row.registered_at = now;
      if (row.received_at === undefined) row.received_at = now;

      if (!memoryDB.tables[table]) memoryDB.tables[table] = [];
      memoryDB.tables[table].push(row);

      console.log(`[MockDB INSERT] table=${table}, id=${row.id}, device_id=${row.device_id || 'N/A'}`);
      return { changes: 1, lastInsertRowid: row.id };
    }

    // UPDATE table SET col1 = val1, col2 = val2 WHERE conditions
    const updateMatch = sql.match(/^UPDATE\s+(\w+)\s+SET\s+(.+?)\s+WHERE\s+(.+)$/i);
    if (updateMatch) {
      const table = updateMatch[1];
      const setClause = updateMatch[2];
      const whereClause = updateMatch[3];

      const tableData = memoryDB.tables[table] || [];
      const setPairs = parseSetClause(setClause, nextParam);
      const conditions = parseWhereClause(whereClause, nextParam);

      let changes = 0;
      tableData.forEach(row => {
        if (this.matchConditions(row, conditions)) {
          for (const [col, val] of Object.entries(setPairs)) {
            if (val && typeof val === 'object' && val.__coalesce__) {
              // COALESCE(?, col) → 参数非 null 用参数，否则保持原值
              row[col] = val.param !== null && val.param !== undefined ? val.param : row[val.fallbackCol];
            } else {
              row[col] = val;
            }
          }
          row.updated_at = Math.floor(Date.now() / 1000);
          changes++;
        }
      });

      console.log(`[MockDB UPDATE] table=${table}, changes=${changes}, setCols=${Object.keys(setPairs).join(',')}`);
      return { changes, lastInsertRowid: 0 };
    }

    // DELETE FROM table WHERE conditions
    const deleteMatch = sql.match(/^DELETE\s+FROM\s+(\w+)\s+WHERE\s+(.+)$/i);
    if (deleteMatch) {
      const table = deleteMatch[1];
      const whereClause = deleteMatch[2];
      const tableData = memoryDB.tables[table] || [];
      const conditions = parseWhereClause(whereClause, nextParam);

      const originalLength = tableData.length;
      memoryDB.tables[table] = tableData.filter(row => !this.matchConditions(row, conditions));
      const changes = originalLength - memoryDB.tables[table].length;

      console.log(`[MockDB DELETE] table=${table}, changes=${changes}`);
      return { changes, lastInsertRowid: 0 };
    }

    console.warn('[MockDB] 未识别的SQL:', sql);
    return { changes: 0, lastInsertRowid: 0 };
  }

  // ─── 条件匹配 ───

  private matchConditions(row: any, conditions: Array<{ column: string; value: any; operator: string }>): boolean {
    return conditions.every(cond => {
      const rowVal = row[cond.column];
      const condVal = cond.value;
      switch (cond.operator) {
        case '=':
          return rowVal === condVal;
        case 'LIKE':
          return String(rowVal).includes(String(condVal).replace(/%/g, ''));
        case '!=':
          return rowVal !== condVal;
        case '>':
          return rowVal > condVal;
        case '<':
          return rowVal < condVal;
        case '>=':
          return rowVal >= condVal;
        case '<=':
          return rowVal <= condVal;
        default:
          return rowVal === condVal;
      }
    });
  }

  // ─── 列选择 ───

  private selectColumns(rows: any[], cols: string): any[] {
    if (cols.trim() === '*') return rows;
    const colList = cols.split(',').map(c => c.trim());
    return rows.map(row => {
      const result: any = {};
      colList.forEach(col => {
        result[col] = row[col];
      });
      return result;
    });
  }
}

// ─── MockDatabase ───

class MockDatabase {
  exec(sql: string) {
    // 解析 CREATE TABLE 语句
    const createTableMatches = sql.match(/CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+(\w+)/gi);
    if (createTableMatches) {
      createTableMatches.forEach(match => {
        const tableMatch = match.match(/CREATE\s+TABLE\s+IF\s+NOT\s+EXISTS\s+(\w+)/i);
        if (tableMatch && !memoryDB.tables[tableMatch[1]]) {
          memoryDB.tables[tableMatch[1]] = [];
        }
      });
    }

    // 解析 CREATE INDEX 语句（忽略，内存数据库不需要索引）
    const createIndexMatches = sql.match(/CREATE\s+INDEX\s+IF\s+NOT\s+EXISTS\s+\w+\s+ON\s+(\w+)/gi);
    if (createIndexMatches) {
      createIndexMatches.forEach(match => {
        const indexMatch = match.match(/ON\s+(\w+)/i);
        if (indexMatch && !memoryDB.tables[indexMatch[1]]) {
          memoryDB.tables[indexMatch[1]] = [];
        }
      });
    }
  }

  prepare(sql: string): MockStatement {
    return new MockStatement(sql);
  }

  transaction(fn: Function): any {
    // 内存数据库不需要事务，直接执行
    return fn;
  }
}

// ─── 导出 ───

export const initDatabase = () => {
  db = new MockDatabase();
  console.log('[数据库] 使用内存模式（无需 SQLite）');

  // 创建表结构
  db.exec(`
    CREATE TABLE IF NOT EXISTS users (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      username TEXT UNIQUE NOT NULL,
      password TEXT NOT NULL,
      role TEXT DEFAULT 'user',
      created_at INTEGER DEFAULT (unixepoch())
    );

    CREATE TABLE IF NOT EXISTS devices (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      device_id TEXT UNIQUE NOT NULL,
      model TEXT,
      manufacturer TEXT,
      android_version TEXT,
      sdk_version INTEGER,
      ip TEXT NOT NULL,
      port INTEGER DEFAULT 7080,
      ws_port INTEGER DEFAULT 7081,
      screen_width INTEGER,
      screen_height INTEGER,
      status TEXT DEFAULT 'offline',
      capabilities TEXT,
      last_heartbeat INTEGER,
      registered_at INTEGER DEFAULT (unixepoch()),
      updated_at INTEGER DEFAULT (unixepoch())
    );

    CREATE TABLE IF NOT EXISTS device_logs (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      device_id TEXT NOT NULL,
      timestamp TEXT,
      pid INTEGER,
      tid INTEGER,
      level TEXT,
      tag TEXT,
      message TEXT,
      received_at INTEGER DEFAULT (unixepoch())
    );

    CREATE TABLE IF NOT EXISTS operations (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      device_id TEXT NOT NULL,
      operator_id INTEGER,
      operation_type TEXT NOT NULL,
      operation_detail TEXT,
      result TEXT,
      created_at INTEGER DEFAULT (unixepoch())
    );

    CREATE INDEX IF NOT EXISTS idx_devices_status ON devices(status);
    CREATE INDEX IF NOT EXISTS idx_device_logs_device_id ON device_logs(device_id);
    CREATE INDEX IF NOT EXISTS idx_device_logs_timestamp ON device_logs(timestamp);
  `);

  console.log('[数据库] 表结构创建完成, tables:', Object.keys(memoryDB.tables).join(', '));
  console.log('[数据库] 初始化完成');
};

export const getDatabase = (): MockDatabase => {
  if (!db) {
    throw new Error('数据库未初始化');
  }
  return db;
};
