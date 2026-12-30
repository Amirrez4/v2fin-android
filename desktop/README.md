# V2Fin Desktop (Windows, macOS & Linux) — v2.3.0

کلاینت دسکتاپ کراس‌پلتفرم **V2Fin** برای **ویندوز (Windows 10/11)**، **مک‌او‌اس (macOS Apple Silicon & Intel)** و **لینوکس (Ubuntu / Debian / Fedora / Arch / KDE / GNOME)** با هماهنگی کامل با سرور `tarazyar.top` و تمام امکانات نسخه اندروید v2.3.0.

## امکانات کلیدی

- **تست دقیق همه کانفیگ‌ها و اتصال به سریع‌ترین سرور (دکمه دستی در صفحه اصلی)**:
  - با کلیک روی دکمه **«⚡ تست دقیق همه کانفیگ‌ها و اتصال به سریع‌ترین»**، برنامه به صورت ۲ مرحله‌ای (تست اولیه همه کانفیگ‌ها + تایید دقیق سرعت کانفیگ‌های سالم) تمام سرورها را ارزیابی کرده و به سریع‌ترین و پایدارترین کانفیگ متصل می‌شود.
- **مدیریت کامل هسته `sing-box` v1.11.4**: دانلود خودکار نسخه رسمی مناسب ویندوز، مک‌او‌اس (`arm64` / `amd64`) و لینوکس (`amd64` / `arm64`).
- **پشتیبانی کامل از پروتکل‌ها**: `VLESS` (Reality / XHTTP / WS / gRPC), `Trojan`, `VMess`, `Shadowsocks`, و `Hysteria2` (شامل Port Hopping با پارامتر `mport`).
- **تنظیم خودکار System Proxy سیستم‌عامل**:
  - **ویندوز**: ثبت در رجیستری `HKCU\...\Internet Settings` + اعمال آنی از طریق `WinINet`.
  - **مک‌او‌اس**: تنظیم خودکار HTTP/HTTPS/SOCKS Proxy روی سرویس‌های فعال شبکه از طریق `networksetup` و بازگردانی کامل هنگام قطع اتصال.
  - **لینوکس**: تنظیم خودکار روی `GNOME` (`gsettings`) و `KDE Plasma` (`kwriteconfig5/6`).
- **دور زدن محدودیت پیش از VPN (Pre-VPN DPI Bypass)**: بازیابی موازی آیپی فعال از `bootstrap.enc` روی ۵ آینه + تکه‌تکه‌کردن `TLS ClientHello`.
- **ورود، تست رایگان و کیف‌پول**: ورود با نام کاربری، ورود تک‌کلیکی تلگرام `@v2Fin_bot`، تست رایگان ۱ روزه (۵۰۰ مگابایت) با شمارش معکوس ۵ دقیقه‌ای، شارژ کارت‌به‌کارت با OCR، و خرید مستقیم بسته‌های تومانی پویا از سایت.

---

## اجرای سریع (بدون نیاز به بیلد)

### ویندوز (Windows 10/11)
1. مطمئن شوید **Python 3.10+** نصب است (*Add Python to PATH* فعال باشد).
2. روی فایل `run_windows.bat` دابل‌کلیک کنید.

### مک‌او‌اس (macOS — Apple Silicon M1/M2/M3/M4 و Intel)
1. مطمئن شوید **Python 3.10+** نصب است (`brew install python` یا از python.org).
2. روی `run_macos.command` دابل‌کلیک کنید (یا در Terminal اجرا کنید):
```bash
chmod +x run_macos.command build_macos.sh
./run_macos.command
```

### لینوکس (Linux)
```bash
chmod +x run_linux.sh build_linux.sh
./run_linux.sh
```

> **کلید Bootstrap**: متغیر محیطی `V2FIN_BOOTSTRAP_KEY_HEX` را تنظیم کنید یا در بخش «تنظیمات» داخل برنامه وارد نمایید.

---

## ساخت فایل اجرایی مستقل (Standalone App / Binary)

- **ویندوز**: روی `build_windows.bat` دابل‌کلیک کنید ← خروجی: `dist\V2Fin-Desktop.exe`
- **مک‌او‌اس**: دستور `./build_macos.sh` را اجرا کنید ← خروجی: `dist/V2Fin-Desktop.app` (قابل انتقال به `/Applications`)
- **لینوکس**: دستور `./build_linux.sh` را اجرا کنید ← خروجی: `dist/v2fin-desktop` + ثبت میانبر در منوی برنامه‌ها

---

## اجرای تست‌های خودکار
```bash
python3 -m unittest tests/test_desktop_core.py -v
```
