@echo off
setlocal
cd /d "%~dp0"
if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "PATH=%LOCALAPPDATA%\Android\Sdk\platform-tools;%PATH%"
if exist "%~dp0platform-tools\adb.exe" set "PATH=%~dp0platform-tools;%PATH%"
where adb.exe >nul 2>nul || (
  echo Android Platform Tools missing. See README.md.
  pause
  exit /b 1
)
adb devices
where py.exe >nul 2>nul
if errorlevel 1 (
  python -X utf8 guide.py --usb
) else (
  py -3 -X utf8 guide.py --usb
)
pause
