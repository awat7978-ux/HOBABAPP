@echo off
cd /d "%~dp0"
py -3.12 -m venv .venv || py -3 -m venv .venv || goto :err
.venv\Scripts\python -m pip install -r requirements.txt || goto :err
echo Done. Now run run.bat
pause
exit /b
:err
echo Install failed. Send a screenshot of this window.
pause
