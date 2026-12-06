@echo off
cd /d "%~dp0"
if not exist .venv\Scripts\python.exe (
  echo Primero ejecuta instalar.bat
  pause
  exit /b 1
)
echo NDT Match Manager en marcha. No cierres esta ventana mientras se use el programa.
.venv\Scripts\python iniciar.py
pause
