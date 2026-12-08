@echo off
chcp 65001 >nul
cd /d "%~dp0"

echo Starting JMshuku (source mode)...
python -m jmlib.server --port 8765
pause
