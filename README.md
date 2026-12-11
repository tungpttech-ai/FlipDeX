# FlipDeX

Samsung DeX & 3-Screen Desktop Launcher for **Galaxy Z Flip 5** (Android 14–16 / One UI 6–8).

## Tính năng chính
- **Samsung DeX thực trên màn hình ngoài (HDMI / USB-C):** Tạo `VirtualDisplay` được cấp quyền tin cậy qua Shizuku (`DeskService`), tự động kích hoạt chế độ cửa sổ Freeform, tự động bật/tắt khi cắm/rút cáp.
- **Tùy chỉnh độ phân giải & DPI:** Mặc định màn hình, 1080p, 1440p, 900p, 720p và DPI 120 / 160 / 200 / 240.
- **Chuột & Bàn phím ngoài + Con trỏ hệ thống:** Tự động nhận chuột USB/Bluetooth (`/dev/input/event*`) và vẽ con trỏ chuột mượt trên màn hình ngoài.
- **Touchpad Laptop + Bàn phím Deck (`TouchpadDeckActivity`):**
  - 1 ngón: Di chuột có gia tốc, chạm = Chuột trái, chạm đúp = Double-click, chạm đúp giữ & kéo = Tap-and-drag.
  - 2 ngón: Chạm = Chuột phải, vuốt nhanh phải/trái = Trở về / Tiến lên, vuốt dọc/ngang chậm = Cuộn dọc & cuộn ngang (`AXIS_HSCROLL`), chụm/tách = Thu nhỏ / Phóng to (`Ctrl -` / `Ctrl +`).
  - 3 ngón: Chạm = App Drawer, vuốt lên = Đa nhiệm (Recents), vuốt xuống = Home/Desktop, vuốt trái/phải = `Alt+Tab` / `Alt+Shift+Tab`.
  - 4 ngón: Chạm = Back, vuốt trái/phải = `Alt+←` / `Alt+→`.
  - Bàn phím PC Deck tích hợp (`Esc`, `Tab`, `Ctrl`, `Alt`, `Shift`, `Win`, `Alt+Tab`, `Ctrl+C/V/Z`, phím mũi tên, QWERTY) + hộp gửi văn bản tiếng Việt.
- **Cover Screen Launcher (`CoverLauncherActivity`) & Chế độ 3 Màn hình:**
  - Hiển thị đầy đủ toàn bộ ứng dụng, Touchpad mini và nút điều khiển DeX ngay trên màn hình phụ (`displayId=1`).
  - Chế độ 3 màn hình (`CONCURRENT_INNER_DEFAULT`) giữ sáng song song Màn chính + Màn phụ + Màn ngoài DeX, cho phép mở bất kỳ ứng dụng nào lên đúng màn hình mong muốn.

## Yêu cầu & Cài đặt
1. Cài đặt và khởi chạy [Shizuku](https://github.com/RikkaApps/Shizuku).
2. Build & cài đặt APK:
   ```bash
   ./gradlew :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. Cấp quyền **Shizuku** và bật **Dịch vụ Trợ năng (Accessibility)** cho **FlipDeX**.
   *(Nếu cài qua ADB trên Android 15/16, chạy thêm: `adb shell appops set dev.flipdex ACCESS_RESTRICTED_SETTINGS allow`)*

## Ghi nhận
Lấy cảm hứng từ lõi hiển thị `desk` trên Z Flip 5 của dự án mã nguồn mở [OpenCover](https://github.com/Shmubbier/OpenCover).
