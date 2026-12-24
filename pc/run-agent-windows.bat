@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

if exist ".env" (
  for /f "usebackq tokens=1,* delims==" %%A in (".env") do (
    set "KEY=%%A"
    if not "!KEY!"=="" if not "!KEY:~0,1!"=="#" set "%%A=%%B"
  )
)

if "%JAFAR_URL%"=="" goto :missing
if "%JAFAR_TOKEN%"=="" goto :missing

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

echo Starting Jafar PC Agent... (Ctrl+C to stop)
"%PYV%" agent.py
exit /b %errorlevel%

:missing
echo [ERROR] JAFAR_URL and JAFAR_TOKEN are not set.
echo   1) Copy pc\.env.example to pc\.env
echo   2) Fill JAFAR_URL (Worker URL) and JAFAR_TOKEN
echo   3) Run pc\run-agent-windows.bat again
exit /b 2
