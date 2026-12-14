@echo off
rem =====================================================================
rem  mcadb - mc-adb command line client (adb style)
rem  Thin cmd.exe entry: the implementation lives in .\mcadb\*.ps1, one
rem  module per responsibility. Zero build, zero dependency.
rem  Requires Windows 10+ (curl.exe built in).
rem =====================================================================
chcp 65001 >nul
setlocal
rem The payload is a real file on disk now, so $PSScriptRoot already points at
rem .\mcadb\. MCADB_SELF_DIR still has to be this .cmd's directory (bin\):
rem Find-SyncModJarScript looks there for sync-mod-jar.ps1, which is a sibling
rem of this file, not of the modules in bin\mcadb\.
set "MCADB_SELF_DIR=%~dp0"
if not exist "%~dp0mcadb\main.ps1" (
  echo mcadb: missing %~dp0mcadb\main.ps1
  exit /b 2
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0mcadb\main.ps1" %*
set "EC=%errorlevel%"
rem Double-click (no args) would close the window before the help can be read.
rem Only pause when the window would actually vanish: stdin must be a real
rem console. Piped/redirected invocations (scripts, "| head", CI) skip it.
if "%~1"=="" (
  powershell -NoProfile -Command "if([Console]::IsInputRedirected){exit 1}else{exit 0}"
  if not errorlevel 1 pause
)
exit /b %EC%
