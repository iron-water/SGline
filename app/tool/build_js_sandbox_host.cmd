@echo off
rem Builds build\native\sg_js.dll so `flutter test` can run the QuickJS sandbox
rem tests on Windows. Android builds the same sources via native\CMakeLists.txt.
rem Usage (from anywhere): tool\build_js_sandbox_host.cmd
setlocal
set "APP=%~dp0.."
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
for /f "usebackq delims=" %%i in (`"%VSWHERE%" -latest -products * -find VC\Auxiliary\Build\vcvars64.bat`) do set "VCVARS=%%i"
if not defined VCVARS (
  echo MSVC vcvars64.bat not found; install the C++ Build Tools. 1>&2
  exit /b 1
)
call "%VCVARS%" >nul || exit /b 1
set "OUT=%APP%\build\native"
if not exist "%OUT%" mkdir "%OUT%"
set "N=%APP%\native"
rem /J: unsigned char, as upstream builds with -funsigned-char.
cl /nologo /O2 /LD /std:c11 /experimental:c11atomics /J /w ^
  /DWIN32_LEAN_AND_MEAN /D_WIN32_WINNT=0x0601 ^
  "%N%\sg_js.c" "%N%\quickjs\quickjs.c" "%N%\quickjs\libregexp.c" ^
  "%N%\quickjs\libunicode.c" "%N%\quickjs\dtoa.c" ^
  /Fo"%OUT%\\" /Fe"%OUT%\sg_js.dll" /link /NOLOGO || exit /b 1
echo Built %OUT%\sg_js.dll
