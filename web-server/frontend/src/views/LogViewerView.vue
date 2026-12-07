<template>
  <div class="log-viewer">
    <div class="page-header">
      <h1>
        <el-icon><Document /></el-icon>
        日志查看 - {{ deviceId }}
      </h1>
      <div class="header-actions">
        <el-button-group>
          <el-button @click="goBack" size="small">
            <el-icon><Back /></el-icon>
            返回
          </el-button>
        </el-button-group>
      </div>
    </div>

    <el-card shadow="hover" class="log-card">
      <template #header>
        <div class="log-header">
          <div class="filters">
            <el-input
              v-model="filterTag"
              placeholder="按标签过滤"
              size="small"
              clearable
              style="width: 180px"
              @keyup.enter="applyFilter"
              @clear="applyFilter"
            />
            <el-select
              v-model="filterLevel"
              placeholder="日志级别"
              size="small"
              clearable
              style="width: 120px"
              @change="applyFilter"
            >
              <el-option label="Verbose" value="V" />
              <el-option label="Debug" value="D" />
              <el-option label="Info" value="I" />
              <el-option label="Warning" value="W" />
              <el-option label="Error" value="E" />
              <el-option label="Fatal" value="F" />
            </el-select>
            <el-button type="primary" size="small" @click="applyFilter">
              <el-icon><Search /></el-icon>
              筛选
            </el-button>
            <el-button type="info" size="small" @click="clearFilter">
              <el-icon><RefreshLeft /></el-icon>
              清除
            </el-button>
            <span class="filter-info" v-if="filterTag || filterLevel">
              已过滤: {{ total }} / {{ allLogs.length }} 条
            </span>
          </div>
          <div class="actions">
            <el-button
              :type="isRealTime ? 'success' : 'default'"
              size="small"
              @click="toggleRealTime"
            >
              <el-icon><VideoPlay v-if="!isRealTime" /><VideoPause v-else /></el-icon>
              {{ isRealTime ? '实时中' : '开启实时' }}
            </el-button>
            <el-button size="small" @click="exportLogs">
              <el-icon><Download /></el-icon>
              导出
            </el-button>
          </div>
        </div>
      </template>

      <div class="log-table-container">
        <el-table
          :data="logs"
          v-loading="loading"
          height="calc(100vh - 300px)"
          stripe
          size="small"
        >
          <el-table-column prop="timestamp" label="时间" width="160" />
          
          <el-table-column prop="level" label="级别" width="70">
            <template #default="{ row }">
              <el-tag
                :type="getLevelType(row.level)"
                size="small"
                effect="dark"
              >
                {{ row.level }}
              </el-tag>
            </template>
          </el-table-column>
          
          <el-table-column prop="tag" label="标签" width="150" />
          
          <el-table-column prop="pid" label="PID" width="70" />
          
          <el-table-column prop="message" label="消息" min-width="300" show-overflow-tooltip />
        </el-table>
      </div>

      <div class="log-pagination">
        <el-pagination
          v-model:current-page="currentPage"
          v-model:page-size="pageSize"
          :page-sizes="[50, 100, 200, 500]"
          :total="total"
          layout="total, sizes, prev, pager, next"
        />
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import axios from 'axios'

const route = useRoute()
const router = useRouter()
const deviceId = computed(() => route.params.deviceId as string)

// 后端返回的全部日志（不过滤），前端做即时过滤+分页
const allLogs = ref<any[]>([])
const loading = ref(false)
const filterTag = ref('')
const filterLevel = ref('')
const isRealTime = ref(false)
const currentPage = ref(1)
const pageSize = ref(100)

// WebSocket
let ws: WebSocket | null = null
let refreshTimer: ReturnType<typeof setInterval>

// 前端即时过滤（不依赖后端往返）
const filteredLogs = computed(() => {
  return allLogs.value.filter(log => {
    if (filterTag.value) {
      const tag = (log.tag || '').toLowerCase()
      if (!tag.includes(filterTag.value.toLowerCase())) return false
    }
    if (filterLevel.value && log.level !== filterLevel.value) {
      return false
    }
    return true
  })
})

// 前端分页
const total = computed(() => filteredLogs.value.length)
const logs = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return filteredLogs.value.slice(start, start + pageSize.value)
})

const fetchLogs = async () => {
  try {
    loading.value = true
    const response = await axios.get(`/api/logs/${deviceId.value}/remote`, {
      params: {
        limit: 500 // 多拿一些，前端做过滤+分页
      }
    })
    allLogs.value = response.data.logs || []
  } catch (error: any) {
    console.error('获取日志失败:', error)
    const msg = error.response?.data?.error || error.message || '未知错误'
    ElMessage.error(`获取日志失败: ${msg}`)
  } finally {
    loading.value = false
  }
}

const applyFilter = () => {
  currentPage.value = 1
  // 纯前端过滤，computed 自动更新，不需要重新请求后端
}

const clearFilter = () => {
  filterTag.value = ''
  filterLevel.value = ''
  currentPage.value = 1
}

const toggleRealTime = () => {
  isRealTime.value = !isRealTime.value
  
  if (isRealTime.value) {
    connectLogStream()
  } else {
    ws?.close()
  }
}

const connectLogStream = () => {
  const wsUrl = `${window.location.protocol === 'https:' ? 'wss:' : 'ws:'}//${window.location.host}/ws?type=client`
  
  ws = new WebSocket(wsUrl)
  
  ws.onopen = () => {
    ws?.send(JSON.stringify({
      type: 'subscribe_device',
      deviceId: deviceId.value,
      stream: 'logs'
    }))
  }
  
  ws.onmessage = (event) => {
    const message = JSON.parse(event.data)
    if (message.type === 'log_entry') {
      // 加入原始日志列表，filteredLogs computed 会自动按 tag/level 过滤
      allLogs.value.unshift(message.data)
      if (allLogs.value.length > 2000) {
        allLogs.value = allLogs.value.slice(0, 2000)
      }
    }
  }
  
  ws.onclose = () => {
    isRealTime.value = false
  }
}

const exportLogs = () => {
  // 导出过滤后的日志
  const content = filteredLogs.value.map(log => 
    `${log.timestamp} ${log.level} ${log.tag} ${log.message}`
  ).join('\n')
  
  const blob = new Blob([content], { type: 'text/plain' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `logs_${deviceId.value}_${Date.now()}.txt`
  a.click()
  URL.revokeObjectURL(url)
  
  ElMessage.success(`已导出 ${filteredLogs.value.length} 条日志`)
}

const getLevelType = (level: string) => {
  switch (level) {
    case 'V': return 'info'
    case 'D': return 'info'
    case 'I': return 'success'
    case 'W': return 'warning'
    case 'E': return 'danger'
    case 'F': return 'danger'
    default: return 'info'
  }
}

const goBack = () => {
  router.push('/devices')
}

onMounted(() => {
  fetchLogs()
  // 每10秒刷新（只刷新原始数据，过滤由前端 computed 维护）
  refreshTimer = setInterval(() => {
    if (!isRealTime.value) {
      fetchLogs()
    }
  }, 10000)
})

onUnmounted(() => {
  clearInterval(refreshTimer)
  ws?.close()
})
</script>

<style scoped>
.log-viewer {
  padding: 0;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}

.page-header h1 {
  font-size: 20px;
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 8px;
}

.log-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.filters {
  display: flex;
  gap: 8px;
  align-items: center;
}

.filter-info {
  font-size: 12px;
  color: var(--el-text-color-secondary);
  white-space: nowrap;
}

.actions {
  display: flex;
  gap: 8px;
}

.log-table-container {
  margin-bottom: 16px;
}

.log-pagination {
  display: flex;
  justify-content: flex-end;
}
</style>
