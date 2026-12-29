@echo off
setlocal
cd /d "%~dp0"
where node >nul 2>nul || (echo Install Node.js 22 or newer and reopen this file. & pause & exit /b 1)
echo 1. Local test, no OpenAI requests [default]
echo 2. Allow ONE optional paid Live session with your own API key
choice /c 12 /t 15 /d 1 /m "Choose mode"
if errorlevel 2 goto live
node server.mjs
goto done
:live
powershell.exe -NoProfile -Command "if (-not $env:OPENAI_API_KEY) { $s = Read-Host 'OpenAI project key, hidden input' -AsSecureString; $env:OPENAI_API_KEY = [System.Net.NetworkCredential]::new('', $s).Password }; try { node server.mjs --allow-live } finally { Remove-Item Env:OPENAI_API_KEY -ErrorAction SilentlyContinue }"
:done
pause
