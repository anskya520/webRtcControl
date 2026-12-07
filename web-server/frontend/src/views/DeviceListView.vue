<template>
  <div class="device-list">
    <div class="page-header">
      <h1>设备列表</h1>
      <div class="stats">
        <el-tag type="success">在线: {{ onlineCount }}</el-tag>
        <el-tag type="danger">离线: {{ offlineCount }}</el-tag>
        <el-tag>总计: {{ devices.length }}</el-tag>
      </div>
    </div>

    <el-card shadow="never">
      <el-table
        :data="devices"
        v-loading="loading"
        stripe
        style="width: 100%"
      >
        <el-table-column type="index" width="50" />
        
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag
              :type="row.isOnline ? 'success' : 'danger'"
              size="small"
              effect="dark"
            >
              {{ row.isOnline ? '在线' : '离线' }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column prop="device_id" label="设备ID" width="180" />
        
        <el-table-column prop="model" label="设备型号" min-width="120" />
        
        <el-table-column prop="manufacturer" label="厂商" width="100" />
        
        <el-table-column prop="android_version" label="Android版本" width="120" />
        
        <el-table-column prop="ip" label="IP地址" width="140" />
        
        <el-table-column prop="port" label="端口" width="80" />
        
        <el-table-column label="最后心跳" width="160">
          <template #default="{ row }">
            {{ formatTime(row.last_heartbeat) }}
          </template>
        </el-table-column>

        <el-table-column label="操作" width="280" fixed="right">
          <template #default="{ row }">
            <el-button
              type="primary"
              size="small"
              @click="goToMonitor(row.device_id)"
              :disabled="!row.isOnline"
            >
              <el-icon><VideoCamera /></el-icon>
              监控
            </el-button>
            <el-button
              type="info"
              size="small"
              @click="goToLogs(row.device_id)"
              :disabled="!row.isOnline"
            >
              <el-icon><Document /></el-icon>
              日志
            </el-button>
            <el-button
              type="danger"
              size="small"
              plain
              @click="deleteDevice(row.device_id)"
            >
              <el-icon><Delete /></el-icon>
            </el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import axios from 'axios'

const router = useRouter()
const devices = ref<any[]>([])
const loading = ref(false)
let refreshTimer: ReturnType<typeof setInterval>

const onlineCount = computed(() => devices.value.filter(d => d.isOnline).length)
const offlineCount = computed(() => devices.value.filter(d => !d.isOnline).length)

const fetchDevices = async () => {
  try {
    loading.value = true
    const response = await axios.get('/api/devices')
    devices.value = response.data.devices || []
  } catch (error: any) {
    console.error('获取设备列表失败:', error)
    if (error.response?.status === 401) {
      ElMessage.error('登录已过期，请重新登录')
    } else {
      ElMessage.error('获取设备列表失败: ' + (error.response?.data?.error || error.message))
    }
    devices.value = []
  } finally {
    loading.value = false
  }
}

const formatTime = (timestamp: number) => {
  if (!timestamp) return '-'
  return new Date(timestamp * 1000).toLocaleString('zh-CN')
}

const goToMonitor = (deviceId: string) => {
  router.push(`/monitor/${deviceId}`)
}

const goToLogs = (deviceId: string) => {
  router.push(`/logs/${deviceId}`)
}

const deleteDevice = async (deviceId: string) => {
  try {
    await ElMessageBox.confirm('确定要删除该设备吗？', '确认删除', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning'
    })
    
    await axios.delete(`/api/devices/${deviceId}`)
    ElMessage.success('设备已删除')
    fetchDevices()
  } catch (error: any) {
    if (error !== 'cancel') {
      ElMessage.error('删除失败')
    }
  }
}

onMounted(() => {
  fetchDevices()
  // 每5秒自动刷新
  refreshTimer = setInterval(fetchDevices, 5000)
})

onUnmounted(() => {
  clearInterval(refreshTimer)
})
</script>

<style scoped>
.device-list {
  padding: 0;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
}

.page-header h1 {
  font-size: 24px;
  font-weight: 600;
  color: #303133;
}

.stats {
  display: flex;
  gap: 12px;
}
</style>
