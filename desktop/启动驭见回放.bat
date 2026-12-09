@echo off
setlocal
cd /d "%~dp0"
if exist "..\..\work\replay-python\onnxruntime" set "PYTHONPATH=%CD%\..\..\work\replay-python"
if exist "..\..\..\work\replay-python\onnxruntime" set "PYTHONPATH=%CD%\..\..\..\work\replay-python"
set "PYTHONDONTWRITEBYTECODE=1"
if "%~1"=="" goto sample
if exist "%LOCALAPPDATA%\Programs\Python\Python314\python.exe" (
    "%LOCALAPPDATA%\Programs\Python\Python314\python.exe" app.py %*
) else (
    python app.py %*
)
if errorlevel 1 pause
goto :eof
:sample
if exist "%LOCALAPPDATA%\Programs\Python\Python314\python.exe" (
    "%LOCALAPPDATA%\Programs\Python\Python314\python.exe" app.py --trajectory reminders
) else (
    python app.py --trajectory reminders
)
if errorlevel 1 pause
