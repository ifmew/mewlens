@echo off
python -B "%~dp0desktop\intercom.py" %*
if errorlevel 1 pause
