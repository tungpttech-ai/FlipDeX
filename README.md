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

## Báo cáo lỗi tự động và chẩn đoán (0.3.0)

Xem chi tiết triển khai và vận hành tại [server/README.md](server/README.md).

- **Khác biệt giữa 0.2.2 (mặc định cũ) và 0.3.0 (nội bộ hiện tại):**
  - Ở **0.2.2**, bản cài mới có cấu hình `FLIPDEX_REPORT_URL` mặc định bật sẵn và bắt đầu thu thập/gửi báo cáo ngay mà chưa qua hộp thoại xác nhận.
  - Từ **0.3.0** (`versionCode = 5`), ngay cả khi bản build có cấu hình `FLIPDEX_REPORT_URL` (cài mới hoặc nâng cấp từ 0.2.2 đang bật), ứng dụng **không thu thập chẩn đoán mới, không lưu báo cáo và không gửi dữ liệu nào trước khi người dùng xác nhận** trong hộp thoại **Thông báo gửi báo cáo chẩn đoán** (**Tiếp tục bật** hoặc **Tắt báo cáo**).
- **Dữ liệu thực tế gửi đi (chỉ sau khi đã bật và xác nhận):** UUID ngẫu nhiên mới cho từng báo cáo, mốc thời gian Unix, `versionCode`, Android SDK, loại lỗi (`CRASH`, `OVERLAY`, `SHIZUKU_BIND`, `VIRTUAL_DISPLAY`, `COVER_WIDGET`, `DISPLAY_CHECK`, `MANUAL`, `DESKTOP_HOME`, `HELPER_LOST`), lớp ngoại lệ và tối đa 16 vị trí trong mã `dev.flipdex.*`; kèm ảnh chụp chẩn đoán gồm mẫu máy, cấu hình FlipDeX, trạng thái quyền/định tuyến, tối đa 12 màn hình và tối đa 32 sự kiện màn hình trong 10 phút gần nhất (kể cả khi tự động lấy mẫu khoảng 5 giây sau khi bật DeX hoặc cắm/rút màn hình mà không bị văng, và khi nhấn **Gửi chẩn đoán màn hình**). Không gửi nội dung màn hình, ảnh chụp màn hình, phím gõ, ứng dụng ghim, nội dung ngoại lệ, Logcat tùy ý hay mã định danh thiết bị cố định.
- **Tắt / từ chối (Opt-out):** Chọn **Tắt báo cáo** trong hộp thoại thông báo hoặc tắt **Cài đặt → Tùy chọn → Tự động gửi báo cáo lỗi** bất cứ lúc nào để xóa ngay bộ đệm chẩn đoán trong bộ nhớ, hủy tác vụ gửi và xóa toàn bộ báo cáo chưa gửi trên máy. Nếu build không có `FLIPDEX_REPORT_URL`, ứng dụng ẩn công tắc và không thu thập. Đổi URL máy chủ sẽ xóa hàng đợi và yêu cầu bật/xác nhận lại.
- **Thời hạn lưu trữ (Retention):**
  - **Trên thiết bị:** lưu ngoại tuyến tối đa **20** báo cáo trong thư mục không sao lưu (`noBackupFilesDir/reports`), tự xóa khỏi máy ngay sau khi gửi thành công (hoặc ngay lập tức khi tắt).
  - **Trên máy chủ:** SQLite tự dọn các bản ghi quá **30 ngày** và chỉ giữ tối đa **10.000** bản ghi gần nhất (không lưu địa chỉ IP trong SQLite). Các báo cáo đã gửi trước khi tắt vẫn tuân theo thời hạn lưu của máy chủ.

## Yêu cầu & Cài đặt

> **Lưu ý phát hành nội bộ (0.3.0):** Hiện **chưa có APK đã ký phát hành công khai** và **chưa có thanh toán thật (live billing)**. Bản thử nghiệm nội bộ được biên dịch trực tiếp từ mã nguồn.

1. Cài đặt và khởi chạy [Shizuku](https://github.com/RikkaApps/Shizuku) trên thiết bị.
2. Biên dịch cục bộ từ mã nguồn bằng `./gradlew :app:assembleDebug` và cài đặt APK thử nghiệm lên thiết bị.
3. Mở **FlipDeX** và làm theo hướng dẫn từng bước trong thẻ **Trạng thái hệ thống**:
   - **Bước 1 — Shizuku:** Khởi chạy Shizuku và chạm **Cấp quyền Shizuku** cho FlipDeX.
   - **Bước 2 — Quyền hiển thị:** Chỉ cần bật **một trong hai**: **Hiển thị trên ứng dụng khác** *(khuyên dùng)* **hoặc** **Trợ năng FlipDeX**. Không cần bật cả hai.
   - **Bước 3 — Màn hình ngoài:** Cắm cáp **HDMI / USB-C** tới màn hình ngoài và chạm **Quét lại** nếu chưa tự nhận.
4. Nếu phiên trước bị gián đoạn và còn thiết lập hệ thống chưa hoàn tác, thẻ **Trạng thái hệ thống** sẽ hiển thị trạng thái lỗi và nút **Thử khôi phục lại** khi DeX đang tắt.

## Tài liệu phát triển & vận hành nội bộ

Hệ thống nội bộ hiện tại (`0.3.0`) tách biệt rõ điểm nhận báo cáo công khai với các dịch vụ chỉ chạy cục bộ trên `127.0.0.1`:

- **Điểm nhận báo cáo lỗi công khai (không đổi):** `POST /v1/reports` (lắng nghe nội bộ `127.0.0.1:18787`, không có API đọc công khai) — xem [server/README.md](server/README.md).
- **Bảng điều khiển vận hành chỉ đọc (read-only):** lắng nghe cục bộ tại `127.0.0.1:18788` (`flipdex-admin.service`), không thực hiện ghi qua web — xem [server/ADMIN.md](server/ADMIN.md) và [deploy/README.md](deploy/README.md).
- **Thao tác ghi qua CLI bởi vận hành viên hệ điều hành tin cậy:** mọi thay đổi dữ liệu quản lý, nhập yêu cầu hỗ trợ, bảo trì/dọn CSDL, mô phỏng thanh toán và ký manifest đều chạy cục bộ qua CLI trên máy chủ bởi người vận hành hệ điều hành đáng tin cậy — xem [server/MANAGEMENT.md](server/MANAGEMENT.md) và [server/SUPPORT.md](server/SUPPORT.md).
- **Trang thông tin tĩnh nội bộ:** `website/` được phục vụ cục bộ tại `127.0.0.1:18789` (`flipdex-site.service`), không chứa APK, không nạp bí mật hay CSDL — xem [deploy/README.md](deploy/README.md).
- **Thanh toán sandbox & phát hành nội bộ:** chưa có thanh toán thật (live billing) và chưa có APK đã ký công khai — xem [server/BILLING.md](server/BILLING.md) và [server/RELEASES.md](server/RELEASES.md).
- **Bảo mật cấu hình:** không lưu mật khẩu, khóa ký hay tệp `.env` thật trong kho mã nguồn; bí mật cục bộ đặt ngoài Git với quyền `0600` (ví dụ `~/.local/share/flipdex-admin/admin.env`).
- **Tài liệu lịch sử (Historical):** các tài liệu lập kế hoạch trước đây chỉ mang tính tham khảo lịch sử và đã được thay thế bởi trạng thái triển khai `0.3.0` cùng bộ tài liệu vận hành liên kết ở trên.

## Ghi nhận
Lấy cảm hứng từ lõi hiển thị `desk` trên Z Flip 5 của dự án mã nguồn mở [OpenCover](https://github.com/Shmubbier/OpenCover).
