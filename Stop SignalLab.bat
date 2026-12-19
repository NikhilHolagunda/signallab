@echo off
cd /d "%~dp0"
docker compose down
echo SignalLab is stopped. Your data is kept for next time.
pause
