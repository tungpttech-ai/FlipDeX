# Quản lý phát hành cục bộ FlipDeX (`server/releases.py`)

Công cụ và thư viện Python 3 (`server/releases.py`) phục vụ tạo, ký, xác minh manifest phát hành cục bộ cho FlipDeX bằng **Ed25519** (`cryptography`). Công cụ hoạt động hoàn toàn **ngoại tuyến (offline)**, không kết nối mạng, không tải lên hay xuất bản tệp APK, và không lưu khóa trong kho mã nguồn.

## Yêu cầu

- Python 3.11+ và thư viện `cryptography` (Ed25519).
- Lưu khóa ký ở đường dẫn **ngoài kho mã nguồn** (ví dụ `~/.config/flipdex-release/`), không bao giờ commit khóa riêng tư vào Git.

## 1. Tạo cặp khóa Ed25519 ngoài kho mã nguồn

```bash
python3 server/releases.py keygen \
  --private-key ~/.config/flipdex-release/ed25519_private.pem \
  --public-key  ~/.config/flipdex-release/ed25519_public.pem
```

- Khóa riêng tư được tạo với quyền `0600`, khóa công khai `0644`.
- Mặc định không ghi đè tệp đã có (chỉ ghi đè khi truyền `--force`).

## 2. Ký manifest phát hành cục bộ

```bash
python3 server/releases.py sign \
  --private-key ~/.config/flipdex-release/ed25519_private.pem \
  --output /tmp/flipdex-manifest.json \
  --channel internal \
  --version-code 10 \
  --revision 10 \
  --version-name 0.3.0-internal.1 \
  --artifact /path/to/local/flipdex.apk \
  --rollout-percent 25 \
  --allow-install qa-flip5-01 \
  --feature hdmi_play_billing_handoff=true \
  --notes "Bản thử nghiệm nội bộ"
```

- Payload được chuẩn hóa bằng JSON canonical (`sort_keys=True`, không khoảng trắng thừa) trước khi ký Ed25519.
- Trường `expires_at` được ký trong payload (mặc định là **30 ngày** sau `released_at`, có thể ghi đè qua `--expires-at`, bắt buộc lớn hơn `released_at`).
- Trường `revision` (số nguyên dương `>= 1`, mặc định bằng `version_code`, có thể đặt qua `--revision`) được ký trong payload để hỗ trợ cập nhật staged rollout cùng phiên bản.
- Có thể truyền `--artifact` để tự tính `filename`, `sha256`, `size_bytes` từ tệp cục bộ, hoặc truyền thủ công `--filename`, `--sha256`, `--size-bytes`.

## 3. Xác minh chữ ký, tệp cục bộ và chống hạ cấp (Rollback Prevention)

```bash
python3 server/releases.py verify \
  --public-key ~/.config/flipdex-release/ed25519_public.pem \
  --manifest /tmp/flipdex-manifest.json \
  --artifact /path/to/local/flipdex.apk \
  --current-version-code 9 \
  --state ~/.local/share/flipdex-release/rollback-state.json \
  --update-state
```

- Kiểm tra schema manifest, `key_id`, chữ ký Ed25519, hạn sử dụng `expires_at` (từ chối nếu đã hết hạn; hỗ trợ đồng hồ tiêm `--now` / tham số `now` để kiểm thử fixture cũ) và khớp SHA-256/kích thước của tệp cục bộ (nếu truyền `--artifact`).
- **Chống hạ cấp & chống phát lại theo `version_code` và `revision`:**
  - Từ chối nếu `version_code < current_version_code` hoặc `revision < current_revision` (kể cả khi `version_code` cao hơn hoặc bật `--allow-same-version`).
  - Từ chối nếu cùng `revision` nhưng payload khác (`payload_sha256` khác), kể cả khi bật `--allow-same-version`.
  - Cho phép cập nhật staged rollout cho **cùng `version_code`** bằng cách tăng `revision` cao hơn mà không cần `--allow-same-version`.
  - Mặc định từ chối phát lại cùng `(version_code, revision, payload)`, trừ khi bật `--allow-same-version`.
- Tùy chọn `--state` lưu `version_code`, `revision` và `payload_sha256` cao nhất theo từng cặp `app_id:channel` bằng ghi nguyên tử (`os.replace`).

## 4. Triển khai theo giai đoạn (Staged Rollout) & Danh sách tính năng mặc định ngoại tuyến

```bash
# Đánh giá cho một thiết bị cụ thể
python3 server/releases.py evaluate \
  --public-key ~/.config/flipdex-release/ed25519_public.pem \
  --manifest /tmp/flipdex-manifest.json \
  --install-id device-abc-123 \
  --current-version-code 9

# Chế độ ngoại tuyến (không cần manifest)
python3 server/releases.py evaluate --offline
python3 server/releases.py offline-defaults
```

- **Staged rollout:** băm xác định `SHA-256(salt:app_id:channel:version_code:install_id) % 100` vào nhóm `0..99`. Đặt `percentage = 0` sẽ **dừng hoàn toàn** việc phát hành (`halted`), kể cả với các thiết bị nằm trong `allowlisted_install_ids`. Khi `percentage > 0`, thiết bị đủ điều kiện nếu nằm trong `allowlisted_install_ids`, hoặc `percentage == 100`, hoặc `bucket < percentage`.
- **Danh sách tính năng cho phép (`FEATURE_ALLOWLIST`) & mặc định ngoại tuyến (`OFFLINE_FEATURE_DEFAULTS`):**
  - Mọi tên tính năng ngoài danh sách hoặc giá trị không phải boolean đều bị từ chối khi ký và khi xác minh.
  - Khi ngoại tuyến hoặc thiết bị không thuộc nhóm rollout, hệ thống luôn trả về cấu hình mặc định an toàn (`dex_virtual_display`, `cover_launcher`, `three_screen_mode`, `touchpad_deck` bật; `hdmi_play_billing_handoff`, `crash_reporting`, `staged_rollout_beta_ui` tắt).

## 5. Chạy kiểm thử

```bash
python3 -m unittest discover -s server -v
```
