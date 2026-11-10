@echo off
chcp 65001 >nul
title 银铃药守 · 一键演示启动
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\start-demo.ps1"
pause
