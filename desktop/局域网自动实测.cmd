@echo off
cd /d "%~dp0"
python -B -u lab.py --lan --auto --wait 180 --align
pause
