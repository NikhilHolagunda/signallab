@echo off
title SignalLab
cd /d "%~dp0"
docker info >nul 2>&1
if errorlevel 1 (
  echo Docker Desktop is not running. Open Docker Desktop, wait until it says "running", then try again.
  pause
  exit /b 1
)
if not exist ".env" (
  echo First time: creating .env with a random secret...
  powershell -NoProfile -Command "$b = New-Object byte[] 48; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); $s = [Convert]::ToBase64String($b); (Get-Content .env.example) -replace '^JWT_SECRET=$', ('JWT_SECRET=' + $s) | Set-Content .env"
)
echo Starting SignalLab. The first start takes several minutes...
docker compose up -d --build --remove-orphans
if errorlevel 1 (
  echo Something went wrong. Copy the text above and send it to Claude.
  pause
  exit /b 1
)
timeout /t 20 /nobreak >nul
start "" http://localhost:3000
echo SignalLab is running at http://localhost:3000  (close it with "Stop SignalLab.bat")
pause
