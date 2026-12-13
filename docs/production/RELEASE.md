# Quy trình & Checklist Phát hành FlipDeX

Tài liệu này mô tả quy trình xác minh trước phát hành, kế hoạch phát hành theo giai đoạn (staged rollout), ma trận kiểm thử thiết bị và quy trình quay lui cho **FlipDeX** (`dev.flipdex`).

---

## 1. Xác minh tự động trong CI (`.github/workflows/verify.yml`)

Workflow `Verify` chạy trên mọi `pull_request` và `push` với cấu hình tối giản quyền:

- **Quyền hạn:** `permissions: contents: read`. Không sử dụng `secrets`, không ký APK, không publish/upload bản phát hành.
- **Môi trường:** runner chuẩn `ubuntu-24.04`, `actions/checkout` được pin theo commit SHA (`11bd71901bbe5b1630ceea73d27597364c9af683` — v4.2.2) với `persist-credentials: false`; dùng `JAVA_HOME_21_X64` (JDK 21), Android SDK 35 và `python3` (3.11+) có sẵn trên runner.
- **Kiểm tra chuỗi cung ứng:**
  - Xác minh SHA-256 của `gradle/wrapper/gradle-wrapper.jar` (`3b8a25775a69158b5ad2b1d17a80a88dc7b40a352a73eb27d06c612a7ce68e98`).
  - Xác minh `gradle/wrapper/gradle-wrapper.properties` dùng `https://services.gradle.org/distributions/` và `validateDistributionUrl=true`.
  - Xác minh `settings.gradle.kts` bật `RepositoriesMode.FAIL_ON_PROJECT_REPOS` và không khai báo nguồn dependency ngoài `google()`, `mavenCentral()`, `gradlePluginPortal()`.
  - Xác minh `server/requirements.txt` không trỏ index/URL tùy chỉnh.
- **Kiểm tra build & test:**
  - Unit tests Android: `./gradlew :app:testDebugUnitTest --no-daemon`
  - Build APK debug và release không ký: `./gradlew :app:assembleDebug :app:assembleRelease --no-daemon`
  - Unit tests máy chủ báo cáo lỗi: `python3 -m unittest discover -s server -t server -v`

---

## 2. Checklist phát hành (Pre-release & Release)

Thực hiện đầy đủ theo thứ tự trước khi ký và phân phối bản phát hành:

- [ ] **Sao lưu khóa ký (Keystore / Upload Key):**
  - Đảm bảo tệp keystore, alias và mật khẩu được sao lưu an toàn ngoại tuyến (ít nhất 2 bản độc lập có mã hóa) và đã kiểm chứng khả năng khôi phục.
  - Tuyệt đối không commit keystore, tệp `.jks`/`.p12` hoặc mật khẩu vào repository hay workflow `verify.yml`.
- [ ] **Tăng `versionCode` và cập nhật `versionName`:**
  - Cập nhật `versionCode` trong `app/build.gradle.kts` tăng đơn điệu so với bản đã phát hành gần nhất (ví dụ `2` → `3`), đồng bộ `versionName` theo semver.
- [ ] **Cấu hình `FLIPDEX_REPORT_URL` (nếu dùng báo cáo lỗi):**
  - Chỉ truyền `https://<domain>/v1/reports` không chứa secrets/query/userinfo; nếu phát hành không bật báo cáo lỗi thì để trống để ẩn công tắc hoàn toàn.
- [ ] **Ký APK/AAB cục bộ hoặc trên môi trường ký riêng biệt & kiểm tra chứng thư:**
  - Chạy `apksigner verify --print-certs --verbose <signed-apk>`.
  - Đối chiếu **SHA-256 certificate digest** khớp tuyệt đối với chứng thư của bản phát hành trước đó.
  - Xác nhận APK được ký đầy đủ (v2/v3) và không còn tệp debug/unsigned bị phát nhầm.
- [ ] **Kiểm thử cập nhật từ bản cũ (Upgrade Path):**
  - Cài bản đang lưu hành trước, thiết lập cấu hình (DPI, độ phân giải, chế độ màn hình phụ, bật/tắt báo cáo lỗi), sau đó cập nhật đè bằng bản mới (`adb install -r <signed-apk>` hoặc kênh nội bộ).
  - Xác minh không crash khi khởi động lại, giữ nguyên cài đặt người dùng, quyền Shizuku/Accessibility và không hỏng trạng thái journal khôi phục.
- [ ] **Phát hành theo giai đoạn (Staged Rollout):**
  - Triển khai theo các mốc: **5% → 20% → 50% → 100%**.
  - Tại mỗi mốc, theo dõi tối thiểu 24 giờ (hoặc đủ mẫu phiên thực tế) các chỉ số: tỷ lệ crash, lỗi gắn overlay, lỗi kết nối Shizuku, lỗi tạo `VirtualDisplay`, lỗi widget màn hình phụ và phản hồi người dùng.
  - **Dừng rollout ngay lập tức** nếu phát hiện hồi quy nghiêm trọng (crash lặp lại, không hoàn tác được DPI/cấu hình hiển thị, mất khả năng mở khóa/dùng Cover Screen, hoặc lỗi rò rỉ dữ liệu).
- [ ] **Sửa lỗi tiến (Forward Fix) với `versionCode` cao hơn:**
  - Android không cho phép hạ cấp xuống `versionCode` thấp hơn cho thiết bị đã nhận bản mới.
  - Khi dừng rollout do sự cố, thực hiện sửa lỗi (hoặc revert thay đổi gây lỗi trên nhánh phát hành), tăng `versionCode` lên giá trị cao hơn nữa, chạy lại toàn bộ kiểm tra và phát hành bản forward fix.

---

## 3. Ma trận thiết bị & Kịch bản kiểm thử thực tế

### 3.1. Ma trận thiết bị tối thiểu

| Hạng mục | Cấu hình mục tiêu | Ghi chú |
|---|---|---|
| Thiết bị chính | Samsung Galaxy Z Flip 5 (`SM-F731B`) | Android 14 / 15 / 16 (One UI 6–8, gồm One UI 8.5) |
| Màn hình ngoài | Màn hình HDMI / USB-C (1080p, 1440p, 900p, 720p) | Kiểm tra cả màn hỗ trợ nội dung bảo vệ (CH Play trên HDMI) |
| Ngoại vi | Chuột & bàn phím USB/Bluetooth + Touchpad Deck | Kiểm tra `/dev/input/event*` và con trỏ trên màn hình ngoài |
| Quyền hệ thống | Shizuku (đang chạy & bị dừng) + Accessibility + Overlay | Bao gồm trường hợp cài qua ADB cần `ACCESS_RESTRICTED_SETTINGS` |

### 3.2. Kịch bản kiểm thử bắt buộc

1. **Cold boot (Khởi động lạnh):**
   - Khởi động lại hoàn toàn thiết bị; kiểm tra FlipDeX không tự bật DeX ngoài ý muốn, không để sót DPI/freeform cũ, và khôi phục sạch nếu phiên trước tắt đột ngột.
2. **Khóa / mở màn hình:**
   - Khóa và mở khóa khi đang mở máy (màn chính) và khi gập máy (màn hình phụ: đồng hồ khóa, xác thực vân tay/Samsung, chuyển sang lưới ứng dụng và widget).
3. **Mất Shizuku:**
   - Dừng/kill dịch vụ Shizuku hoặc thu hồi quyền Shizuku khi DeX đang chạy và khi chuẩn bị dừng phiên; xác minh không treo UI, giữ journal khôi phục khi binder chết/timeout, và cho phép hoạt động lại sạch khi bật lại Shizuku.
4. **HDMI rút / cắm:**
   - Cắm và rút cáp HDMI/USB-C nhiều lần liên tiếp (khi đang mở app trên DeX, khi đang dùng CH Play trên HDMI, và khi máy đang khóa); xác minh tự động khởi tạo/dừng phiên và hoàn tác hiển thị về trạng thái gốc.
5. **DPI & độ phân giải:**
   - Thay đổi qua các mức độ phân giải (mặc định, 1080p, 1440p, 900p, 720p) và DPI (120, 160, 200, 240); xác minh `wm density` áp dụng đúng và hoàn tác sạch sau khi thoát phiên.
6. **Gập / mở máy (Fold / Unfold):**
   - Gập và mở bản lề nhiều lần trong lúc chạy DeX, chế độ 3 màn hình (`CONCURRENT_INNER_DEFAULT`), Cover Launcher, widget 4×4 và widget nổi; không mất điều khiển hay chồng chéo cửa sổ.
7. **Đổi cấu hình (Configuration Changes):**
   - Xoay màn hình, đổi ngôn ngữ, cỡ chữ hệ thống, sáng/tối, và chuyển đổi chế độ màn hình phụ trong Cài đặt khi đang hoạt động; xác minh không crash và không rò rỉ cửa sổ/lớp phủ.
8. **Opt-out báo cáo lỗi:**
   - Xác minh mặc định **Tự động gửi báo cáo lỗi** đang tắt; khi không cấu hình `FLIPDEX_REPORT_URL` thì ẩn công tắc và không ghi hàng đợi; khi bật rồi tắt thì xóa sạch hàng đợi cục bộ và ngừng mọi yêu cầu gửi.

---

## 4. Báo cáo kết quả kiểm tra (Tách biệt đã chạy và chưa chạy)

> **Quy tắc:** Luôn ghi tách bạch giữa kiểm tra tự động đã chạy và kiểm thử thủ công trên phần cứng chưa chạy. Không đánh dấu hoàn tất phát hành khi các mục bắt buộc ở bảng "Chưa chạy" vẫn còn trống.

### 4.1. Đã chạy (Tự động / CI)

| Hạng mục | Lệnh / Nguồn | Trạng thái | Ghi chú |
|---|---|---|---|
| Kiểm tra checksum wrapper & nguồn dependency | `.github/workflows/verify.yml` | Chạy tự động trên PR/push | Kiểm tra SHA-256 `gradle-wrapper.jar`, `validateDistributionUrl=true`, repo trắng |
| Unit tests Android | `./gradlew :app:testDebugUnitTest --no-daemon` | Chạy tự động trên PR/push | Không cần thiết bị thật |
| Build Debug & Release không ký | `./gradlew :app:assembleDebug :app:assembleRelease --no-daemon` | Chạy tự động trên PR/push | Không dùng secrets, không ký, không publish |
| Unit tests máy chủ báo cáo | `python3 -m unittest discover -s server -t server -v` | Chạy tự động trên PR/push | Python 3.11+ |

### 4.2. Chưa chạy (Thủ công trên thiết bị thật & trước khi phát hành)

| Hạng mục | Thiết bị / Môi trường | Trạng thái | Người kiểm / Ngày |
|---|---|---|---|
| Ký APK/AAB & kiểm tra chứng thư (`apksigner verify`) | Máy ký ngoại tuyến | Chưa chạy | — |
| Cập nhật đè từ bản phát hành trước | Galaxy Z Flip 5 (`SM-F731B`) | Chưa chạy | — |
| Cold boot | Galaxy Z Flip 5 (`SM-F731B`) | Chưa chạy | — |
| Khóa / mở màn hình chính & màn hình phụ | Galaxy Z Flip 5 (`SM-F731B`) | Chưa chạy | — |
| Mất Shizuku giữa phiên & khôi phục | Galaxy Z Flip 5 (`SM-F731B`) | Chưa chạy | — |
| HDMI rút / cắm lặp lại & CH Play trên HDMI | Galaxy Z Flip 5 + màn HDMI | Chưa chạy | — |
| Đổi độ phân giải / DPI & xác minh hoàn tác | Galaxy Z Flip 5 + màn HDMI | Chưa chạy | — |
| Gập / mở bản lề & chế độ 3 màn hình | Galaxy Z Flip 5 + màn HDMI | Chưa chạy | — |
| Đổi cấu hình (xoay, theme, ngôn ngữ, cỡ chữ) | Galaxy Z Flip 5 (`SM-F731B`) | Chưa chạy | — |
| Opt-out báo cáo lỗi (mặc định tắt & xóa hàng đợi) | Galaxy Z Flip 5 (`SM-F731B`) | Chưa chạy | — |

---

## 5. Quy trình quay lui (Rollback)

### 5.1. Quay lui workflow CI

Nếu `.github/workflows/verify.yml` gây chặn sai hoặc cần hoàn tác thay đổi CI:

1. Revert commit tương ứng bằng `git revert <commit_sha>` (không force-push trên nhánh chính).
2. Mở PR và hợp nhất commit revert để khôi phục trạng thái trước đó mà không làm thay đổi mã nguồn ứng dụng hay máy chủ.

### 5.2. Quay lui bản phát hành ứng dụng

1. **Dừng staged rollout ngay lập tức** trên kênh phân phối (5% / 20% / 50%).
2. Ghi nhận phiên bản bị lỗi, nhóm thiết bị/One UI bị ảnh hưởng và log/báo cáo liên quan.
3. Tạo bản **forward fix** từ commit đã revert hoặc bản vá đã kiểm chứng với **`versionCode` cao hơn** bản bị lỗi.
4. Chạy lại đầy đủ checklist Mục 2 và các kịch bản liên quan ở Mục 3, sau đó bắt đầu lại staged rollout từ 5%.
