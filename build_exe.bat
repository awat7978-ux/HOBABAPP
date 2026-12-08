@echo off
cd /d "%~dp0"
if not exist .venv\Scripts\python.exe (echo Run install.bat first. & pause & exit /b 1)
.venv\Scripts\python -m pip install pyinstaller || goto :err
.venv\Scripts\python make_icon.py || goto :err
.venv\Scripts\python -m PyInstaller --noconfirm --windowed --name Hobab --icon hobab.ico --add-data "web;web" --collect-all pyaudiowpatch --collect-all webview --collect-all pyvirtualcam main.py || goto :err
set "TARGET=%LOCALAPPDATA%\Programs\Hobab"
robocopy "dist\Hobab" "%TARGET%" /MIR /R:1 /W:1 >nul
if errorlevel 8 (echo Close Hobab from the tray, then run this again. & goto :err)
powershell -NoProfile -Command "$s=New-Object -ComObject WScript.Shell; foreach($d in @([Environment]::GetFolderPath('Desktop'),[Environment]::GetFolderPath('Programs'))){$l=$s.CreateShortcut((Join-Path $d 'Hobab.lnk')); $l.TargetPath=(Join-Path $env:LOCALAPPDATA 'Programs\Hobab\Hobab.exe'); $l.WorkingDirectory=(Join-Path $env:LOCALAPPDATA 'Programs\Hobab'); $l.Save()}" || goto :err
echo.
echo Done. Open Hobab from the desktop icon.
pause
exit /b 0
:err
echo Build failed. Send a screenshot of this window.
pause
exit /b 1
