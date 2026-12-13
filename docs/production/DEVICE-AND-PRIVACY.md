# Đánh giá Sẵn sàng Thiết bị & Quyền riêng tư (E2/E3)

- **Phạm vi**: Rà soát tĩnh mã nguồn sẵn sàng phát hành (không dò lỗ hổng, không sửa mã, không chạy trên thiết bị).
- **Trạng thái bằng chứng**: Mục 1–4 là hành vi **đã quan sát trong mã nguồn**; Mục 5 là các kịch bản **chưa kiểm chứng trên thiết bị thật** (Galaxy Z Flip5).
- **Nguồn đối chiếu**: `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/accessibility.xml`, `app/build.gradle.kts`, `app/src/main/java/dev/flipdex/reports/Reports.kt`, `app/src/main/java/dev/flipdex/reports/ReportQueue.kt`, `app/src/main/java/dev/flipdex/reports/Diagnostics.kt`, `app/src/main/java/dev/flipdex/desk/DeskController.kt`, `app/src/main/java/dev/flipdex/desk/DeskOverlayService.kt`, `app/src/main/java/dev/flipdex/desk/DeskAccessibilityService.kt`, `app/src/main/java/dev/flipdex/desk/PlayHdmiSession.kt`, `app/src/main/java/dev/flipdex/desk/DeskPrefs.kt`, `app/src/main/java/dev/flipdex/ui/MainActivity.kt`, `server/receiver.py`, `server/MAINTENANCE.md` (nhánh vận hành máy chủ ghép riêng).

## 1. Quyền hệ thống: Mục đích thực tế & Giới hạn

| Quyền / Thành phần | Mục đích quan sát trong mã | Giới hạn & Ràng buộc |
| --- | --- | --- |
| `SYSTEM_ALERT_WINDOW` | Vẽ `SurfaceView` DeX, con trỏ chuột, thanh tác vụ và widget màn phụ (`TYPE_APPLICATION_OVERLAY`, `DeskController.kt`, `DeskOverlayService.kt`). | Người dùng cấp thủ công; thiếu quyền thì `DeskOverlayService` tự `stopSelf()`. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Duy trì `DeskOverlayService` (loại `specialUse`) cho phiên màn ngoài và widget màn phụ. | Tự dừng khi không chạy DeX và `!keepService` (`DeskOverlayService.kt`). |
| `POST_NOTIFICATIONS` | Hiển thị thông báo thường trực kênh `desktop` (`IMPORTANCE_LOW`) cho foreground service. | Android 14+ cần cấp runtime; chưa thấy lời nhắc xin quyền trong `MainActivity.kt`. |
| `RECEIVE_BOOT_COMPLETED` | `DeskBootReceiver` khởi chạy lại `DeskOverlayService` sau `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`. | Chỉ chạy nếu `keepService && canDrawOverlays`; không tự bật DeX nếu Shizuku chưa chạy. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | `ReportWorker` (WorkManager, `NetworkType.CONNECTED`) gửi `POST` JSON tới `BuildConfig.REPORT_URL`. | Ép `https://<host>/v1/reports` lúc build (`app/build.gradle.kts`), tắt redirect, timeout 10 giây. |
| `QUERY_ALL_PACKAGES` & `<queries>` | Liệt kê ứng dụng cho App Drawer, Cover Launcher, MultiScreenApps và kiểm tra Shizuku. | Chỉ dùng cục bộ để mở/ghim app; danh sách app không đưa vào payload báo cáo. |
| `BIND_ACCESSIBILITY_SERVICE` (`DeskAccessibilityService`) | Lọc phím cứng/phím tắt, đổi con trỏ khi hover `EditText`/`AutoCompleteTextView` trên màn ảo, bắt nút `Recents`/`Gần đây` của launcher Samsung, cung cấp `TYPE_ACCESSIBILITY_OVERLAY`. | `canRetrieveWindowContent="false"`, chỉ nhận `typeViewClicked`, `typeViewHoverEnter`, `typeViewHoverExit` (`res/xml/accessibility.xml`). |
| Shizuku (`ShizukuProvider`, `INTERACT_ACROSS_USERS_FULL`, `DeskService`) | Tạo `VirtualDisplay`, tiêm chuột/bàn phím, quản lý task, giữ chế độ 3 màn hình (`cmd device_state state 4`), chuyển cửa sổ CH Play sang HDMI (`am display move-stack`). | Chạy quyền `com.android.shell`, `daemon(false)`; phụ thuộc người dùng bật Shizuku và cấp quyền. |

## 2. Luồng dữ liệu báo cáo & chẩn đoán

1. **Điều kiện kích hoạt (`Reports.kt`, `ReportQueue.kt`)**: Chỉ hoạt động khi `BuildConfig.REPORT_URL` khác rỗng và người dùng đã bật thủ công.
2. **Dữ liệu thu thập (`ReportQueue.kt`, `Diagnostics.kt`, `DeskController.kt`)**:
   - Nhóm sự kiện: `CRASH` (uncaught exception lưu trước khi thoát, lên lịch gửi lần mở sau), `OVERLAY`, `SHIZUKU_BIND`, `VIRTUAL_DISPLAY`, `COVER_WIDGET`, `DISPLAY_CHECK` (tự lấy mẫu sau 5 giây từ `Diagnostics.checkSoon()`), `MANUAL`, `DESKTOP_HOME`, `HELPER_LOST`.
   - Payload gồm: `id` (UUID v4 ngẫu nhiên), `kind`, `time` (epoch ms), `version`, `sdk`, `exception` (chỉ tên lớp khớp regex, không thông điệp), `frames` (≤16 dòng thuộc `dev.flipdex.*`), và `diagnostics` gồm `model` (≤64 ký tự lọc regex), `settings` (công tắc/preset FlipDeX), `route` (ID màn hình & cờ dịch vụ), `displays` (≤12 màn hình, chỉ thông số kỹ thuật), `events` (≤32 bước trong 10 phút gần nhất).
   - **Không thu thập**: nội dung màn hình, phím gõ, thông điệp ngoại lệ, Logcat, tên màn hình, danh sách app ghim hay mã định danh thiết bị.
3. **Hàng đợi cục bộ (`ReportQueue.kt`)**: Ghi tạm `writing.tmp` rồi đổi tên thành `<uuid>.json` trong `noBackupFilesDir/reports/`, giữ tối đa **20 tệp** (xóa tệp cũ nhất).
4. **Truyền tải (`Reports.kt`)**: `ReportWorker` gửi `POST application/json` qua `HttpsURLConnection` tới `https://<report-host>/v1/reports` (`instanceFollowRedirects = false`). Retry khi lỗi mạng hoặc HTTP 408/429/5xx; xóa tệp cục bộ khi nhận 2xx hoặc 4xx khác.
5. **Máy chủ tiếp nhận (`server/receiver.py`)**: API chỉ ghi (`POST /v1/reports`), giới hạn body ≤16 KiB, xác thực schema chặt, giới hạn tần suất **60 yêu cầu/phút/IP** trong RAM (`HTTP_CF_CONNECTING_IP` hoặc `REMOTE_ADDR`, tối đa 4096 khóa), lưu SQLite (`id`, `received`, `payload`), trả `204 No Content`. SQLite không lưu IP, nhưng reverse proxy/tunnel phía trước vẫn xử lý địa chỉ IP kết nối.

## 3. Đồng ý, Lưu trữ & Chính sách sao lưu

- **Đồng ý (Opt-in)**: Mặc định **TẮT**. Bật công tắc trong `MainActivity.kt` (`ReportingToggle`) sẽ ghi URL máy chủ vào `noBackupFilesDir/reports/endpoint-v2`. Nếu `BuildConfig.REPORT_URL` rỗng, công tắc bị ẩn. Nếu URL máy chủ thay đổi ở bản build mới, `ReportQueue` phát hiện sai khác `endpoint-v2`, tự tắt và xóa sạch hàng đợi.
- **Rút lại đồng ý (Opt-out)**: Tắt công tắc gọi `Reports.setEnabled(false)` → xóa `endpoint-v2` và xóa đệ quy `noBackupFilesDir/reports/`, gọi `Diagnostics.clear()`, hủy toàn bộ job WorkManager gắn tag `flipdex-reports`. `ReportWorker` kiểm tra lại `isStopped || !Reports.enabled || !file.exists()` trước khi ghi luồng gửi.
- **Thời hạn lưu trữ (Retention)**:
  - *Thiết bị*: Tối đa 20 tệp JSON chưa gửi; xóa ngay sau khi gửi xong hoặc khi tắt công tắc. `Diagnostics.events` chỉ nằm trong RAM (≤32 mục, tối đa 10 phút).
  - *Máy chủ — SQLite chính (`server/receiver.py`)*: Riêng receiver chỉ dọn khi nhận báo cáo mới — mỗi lần `store()` xóa bản ghi quá **30 ngày** và chỉ giữ **10.000 bản ghi** mới nhất.
  - *Máy chủ — Bảo trì định kỳ & bản sao lưu (`server/MAINTENANCE.md`, chưa triển khai/chưa kiểm chứng)*: Đã có CLI bảo trì độc lập và mẫu systemd timer chạy hằng ngày để sao lưu riêng tư trước khi dọn (`prune`), kèm xóa bản sao lưu cũ bằng `find -mtime +30`. Vì bản sao lưu được giữ thêm tới 30 ngày sau thời điểm chụp, tổng thời gian lưu trữ thực tế có thể vượt quá 30 ngày (tối đa khoảng 60 ngày) nếu kích hoạt quy trình này.
- **Chính sách sao lưu (Backup policy)**:
  - `noBackupFilesDir/reports/` (đồng ý + hàng đợi) và `noBackupFilesDir/session_recovery/` (journal khôi phục phiên trong `DeskController.kt`) nằm ngoài Android Auto Backup.
  - **Chưa cấu hình tường minh**: `app/src/main/AndroidManifest.xml` chưa đặt `android:allowBackup`, `android:fullBackupContent` hay `android:dataExtractionRules`. Trên Android 14–16 (`minSdk 34`), `SharedPreferences` (`flipdex_prefs` trong `DeskPrefs.kt`, chứa cài đặt DeX và `pinned_packages`) có thể bị sao lưu/chuyển máy theo mặc định hệ thống.

## 4. Khoảng trống UX & Vận hành (Gaps)

1. **Thiếu quy tắc backup tường minh**: Khôi phục `flipdex_prefs` sang thiết bị mới có thể mang theo `autoStart`, `threeScreenMode`, `coverMode` và `pinned_packages` ngoài ý muốn.
2. **Rủi ro sót tiến trình watcher 3 màn hình**: `DeskController.setThreeScreenMode()` chạy `nohup sh ... flipdex-3screen-watch` qua Shizuku; `stopInternal()` chỉ chạy `pkill` khi `prefs.threeScreenMode == true` và `helper` còn sống. Nếu app bị văng, force-stop hoặc mất Shizuku (`HELPER_LOST`), watcher có thể còn chạy nền đến khi tắt/mở lại 3 màn hình hoặc khởi động lại máy.
3. **Độ trễ khóa máy khi mở CH Play trên HDMI**: `DeskController.onLockChanged(true)` ẩn con trỏ và gọi `helper?.setLocked(true)`, còn `PlayHdmiSession` kiểm tra `!guard.isKeyguardLocked` theo vòng lặp 300 ms để thoát và trả task về DeX; hành vi thực tế khi khóa/gập Flip5 chưa được kiểm chứng.
4. **Quyền Shizuku rộng trong luồng thanh toán**: Mã nguồn (`DeskController.openPlayHdmi`, `handlePlayConfirmation`, `PlayHdmiSession`) chỉ chuyển hiển thị task (`am display move-stack`), định tuyến con trỏ người dùng hoặc gửi `KEYCODE_BACK` khi người dùng chọn, không tự bấm xác nhận thanh toán; vẫn cần xác minh thực tế không có thao tác ngoài ý muốn.
5. **Vận hành máy chủ báo cáo**:
   - Riêng `server/receiver.py` chỉ dọn bản ghi khi có báo cáo mới; CLI bảo trì độc lập và mẫu systemd timer hằng ngày (`server/MAINTENANCE.md`) đã có nhưng **chưa triển khai và chưa kiểm chứng** thực tế.
   - Quy trình sao lưu riêng tư trước khi dọn (xóa bản sao lưu bằng `find -mtime +30` trong `server/MAINTENANCE.md`) có thể kéo dài thời hạn lưu dữ liệu thực tế vượt quá 30 ngày; cần công bố tách biệt giữa hạn lưu DB chính (30 ngày) và hạn giữ bản sao lưu.
   - Endpoint công khai không xác thực client; nếu triển khai sau proxy không lọc/ghi đè `HTTP_CF_CONNECTING_IP`, header này có thể bị giả mạo để lách giới hạn tần suất.
6. **Minh bạch UX trên ứng dụng**:
   - `ReportingToggle` hiển thị mã 8 ký tự sau khi xếp hàng nhưng chưa báo trạng thái gửi thực tế, số tệp đang chờ hay chính sách lưu trữ trên máy chủ (30 ngày ở DB chính và bản sao lưu bảo trì nếu bật).
   - Chưa có luồng xin quyền `POST_NOTIFICATIONS` runtime trên Android 14+.
   - `DeskController.runShellAsync` ghi `Log.i` kèm chuỗi lệnh shell; cần rà soát mức log trên bản release.

## 5. Danh sách kiểm chứng trên Galaxy Z Flip5 thật (Chưa kiểm chứng)

- [ ] **Lock HDMI**: Bật DeX qua HDMI (và thử lúc đang mở CH Play trên HDMI), sau đó khóa màn hình và gập máy. Xác nhận con trỏ ẩn, chuột/bàn phím ngoài bị chặn (`setLocked(true)`), `PlayHdmiSession` tự thoát và trả cửa sổ `com.android.vending` về DeX, màn ngoài không nhận thao tác khi đang khóa.
- [ ] **Watcher stop**: Bật chế độ 3 màn hình, kiểm tra tiến trình `flipdex-3screen-watch` đang hoạt động. Thử lần lượt: (a) tắt 3 màn hình, (b) dừng DeX, (c) rút cáp đột ngột / force-stop FlipDeX. Xác nhận watcher đã dừng và `device_state` không bị kẹt ở state 4.
- [ ] **No automatic payment interaction**: Mở hộp xác nhận giao dịch CH Play trong phiên DeX. Xác nhận FlipDeX chỉ cho người dùng chọn chuyển HDMI / Điện thoại / Quay lại, không tự động nhấn nút thanh toán hay bỏ qua xác thực Google Play.
- [ ] **Opt-out and queue**: Bật báo cáo lỗi, ngắt mạng, bấm **Gửi chẩn đoán màn hình** để tạo tệp trong `noBackupFilesDir/reports/`. Tắt công tắc báo cáo, kiểm tra thư mục `reports/` bị xóa sạch và không còn job WorkManager tag `flipdex-reports`. Bật mạng lại và xác nhận không có request `POST /v1/reports` nào được gửi đi.
- [ ] **Restart**: Khởi động lại Flip5 ở cả hai trạng thái `keepService` bật và tắt. Xác nhận `DeskBootReceiver` không gây crash khi Shizuku chưa chạy, chỉ giữ dịch vụ khi `keepService && canDrawOverlays`, và khôi phục bình thường sau khi bật Shizuku.
- [ ] **Restore**: Gỡ cài đặt và cài lại (hoặc khôi phục từ bản sao lưu Android / chuyển thiết bị). Xác nhận `noBackupFilesDir/reports/` (kèm `endpoint-v2`) và `noBackupFilesDir/session_recovery/` không bị khôi phục (báo cáo luôn mặc định TẮT), đồng thời kiểm tra `flipdex_prefs` có bị khôi phục hay không để bổ sung `dataExtractionRules`/`allowBackup` nếu cần.
