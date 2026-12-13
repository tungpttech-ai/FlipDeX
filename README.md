# FlipDeX

Samsung DeX & 3-Screen Desktop Launcher for **Galaxy Z Flip 5** (Android 14–16 / One UI 6–8).

## Tính năng chính
- **Samsung DeX thực trên màn hình ngoài (HDMI / USB-C):** Tạo `VirtualDisplay` được cấp quyền tin cậy qua Shizuku (`DeskService`), tự động kích hoạt chế độ cửa sổ Freeform, tự động bật/tắt khi cắm/rút cáp.
- **Tùy chỉnh độ phân giải & DPI:** Mặc định màn hình, 1080p, 1440p, 900p, 720p và DPI 120 / 160 / 200 / 240.
- **Chuột & Bàn phím ngoài + Con trỏ hệ thống:** Tự động nhận chuột USB/Bluetooth (`/dev/input/event*`) và vẽ con trỏ chuột mượt trên màn hình ngoài.
- **Touchpad Laptop + Bàn phím Deck (`TouchpadDeckActivity`):**
  - Rê một ngón để di chuyển con trỏ. Chạm rồi nhấc tay để nhấp chuột trái, chạm hai lần để nhấp đúp. Để kéo thả, chạm nút bốn mũi tên ở góc trên trái của bàn rê, rê một ngón rồi nhấc tay để thả.
  - 2 ngón: Chạm = Chuột phải, vuốt nhanh phải/trái = Trở về / Tiến lên, vuốt dọc/ngang chậm = Cuộn dọc & cuộn ngang (`AXIS_HSCROLL`), chụm/tách = Thu nhỏ / Phóng to (`Ctrl -` / `Ctrl +`).
  - 3 ngón: Chạm = App Drawer, vuốt lên = Đa nhiệm (Recents), vuốt xuống = Home/Desktop, vuốt trái/phải = `Alt+Tab` / `Alt+Shift+Tab`.
  - 4 ngón: Chạm = Back, vuốt trái/phải = `Alt+←` / `Alt+→`.
  - Bàn phím PC Deck tích hợp (`Esc`, `Tab`, `Ctrl`, `Alt`, `Shift`, `Win`, `Alt+Tab`, `Ctrl+C/V/Z`, phím mũi tên, QWERTY) + hộp gửi văn bản tiếng Việt.
- **Cover Screen Launcher (`CoverLauncherActivity`) & Chế độ 3 Màn hình:**
  - Hiển thị đầy đủ toàn bộ ứng dụng, Touchpad mini và nút điều khiển DeX ngay trên màn hình phụ (`displayId=1`).
  - Chế độ 3 màn hình (`CONCURRENT_INNER_DEFAULT`) giữ sáng song song Màn chính + Màn phụ + Màn ngoài DeX, cho phép mở bất kỳ ứng dụng nào lên đúng màn hình mong muốn.

## CH Play trên HDMI

Khi FlipDeX nhận diện hộp xác nhận giao dịch của CH Play, chọn **Dùng HDMI** để chuyển cửa sổ hiện tại sang màn hình ngoài. Khi đóng hộp xác nhận, FlipDeX tự đưa cửa sổ về DeX. Bạn cũng có thể bấm **‹ Về DeX** ở mép trên màn hình.

Để chuyển thủ công, chọn cửa sổ CH Play trong DeX rồi vào **FlipDeX → Tổng quan → CH Play trực tiếp trên HDMI**. Dùng **‹ Về DeX** để kết thúc chế độ này.

Điện thoại cần được mở khóa và Android phải nhận diện màn hình ngoài là màn hình hỗ trợ nội dung bảo vệ. Nếu HDMI không khả dụng, chọn **Điện thoại** hoặc **Quay lại**. Google Play vẫn có thể yêu cầu xác thực trên điện thoại.

## Đồng hồ và ứng dụng trên màn hình phụ

Trong **Cài đặt → Màn hình → Màn hình phụ**, chọn **Đồng hồ và ứng dụng FlipDeX**. Khi máy gập và màn hình phụ bật ở trang chủ, FlipDeX hiện đồng hồ lúc khóa. Dùng vân tay hoặc chạm **Mở khóa** để xác thực qua Samsung. Khi mở khóa, màn hình phụ chỉ hiện lưới ứng dụng toàn màn hình. Khi DeX chạy, các điều khiển DeX, Touchpad, tìm kiếm và chọn màn hình đích xuất hiện phía trên lưới. Chọn **Widget nổi FlipDeX** để chuyển về thanh nhỏ, hoặc tắt chế độ đang chọn để dùng trang chủ Samsung.

## Mẫu màn hình ngoài trên One UI 8.5

Trên Galaxy Z Flip5 SM-F731B, Android nhận dịch vụ hình nền động thử nghiệm nhưng **Màn hình ngoài → Thêm mới → Chọn thiết kế** không liệt kê dịch vụ đó. Chưa tìm thấy cách đăng ký một mẫu mở ứng dụng trực tiếp trong danh mục này qua API công khai.

- [Samsung Flex Window](https://developer.samsung.com/galaxy-z/flex_window.html) hướng dẫn đăng ký widget. FlipDeX dùng cách này cho trang ứng dụng 4×4.
- [Samsung ClockFace](https://developer.samsung.com/watch-face-studio/plugin/user-guide.html) cho tạo mặt riêng. Mẫu được chọn trong **Good Lock → ClockFace → Cover Screen → Studio**. [Bảng tính năng của Samsung](https://developer.samsung.com/watch-face-studio/plugin/goodlock/faq.html) ghi rằng dự án plugin không hỗ trợ thao tác **Open app**.

## Lối tắt trên mặt đồng hồ Cover

Trên Galaxy Z Flip5 chạy One UI 8.5, vào **Cài đặt Samsung → Màn hình ngoài**, chạm bản xem trước của mặt đồng hồ rồi chọn **FlipDeX → FlipDeX · Ứng dụng (1×1)**. Nếu mặt đồng hồ đã đầy, chọn một ô có thể gỡ để dành chỗ rồi nhấn **Hoàn tất**. Nút mở lưới ứng dụng trên màn hình phụ sau khi xác thực. Trang ứng dụng 4×4 vẫn là một tiện ích riêng.

## Tiện ích do Samsung quản lý

Đã xác nhận trên Galaxy Z Flip5 SM-F731B chạy One UI 8.5 rằng FlipDeX xuất hiện trong danh sách và thêm được dưới dạng trang 4×4. Tiện ích nằm trong dãy trang của Samsung, có thể đổi vị trí hoặc gỡ độc lập. Trang này chỉ chứa các biểu tượng và tên ứng dụng. Vuốt dọc để xem thêm, chạm biểu tượng để mở ứng dụng trên màn hình phụ. Nền widget trong suốt, One UI quyết định độ mờ của hình nền. Trang đồng hồ khóa của Samsung vẫn được giữ nguyên.

1. Kiểm tra **Cài đặt Samsung → Màn hình ngoài → Tiện ích**. Nếu thấy FlipDeX, thêm và sắp xếp trang này như các tiện ích khác.
2. Trong FlipDeX, chọn **Cài đặt → Màn hình → Màn hình phụ → Dùng trang chủ Samsung** để giữ giao diện One UI khi gập máy. Vuốt đến trang FlipDeX để mở ứng dụng.
3. Nếu One UI không liệt kê tiện ích, giữ chế độ đồng hồ hoặc thanh nổi. Việc APK khai báo provider chưa đảm bảo Samsung cho phép chọn nó.

Tham khảo [hướng dẫn Samsung cho Flip5](https://www.samsung.com/vn/support/mobile-devices/kham-pha-tien-ich-moi-tren-man-hinh-ngoai-cua-samsung-galaxy-flip5/), [FlipLauncher](https://github.com/rungruch/fliplauncher/tree/HEAD/app) và [Budgety](https://github.com/Mikroten/budgety-app/blob/HEAD/README.sk.md).

## Widget nổi trên màn hình phụ

Bật Shizuku, cấp quyền cho FlipDeX và cho phép hiển thị trên ứng dụng khác. Trong FlipDeX, vào **Cài đặt → Màn hình → Màn hình phụ → Widget nổi FlipDeX**. One UI giới hạn danh sách widget gốc trên Flip 5 nên FlipDeX vẽ thanh này trực tiếp trên trang chủ màn hình phụ.

- Mở khóa rồi về trang chủ màn hình phụ. Chạm **DeX**, **Touchpad** hoặc **Ứng dụng** để mở mục tương ứng. Thanh tự ẩn khi mở ứng dụng khác.
- Chạm biểu tượng màn hình để thu gọn hoặc mở rộng. Kéo biểu tượng lên xuống để di chuyển thanh.
- Có thể dùng thanh khi chưa cắm HDMI. Touchpad cần phiên DeX đang chạy để điều khiển con trỏ. Bật **Tự mở launcher toàn màn hình** nếu muốn tự mở danh sách ứng dụng khi về trang chủ.

## Báo cáo lỗi tự động

Xem [hướng dẫn triển khai máy chủ và cấu hình APK](server/README.md). Từ 0.2.2, bản cài mới có máy chủ đã cấu hình mặc định gửi lỗi, cấu hình FlipDeX và thông tin kết nối màn hình. Tắt ở **Cài đặt → Tùy chọn → Tự động gửi báo cáo lỗi** để xóa hàng đợi và ngừng gửi. Khi nâng cấp, ứng dụng giữ trạng thái cũ.

## Yêu cầu & Cài đặt
1. Cài đặt và khởi chạy [Shizuku](https://github.com/RikkaApps/Shizuku) trên thiết bị.
2. Cài đặt APK **FlipDeX** (hoặc build cục bộ bằng `./gradlew :app:assembleDebug`).
3. Mở **FlipDeX** và làm theo hướng dẫn từng bước trong thẻ **Trạng thái hệ thống**:
   - **Bước 1 — Shizuku:** Khởi chạy Shizuku và chạm **Cấp quyền Shizuku** cho FlipDeX.
   - **Bước 2 — Quyền hiển thị:** Chỉ cần bật **một trong hai**: **Hiển thị trên ứng dụng khác** *(khuyên dùng)* **hoặc** **Trợ năng FlipDeX**. Không cần bật cả hai.
   - **Bước 3 — Màn hình ngoài:** Cắm cáp **HDMI / USB-C** tới màn hình ngoài và chạm **Quét lại** nếu chưa tự nhận.
4. Nếu phiên trước bị gián đoạn và còn thiết lập hệ thống chưa hoàn tác, thẻ **Trạng thái hệ thống** sẽ hiển thị trạng thái lỗi và nút **Thử khôi phục lại** khi DeX đang tắt.

## Ghi nhận
Lấy cảm hứng từ lõi hiển thị `desk` trên Z Flip 5 của dự án mã nguồn mở [OpenCover](https://github.com/Shmubbier/OpenCover).
