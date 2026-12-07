@echo off
chcp 65001 >nul
cd /d "%~dp0"

echo 正在启动 JM 书库（源码模式）...
python -m jmlib.server --port 8765
pause
