# FlipDeX • Kế hoạch sản phẩm v1

Phạm vi triển khai đợt này là beta nội bộ và quản trị lỗi trên máy quản trị. A–D là các gói độc lập được giao ngay sau duyệt. E–H là các đợt nối tiếp với điều kiện vào bên dưới. Đích đầu tiên là Flip5, không suy rộng kết quả sang model khác. Tận dụng Android Kotlin, receiver Python và SQLite hiện có. Không triển khai hạ tầng thật, ký bằng khóa thật, công bố ứng dụng hay thu tiền trong quá trình phát triển.

## Quy trình
- Codex lập kế hoạch, đánh giá độc lập, ký duyệt từng mã cùng Antigravity, điều phối, kiểm tra diff và chạy lại test. Antigravity review kế hoạch trước, sau đó mới giao phiên triển khai riêng. Nếu bị chặn, ghi lý do, sửa và duyệt lại trước khi viết mã. Thay đổi hợp đồng phải duyệt lại.
- Mỗi agent nhận bản sao riêng của nguồn gồm báo cáo đang phát triển. Chỉ tích hợp tệp thuộc phạm vi khi bản gốc không đổi. Không commit, không ghi khóa, không gửi báo cáo thật, không thực thi ADB. Mọi lỗi phải có cách tái hiện, kiểm thử hồi quy và cách quay lui. Không coi test JVM là bằng chứng trên máy.
- Mỗi gói trả danh sách tệp, hành vi, lệnh test, kết quả, rủi ro. Codex trả lại lỗi cho agent sửa. Trạng thái riêng cho duyệt kế hoạch, review mã và phát hành. Không phát hành nếu còn lỗi mất cấu hình, lộ dữ liệu hay kẹt phiên.

## A • Khôi phục phiên Android
Chủ sở hữu A sửa desk/DeskController.kt, thêm desk/*Recovery*.kt và unit test tương ứng. Đọc cả start/stop, disconnect, reconnect, reset. Thay applyDesktopSession chạy nhiều Thread bằng hàng đợi tuần tự ngoài main, đảm bảo stop không bị mất khi helper chết. Trước khi đổi từng khóa FORCE_KEYS hoặc density màn hình chính, đọc giá trị gốc (phân biệt null, 0, 1, DPI override và mặc định), lưu journal bền vững trong noBackupFilesDir bằng ghi nguyên tử, chỉ ghi khi đã lưu thành công. Giới hạn lệnh theo danh sách khóa và số hợp lệ. Nếu đọc lỗi thì bỏ qua thay đổi. Không log lệnh hoặc kết quả chứa dữ liệu.
- Stop hoặc kết nối lại sau phiên chết phải thử hoàn tác trước phiên mới. Chỉ hoàn nguyên nếu giá trị hiện tại vẫn là giá trị app đặt, giữ thay đổi ngoài app. Đọc lại xác minh, giữ mục chưa phục hồi khi lỗi, không ghi đè snapshot khi start lặp, không hoàn tác phiên đang chạy. Có API retry và trạng thái lỗi cho giao diện đợt E.
- Test fake shell và store cho thiếu khóa, giá trị tùy chỉnh, DPI mặc định/override, đổi bên ngoài, start lặp, stop lặp, mất quyền giữa phiên, process death, journal hỏng, lưu thất bại. Quay lui bằng tắt thay đổi mới sau khi dọn journal, không xóa journal đang chờ.

## B • Vận hành dữ liệu lỗi
Chỉ thêm server/maintenance.py, server/test_maintenance.py và server/MAINTENANCE.md. Dùng schema receiver hiện có, CLI local yêu cầu đường dẫn DB rõ ràng, không tạo DB nguồn nếu sai. Dọn theo received UTC quá 30 ngày và giữ tối đa 10.000 mới nhất cả khi ngừng nhận, transaction ngắn, dry run mặc định, apply rõ ràng. Sao lưu SQLite nhất quán ra tệp mới quyền riêng tư, từ chối ghi đè, kiểm tra integrity, không in payload. Hướng dẫn lịch chạy, xóa backup hết hạn, khôi phục khi ngừng dịch vụ và quay lui. Test DB tạm cho biên ngày, cap, chạy lại, thiếu DB, backup trùng tên và phục hồi. Không đụng dữ liệu thật.

## C • Dashboard lỗi nội bộ
Chỉ thêm server/dashboard.py, server/test_dashboard.py, server/DASHBOARD.md. CLI xuất HTML tĩnh ngoại tuyến từ SQLite read-only sang tệp mới riêng tư. Không API đọc, server HTTP, CDN, JS hay tracking. Bảng tổng hợp tiếng Việt có giờ UTC, số báo cáo 24h/7d/30d, phân bố theo versionCode, SDK, loại lỗi, top điểm phát sinh từ frame đầu trong 30 ngày, thứ tự ổn định, xử lý không có frame. Không hiển thị payload, UUID, thông tin nhập, dữ liệu tùy ý. Escape HTML, kiểm tra schema, đếm bản ghi hỏng, giới hạn kích thước. Ghi rõ báo cáo có thể giả/trùng, không suy ra số người dùng hay crash-free. Test biên thời gian, HTML nguy hiểm, DB thiếu, dữ liệu hỏng, tệp đã tồn tại, DB không đổi. Xóa file để thu hồi bản cục bộ.

## D • Kiểm tra phát hành
Chỉ thêm .github/workflows/verify.yml và docs/production/RELEASE.md. CI PR/push quyền contents read, không secrets, action pin SHA đã kiểm chứng hoặc dùng runner chuẩn và checkout đã pin, JDK21, SDK35, Python 3.11+, unit tests Android, assembleDebug và assembleRelease không ký, unittest discover server, không publish. Kiểm tra wrapper và nguồn dependency. Checklist phát hành có backup khóa, tăng versionCode, kiểm tra chứng thư, cập nhật từ bản cũ, staged rollout 5/20/50/100 và dừng khi hồi quy, forward fix với versionCode cao hơn. Ma trận thiết bị, cold boot, khóa/mở, mất Shizuku, HDMI rút/cắm, DPI, gập, đổi cấu hình, opt-out báo cáo. Tách kết quả đã chạy và chưa chạy. Quay lui bằng revert workflow.

## E • Onboarding và an toàn (sau A và test tích hợp)
1. Dùng trạng thái hiện có của MainActivity để phân biệt thiếu Shizuku, chưa cấp quyền, overlay hoặc trợ năng, thiếu HDMI. Tạo hướng dẫn và nút thử lại, khôi phục từ A. Không yêu cầu quyền thừa. Sửa README đồng bộ. Test Compose từng trạng thái và quay lại từ Settings.
2. Review manifest exported, phạm vi AIDL, lọc log, khóa máy, dừng khẩn cấp, hủy watcher ba màn hình. Kiểm tra riêng khi CH Play yêu cầu xác thực. Không tự thao tác hộp thoại nhạy cảm. Kiểm thử mất quyền trên Flip5 thật trước beta. Tắt tính năng không an toàn.
3. Kiểm tra opt-in mặc định tắt, đổi endpoint, thu hồi khi offline, giới hạn queue, HTTPS và nội dung gửi. Công bố thời hạn lưu kể cả backup. Chỉ mở beta khi 100 chu kỳ HDMI, 8 giờ chạy và khôi phục sau crash đạt trên từng cấu hình công bố.

## F • Quản trị nhiều người (sau B/C/D và xác định môi trường)
1. Tách mạng quản trị khỏi public POST. OIDC + MFA, phiên ngắn, RBAC server mặc định từ chối. Owner quản lý vai trò, Developer xem lỗi tổng hợp, Support chỉ ticket được giao, Finance chỉ giao dịch. Audit append-only cho thay đổi và xuất dữ liệu. Test chéo vai trò, tenant nếu có, hết phiên, CSRF và khôi phục backup trên staging.
2. Migration có version cho users, installations, memberships, tickets, audit_events, releases. ID cài đặt ngẫu nhiên có thể thu hồi, không liên kết báo cáo ẩn danh. Chỉ chuyển PostgreSQL sau benchmark nhu cầu ghi đồng thời, đối soát số dòng và thử rollback. Giới hạn tốc độ và phân trang phía server.
3. Ticket tạo theo đồng ý, xem trước chẩn đoán, xóa tài khoản, xuất dữ liệu, thời hạn xóa. Diễn tập sự cố, cảnh báo 5xx, ổ đĩa, backup, RPO 24h và RTO 4h là mục tiêu thử nghiệm.

## G • Phân phối beta (sau E/F)
Trang tải và changelog, kênh internal/beta/stable, kiểm tra chứng thư và chữ ký metadata, phân nhóm ổn định theo bản cài. Config có phiên bản, hạn dùng, allowlist tính năng, fallback an toàn offline, không lệnh shell. Test chữ ký sai, downgrade, mất mạng và tắt riêng model. Xác minh chính sách Play, giấy phép, nhãn hiệu và quyền riêng tư trước công bố. Beta 50–100 người tự nguyện. Đo thành công phiên với mẫu số có đồng ý riêng, mục tiêu ≥98%, không suy từ báo cáo lỗi.

## H • Tài khoản và thương mại (sau beta và chốt kênh bán)
Giữ guest offline. Đăng nhập OIDC, liên kết/gỡ thiết bị, entitlement ký số, cache và grace offline. Xác minh giao dịch phía server, webhook idempotent, hoàn tiền, khôi phục mua hàng, nhật ký đối soát. Test sandbox giao dịch trùng, đến sai thứ tự, mất mạng, đổi máy và khóa bị thu hồi. Chỉ bật sau khi chốt giá, điều khoản, chính sách thanh toán và kiểm tra khóa. Khi lỗi dừng mua mới, giữ quyền đã xác minh.

## Bổ sung v1.1 sau review
A dùng parser khớp toàn bộ output do execShell gộp stdout/stderr. Chỉ nhận null/0/1 hoặc đúng dòng Physical density và Override density tùy chọn. Kết quả lạ hoặc thiếu là lỗi, luôn xác minh bằng đọc lại. Khi stop/detach chủ động, xếp unbind sau hoàn tác trong cùng hàng đợi, timeout 5s trên main bằng callback không chặn, giữ journal khi timeout hoặc binder chết. Dùng generation để không unbind nhầm phiên mới. Test thứ tự và parser lỗi.
B/C dùng URI rw/ro, busy_timeout, tệp mới 0600, JSON version. D pin SHA và kiểm checksum wrapper. E phụ thuộc hợp đồng retry của A. F cookie Secure HttpOnly SameSite, tự xóa ticket hết hạn. G diễn tập xoay/thu hồi khóa. H kiểm tra lệch đồng hồ và hết grace, giữ bản Free.
