@echo off
chcp 65001 >nul 2>&1

REM Hospital Device Monitor Server - Startup Script
REM Memory mode, no SQLite required

echo ========================================
echo  Hospital Device Monitor Server
echo ========================================
echo.

REM 1. Check Node.js
node --version >nul 2>&1
if errorlevel 1 (
    echo [FAIL] Node.js not found
    echo Please install from https://nodejs.org/
    pause
    exit /b 1
)
echo [OK] Node.js

REM 2. Check node_modules
if not exist "node_modules" (
    echo [MISSING] node_modules
    echo Installing dependencies...
    call npm install
    if not exist "node_modules" (
        echo [FAIL] npm install failed
        pause
        exit /b 1
    )
)
echo [OK] node_modules

REM 3. Check dist
if not exist "dist\server.js" (
    echo [MISSING] dist\server.js
    echo Building project...
    call npm run build
    if not exist "dist\server.js" (
        echo [FAIL] Build failed
        pause
        exit /b 1
    )
)
echo [OK] dist

REM 4. Check .env
if not exist ".env" (
    echo [MISSING] .env
    if exist ".env.example" (
        copy ".env.example" ".env" >nul
    ) else (
        (
            echo PORT=3000
            echo JWT_SECRET=HospitalDevice2026#SecureKey
            echo CORS_ORIGIN=*
        ) > .env
    )
)
echo [OK] .env

REM 5. Check port 3000
netstat -ano | findstr ":3000" >nul
if not errorlevel 1 (
    echo [BUSY] Port 3000 is already in use
    echo Stopping existing process...
    for /f "tokens=5" %%a in ('netstat -ano ^| findstr ":3000"') do (
        taskkill /PID %%a /F >nul 2>&1
    )
)
echo [OK] Port 3000

echo.
echo Starting server...
echo Use: admin / admin
echo.

node dist\server.js
