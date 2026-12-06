@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo Instalando NDT Match Manager...
py -3 -m venv .venv 2>nul || python -m venv .venv
if not exist .venv\Scripts\python.exe (
  echo.
  echo No se encuentra Python. Instalalo desde https://www.python.org/downloads/ marcando "Add python.exe to PATH" y vuelve a ejecutar este fichero.
  pause
  exit /b 1
)
.venv\Scripts\python -m pip install --upgrade pip
.venv\Scripts\python -m pip install -r requirements.txt
echo.
echo Instalacion terminada. Para arrancar, haz doble clic en "NDT Match Manager.bat".
pause
