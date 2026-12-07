<template>
  <div id="app">
    <router-view />
  </div>
</template>

<style>
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}

body {
  font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Helvetica Neue', Arial, sans-serif;
  background-color: #f0f2f5;
}

#app {
  width: 100%;
  height: 100vh;
}

.el-table th {
  background-color: #f5f7fa !important;
  font-weight: 600;
}

.status-online {
  color: #67c23a;
}

.status-offline {
  color: #f56c6c;
}
</style>
