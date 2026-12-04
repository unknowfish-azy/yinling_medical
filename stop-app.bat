@echo off
chcp 65001 >nul
title 银铃药守 · 停止端口占用
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\stop-app.ps1" %*
if errorlevel 1 pause
