# 医院设备远程监控平台 - 启动脚本 (PowerShell)
# 纯内存模式，无需 SQLite 数据库

$ErrorActionPreference = "Stop"

Write-Host "========================================"
Write-Host " Hospital Device Monitor Server"
Write-Host "========================================"
Write-Host ""

# 1. Check Node.js
Write-Host "Checking Node.js..." -NoNewline
$node = Get-Command node -ErrorAction SilentlyContinue
if (-not $node) {
    Write-Host " [FAIL]" -ForegroundColor Red
    Write-Host "ERROR: Node.js not found. Please install from https://nodejs.org/"
    Read-Host "Press Enter to exit"
    exit 1
}
Write-Host " [OK]" -ForegroundColor Green

# 2. Check node_modules
Write-Host "Checking node_modules..." -NoNewline
if (-not (Test-Path "node_modules")) {
    Write-Host " [MISSING]" -ForegroundColor Yellow
    Write-Host "Installing dependencies..."
    npm install
    if (-not (Test-Path "node_modules")) {
        Write-Host "ERROR: npm install failed" -ForegroundColor Red
        Read-Host "Press Enter to exit"
        exit 1
    }
}
Write-Host " [OK]" -ForegroundColor Green

# 3. Check dist
Write-Host "Checking dist..." -NoNewline
if (-not (Test-Path "dist\server.js")) {
    Write-Host " [MISSING]" -ForegroundColor Yellow
    Write-Host "Building project..."
    npm run build
    if (-not (Test-Path "dist\server.js")) {
        Write-Host "ERROR: Build failed" -ForegroundColor Red
        Read-Host "Press Enter to exit"
        exit 1
    }
}
Write-Host " [OK]" -ForegroundColor Green

# 4. Check .env
Write-Host "Checking .env..." -NoNewline
if (-not (Test-Path ".env")) {
    Write-Host " [MISSING]" -ForegroundColor Yellow
    Write-Host "Creating .env from example..."
    if (Test-Path ".env.example") {
        Copy-Item ".env.example" ".env"
    } else {
        @"
PORT=3000
JWT_SECRET=HospitalDevice2026#SecureKey
CORS_ORIGIN=*
"@ | Out-File -FilePath ".env" -Encoding UTF8
    }
}
Write-Host " [OK]" -ForegroundColor Green

# 5. Check port 3000
Write-Host "Checking port 3000..." -NoNewline
$portInUse = netstat -ano | Select-String ":3000"
if ($portInUse) {
    Write-Host " [BUSY]" -ForegroundColor Yellow
    Write-Host "WARNING: Port 3000 is already in use."
    Write-Host "You may have another server running."
    Write-Host ""
    Write-Host "Options:"
    Write-Host "  1. Press Enter to stop existing process and restart"
    Write-Host "  2. Type 'n' to cancel"
    $choice = Read-Host "Choice"
    if ($choice -ne 'n') {
        $portInUse | ForEach-Object {
            $parts = $_ -split '\s+'
            $pid = $parts[$parts.Length - 1]
            if ($pid -match '^\d+$') {
                Stop-Process -Id $pid -Force
            }
        }
    } else {
        exit 1
    }
} else {
    Write-Host " [OK]" -ForegroundColor Green
}

Write-Host ""
Write-Host "Starting server..."
Write-Host "Use: admin / admin"
Write-Host ""

# Start server
node dist\server.js
