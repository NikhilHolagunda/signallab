@echo off
cd /d "%~dp0"
docker compose down --remove-orphans
echo SignalLab is stopped. Your data is kept for next time.
pause
