@echo off
setlocal
cd /d "%~dp0.."
set "PYTHONUTF8=1"
python -u -B tests\k40_tailcat.py --developer --preview
if errorlevel 1 pause
endlocal
