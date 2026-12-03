@echo off
chcp 65001 >nul
title 小白 AI 机器人大脑
cd /d "%~dp0"

echo 正在检查 Python 环境...
set PY_CMD=
py -3 --version >nul 2>&1 && set PY_CMD=py -3
if "%PY_CMD%"=="" (
    python --version >nul 2>&1 && set PY_CMD=python
)
if "%PY_CMD%"=="" (
    echo [错误] 未找到 Python 3.10+，请先安装 Python 并勾选 Add to PATH。
    pause
    exit /b 1
)

echo 正在检查并安装 edge-tts 依赖...
%PY_CMD% -m pip install edge-tts >nul 2>&1

echo 启动小白大脑...
%PY_CMD% brain.py
pause
