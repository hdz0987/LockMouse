# Mouse Lock - Hướng dẫn build & cài đặt

## Yêu cầu
- Android 8.0+ (API 26+)
- **Root (Magisk)**
- Android Studio Hedgehog trở lên (hoặc dùng Gradle CLI)

## Build APK

1. Mở Android Studio → Open → chọn thư mục `MouseLock`
2. Chờ Gradle sync xong
3. Menu Build → Build Bundle(s) / APK(s) → Build APK(s)
4. APK nằm ở: `app/build/outputs/apk/debug/app-debug.apk`

## Cài đặt

```bash
adb install app-debug.apk
```

Hoặc copy APK sang máy Android và mở trực tiếp.

## Lần đầu dùng

1. Mở app **Mouse Lock**
2. Cấp quyền **"Hiển thị trên ứng dụng khác"** (app tự mở trang cài đặt)
3. Khi hỏi Magisk → cấp quyền **root** cho app
4. Điều chỉnh **Độ nhạy** (mặc định 1.5)
5. Bấm **▶ Bật Mouse Lock**
6. Mở Roblox
7. **Giữ chuột phải** → camera xoay tự do
8. **Thả chuột phải** → camera dừng

## Tắt overlay

Bấm nút ✖ nhỏ ở góc màn hình, hoặc mở app và bấm Tắt.

## Điều chỉnh nếu cần

Mở `MouseLockService.kt`:
- `SENSITIVITY` (dòng ~40): độ nhạy, tăng nếu cần xoay nhanh hơn
- `SWIPE_MAX` (dòng ~44): khoảng cách swipe trước khi reset anchor (giảm nếu xoay bị giật)
- `anchorX / anchorY`: điểm giữa màn hình đặt "ngón tay ảo"

## Cách hoạt động

```
Chuột phải xuống
  → Đặt ngón tay ảo giữa màn hình
  → Ẩn con trỏ chuột

Di chuột (khi đang giữ)
  → Đọc delta X/Y của chuột
  → Inject swipe tương ứng vào màn hình
  → Roblox nhận như vuốt tay thật → camera xoay
  → Nếu ngón tay ra gần mép → nhấc lên, đặt lại giữa

Chuột phải lên
  → Nhấc ngón tay ảo → camera dừng
  → Hiện lại con trỏ
```

## Lưu ý

- Lệnh inject dùng `su -c "input touchscreen swipe ..."` (cần root)
- Mỗi lệnh có độ trễ ~5–15ms. Nếu bị lag, giảm độ nhạy hoặc tăng SWIPE_MAX
- Nếu Roblox cập nhật chống hack → app vẫn hoạt động vì inject qua input system, không sửa game
