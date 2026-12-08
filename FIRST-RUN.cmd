@echo off
rem Double-click me (Windows, from a source checkout): sets up the toolchain and builds the camera app.
rem Needs Python 3.9+ (python.org). The same steps on any OS: python tool/run.py setup / build / gui
set PY=python
where py >nul 2>&1 && set PY=py -3
%PY% --version >nul 2>&1 || (echo Python 3 not found: install it from https://www.python.org/downloads/ & pause & exit /b 1)
%PY% "%~dp0tool\run.py" doctor
%PY% "%~dp0tool\run.py" setup && %PY% "%~dp0tool\run.py" build
echo.
pause
