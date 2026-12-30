@echo off
setlocal
cd /d "%~dp0"
set "PYTHONUTF8=1"
set "PYTHONPATH=%CD%\twin-server\src"
set "TWIN_SERVER_URL=http://127.0.0.1:8000"
where npm.cmd >nul 2>nul || (echo Install Node.js 24.12+ first. & goto failed)
if not exist "node_modules\.bin\vite.cmd" (
    call npm.cmd ci
    if errorlevel 1 goto failed
)
where uv.exe >nul 2>nul
if not errorlevel 1 (
    uv sync --locked --project twin-server
    if errorlevel 1 goto failed
)
if not exist "twin-server\.venv\Scripts\python.exe" (
    echo Install uv and run this file again.
    goto failed
)
call npm.cmd run build
if errorlevel 1 goto failed
if /I "%~1"=="--test" goto tests
"twin-server\.venv\Scripts\python.exe" -m twin_server.demo %*
exit /b %errorlevel%

:tests
call npm.cmd test
if errorlevel 1 exit /b 1
pushd twin-server
".venv\Scripts\python.exe" -m pytest -q
set "RESULT=%errorlevel%"
popd
exit /b %RESULT%

:failed
if "%~1"=="" pause
exit /b 1
