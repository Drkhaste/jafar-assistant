@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

if exist ".env" (
  for /f "usebackq tokens=1,* delims==" %%A in (".env") do (
    set "KEY=%%A"
    if not "!KEY!"=="" if not "!KEY:~0,1!"=="#" set "%%A=%%B"
  )
)

if "%TELEGRAM_BOT_TOKEN%"=="" goto :missing
if "%TELEGRAM_ALLOWED_CHAT_IDS%"=="" goto :missing

where py >nul 2>nul
if %errorlevel%==0 (
  set "PYCMD=py -3"
) else (
  set "PYCMD=python"
)

if not exist ".venv\Scripts\python.exe" (
  echo Creating Python virtual environment...
  %PYCMD% -m venv .venv
  if errorlevel 1 (
    echo Failed to create venv. Install Python 3.10+ from https://python.org and try again.
    exit /b 1
  )
)

set "PYV=.venv\Scripts\python.exe"
"%PYV%" -c "import websockets, mss, PIL, psutil" >nul 2>nul
if errorlevel 1 (
  echo Installing dependencies...
  "%PYV%" -m pip install --quiet --upgrade pip
  "%PYV%" -m pip install --quiet -r requirements.txt
  if errorlevel 1 exit /b 1
)

echo Starting Jafar Telegram bot... (Ctrl+C to stop)
"%PYV%" telegram_bot.py
exit /b %errorlevel%

:missing
echo [ERROR] TELEGRAM_BOT_TOKEN and TELEGRAM_ALLOWED_CHAT_IDS are not set.
echo   Put them in pc\.env (copy from pc\.env.example) and run again.
exit /b 2
