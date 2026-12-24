@echo off
setlocal enabledelayedexpansion
cd /d "%~dp0"

where node >nul 2>nul
if errorlevel 1 (
  echo [ERROR] Node.js is not installed. Install Node 18+ from https://nodejs.org
  exit /b 2
)

echo ============================================
echo   Jafar Relay Worker - Cloudflare Deploy
echo ============================================

if "%CLOUDFLARE_API_TOKEN%"=="" (
  npx --yes wrangler@latest whoami >nul 2>nul
  if errorlevel 1 (
    echo Logging in to Cloudflare...
    npx --yes wrangler@latest login
    if errorlevel 1 (
      echo [ERROR] Login failed. Set CLOUDFLARE_API_TOKEN and try again.
      exit /b 1
    )
  )
)

set "DEFAULT_TOKEN="
for /f %%T in ('powershell -NoProfile -Command "[guid]::NewGuid().ToString('N')+[guid]::NewGuid().ToString('N')"') do set "DEFAULT_TOKEN=%%T"

set /p RELAY_TOKEN=Relay TOKEN (Enter = auto generate): 
if "%RELAY_TOKEN%"=="" set "RELAY_TOKEN=%DEFAULT_TOKEN%"

set /p PROXY_TOKEN=Separate Gemini tunnel PROXY_TOKEN (Enter = use TOKEN): 
set /p GEMINI_KEY=Gemini API key to store in Worker (optional, Enter = skip): 

echo.
echo Deploying worker...
npx --yes wrangler@latest deploy
if errorlevel 1 (
  echo [ERROR] Deploy failed. Check the output above.
  exit /b 1
)

echo Storing secrets...
> "%TEMP%\jafar_secret.txt" echo %RELAY_TOKEN%
npx --yes wrangler@latest secret put TOKEN < "%TEMP%\jafar_secret.txt"
del "%TEMP%\jafar_secret.txt" >nul 2>nul

if not "%PROXY_TOKEN%"=="" (
  > "%TEMP%\jafar_secret.txt" echo %PROXY_TOKEN%
  npx --yes wrangler@latest secret put PROXY_TOKEN < "%TEMP%\jafar_secret.txt"
  del "%TEMP%\jafar_secret.txt" >nul 2>nul
  set "TUNNEL_TOKEN=%PROXY_TOKEN%"
) else (
  set "TUNNEL_TOKEN=%RELAY_TOKEN%"
)

if not "%GEMINI_KEY%"=="" (
  > "%TEMP%\jafar_secret.txt" echo %GEMINI_KEY%
  npx --yes wrangler@latest secret put GEMINI_API_KEY < "%TEMP%\jafar_secret.txt"
  del "%TEMP%\jafar_secret.txt" >nul 2>nul
  echo Gemini API key stored in Worker.
) else (
  echo Gemini key not stored in Worker - enter it in the Android app settings.
)

echo.
echo ============================================
echo Worker deployed successfully!
echo Copy the https://....workers.dev URL from the output above, then in Android Settings:
echo   Gemini base URL / tunnel:  ^<worker-url^>/gemini
echo   Tunnel token:              %TUNNEL_TOKEN%
echo   PC relay URL:              ^<worker-url^>
echo   PC relay token:            %RELAY_TOKEN%
echo.
echo Relay TOKEN: %RELAY_TOKEN%
echo Put JAFAR_URL and JAFAR_TOKEN in pc\.env (see docs\PC_AGENT_FA.md).
echo ============================================
endlocal
