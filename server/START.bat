@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo === سرور محلی مدیریت کلاس بشری 1.6.9 ===
where node >nul 2>&1
if errorlevel 1 (
  echo Node.js یافت نشد. نصب از nodejs.org لازم است.
  pause
  exit /b 1
)
if not exist node_modules (
  echo نصب وابستگی‌ها...
  call npm install --omit=dev
)
echo.
echo سرور در حال اجراست. مرورگر با تم بنفش باز می‌شود.
echo لینک را در اپ، تب سرور، قسمت سرور محلی وارد کنید:
echo http://IP-همین-کامپیوتر:3000
echo.
node server.js
pause
