# 9D Mobile cho Android

*(English below)*

9D Mobile là bản sửa của **Moonlight Android** để chơi **Cửu Long Tranh Bá** (9D) trên điện thoại/máy tính bảng
Android: PC chạy game và Sunshine, điện thoại nhận hình và gửi thao tác qua mạng LAN.

- Mã gốc: <https://github.com/moonlight-stream/moonlight-android>
- Giấy phép: **GNU GPL v3** (xem `LICENSE.txt`). Bản sửa này cũng theo GPL v3: ai nhận app thì có quyền nhận mã nguồn.
- Bản iPhone/iPad: repo `moonlight-ios`, nhánh `9d-mobile` (xem `README-9D.md` ở đó).

## Khác gì so với Moonlight

- Tên app "9D Mobile", applicationId `online.ninedragons.mobile` (bản root: `online.ninedragons.mobile.root`), bản 1.1.1 (versionCode 3), giao diện đỏ/vàng.
- Nút phím 9D trên màn hình (kéo thả, đổi cỡ, lưu bố cục, đặt lại trong Cài đặt).
- Ghép bằng mã QR `ninedm://pair?...` của launcher 9D (nút **Quét mã QR**, hoặc quét bằng app camera; vẫn nhận kiểu cũ `9dm://`). Chỉ khi ghép bằng mã PIN của QR điện thoại mới xưng tên "9DMobile" (launcher tự trả lời); ghép tay thì xưng tên máy (Build.MODEL) và nhập mã PIN ở hàng "Ghép không dùng QR" của launcher.
- Vào thẳng game khi mở app từ biểu tượng; chỉ hiện Cửu Long Tranh Bá.
- Bảng **Chọn khung game** trước mỗi lần mở game mới (không hiện khi vào lại game đang chạy): "Vừa màn điện thoại" (luồng
  1080p/720p 60 FPS, PC vẽ game theo tỉ lệ điện thoại, điện thoại phủ kín) hoặc 1 cỡ client 1024x768 … 1920x1080 (luồng đúng
  cỡ đó, hiện trọn có viền đen, không cắt; báo launcher qua `gcmap` bit 31). Hợp đồng với launcher:
  `9D-build\tools\launcher\MOBILE-FRAME.md`. Hai ô cũ "Phủ kín màn" / "Tự chọn độ phân giải" đã bỏ.
  Chỉ hiện các cỡ mà bộ giải mã của máy nhận được. Vào lại game: app dùng khung đã lưu, nhưng "Vừa màn" chỉ được tin
  khi app thấy phiên đó còn chạy liên tục (khoảng trống tối đa 60 giây); PC không còn chạy game thì khung lưu bị xoá;
  còn nghi ngờ thì hiện trọn luồng, không cắt.
- Mở bàn phím trong game: ẩn nút 9D (nhả hết phím đang giữ), hiện dải chữ đã gõ ngay trên bàn phím (nút **Đóng** ở
  cuối dải); đóng bàn phím là nút về.
- Nút Kết thúc / nút Back: Đổi / mở thêm client / Thoát game (đóng trên PC) / Tạm rời / Huỷ.
- 1.2.1: cột trái từ trên xuống Gần, Xa, Thoát, Chat, Camera (bố cục cũ đã lưu của các nút này và hàng trên cùng
  được đưa về mặc định 1 lần); vị trí mặc định tránh tai thỏ/lỗ camera. Nút **Client** (hàng trên cùng, trái nút
  Kết thúc) gửi F24 = mở màn "Đổi client" của launcher; lúc đó các nút 9D ẩn, chỉ còn Client và nút **Hiện phím**;
  nút về sau lần chạm lên một thẻ client hoặc nút "Quay lại" của màn đó (chạm chỗ trống thì không), khi bấm Client
  lần nữa, bấm Hiện phím, sau 60 giây không chạm, hoặc khi luồng bắt đầu/kết thúc. Sau khi chạm thẻ bên phải (có thể
  là "Mở thêm client", màn PC có khi còn mở) hoặc bấm Hiện phím, app không chắc màn PC đã đóng: lần bấm Client kế
  tiếp (trong 60 giây) giữ nguyên các nút và hiện viên **Ẩn phím** để tự ẩn nếu màn chọn client hiện ra.
  Camera: gửi mỗi khung hình (Choreographer), làm mượt nhẹ. Khi con trỏ trôi tới giới hạn thì nhả chuột phải ~70 ms
  để đặt lại (trước ~90 ms), phần chuyển động trong lúc đó chỉ giữ ~35 ms rồi bù chậm (1,5 lần tốc độ ngón tay, trước
  là 2 lần); lúc ngón tay dừng mà con trỏ đã trôi ≥35% giới hạn thì đặt lại luôn (không thấy khựng), nhấn lại ngay
  khi ngón tay đi tiếp. Bàn phím Android 11+: nếu sau ~750 ms vẫn chưa lên thì gọi toggleSoftInput 1 lần.

### Chơi xa nhà qua Tailscale (1.2.4)

Cài **Tailscale** trên PC và điện thoại, đăng nhập cùng 1 tài khoản, rồi quét mã QR của launcher 1 lần ở nhà.
App nhớ thêm địa chỉ Tailscale (100.64.0.0/10) có trong mã QR (lưu riêng, không ghi đè địa chỉ LAN). Khi ra ngoài
(4G, mạng khác) chỉ cần bật Tailscale trên điện thoại: app hỏi địa chỉ LAN, địa chỉ thủ công, rồi địa chỉ Tailscale.
Không cần mở cổng router, UPnP hay IP công khai. Quét lại mã QR không có địa chỉ 100.x thì địa chỉ Tailscale cũ được giữ.

## Tự build

Cần Android Studio (hoặc JDK 17 trở lên + Android SDK + NDK `29.0.14206865`).

```bash
git clone --recursive <repo của bạn> moonlight-android
cd moonlight-android
git checkout 9d-mobile
./gradlew assembleNonRootDebug        # APK thử: app/build/outputs/apk/nonRoot/debug/
```

### Bản phát hành có chữ ký

Keystore phát hành do chủ app tạo và **cất ngoài repo**. Tạo file `keystore.properties` ở thư mục gốc repo
(đã nằm trong `.gitignore`, không bao giờ commit), chỉ ghi đường dẫn khóa và tên khóa, **không ghi mật khẩu**:

```properties
storeFile=D:/duong/dan/ngoai/repo/9dremote-release.jks
keyAlias=9dremote
```

Mật khẩu chỉ đưa cho gradle qua biến môi trường lúc dựng: `NINED_KS_PASSWORD` (mật khẩu keystore) và
`NINED_KEY_PASSWORD` (mật khẩu khóa, bỏ trống thì dùng luôn mật khẩu keystore), rồi chạy
`./gradlew assembleNonRootRelease`. Không có file `keystore.properties` thì APK release ra bản chưa ký.
(Các dòng `storePassword=` / `keyPassword=` cũ trong file vẫn được nhận để tương thích, nhưng đừng dùng vì lộ mật khẩu.)
Mất keystore = không cập nhật được app đã cài, nên hãy sao lưu nó (và mật khẩu) ở nơi an toàn.

Không commit: `keystore.properties`, `*.jks`, `*.keystore`, `local.properties` (đã có trong `.gitignore`).

---

# 9D Mobile for Android

9D Mobile is a modified **Moonlight Android** for playing **Cửu Long Tranh Bá** (Nine Dragons) on Android phones and
tablets: the PC runs the game and Sunshine, the device shows the video and sends input over the LAN.

- Upstream: <https://github.com/moonlight-stream/moonlight-android>
- License: **GNU GPL v3** (see `LICENSE.txt`). These changes are GPL v3 as well; whoever receives the app may get the source.
- iPhone/iPad version: repo `moonlight-ios`, branch `9d-mobile` (see its `README-9D.md`).

## What is different from Moonlight

- App name "9D Mobile", applicationId `online.ninedragons.mobile` (root flavor: `online.ninedragons.mobile.root`), 1.1.1 (versionCode 3), red/gold theme.
- On-screen 9D keys (move, resize, saved layout, reset in Settings).
- QR pairing with the 9D launcher's `ninedm://pair?...` code (**Scan QR** button or any camera app; the old `9dm://` still works). Only a pairing with the QR's PIN uses the name "9DMobile" (the launcher answers it by itself); a manual pairing uses the phone model (Build.MODEL) and its PIN is typed in the launcher's "Pairing without the QR" row.
- Auto start from the app icon, only the 9D game in the app grid.
- **Choose the game frame** before every fresh launch (not when resuming a running game): "Fit the phone screen"
  (1080p/720p 60 FPS stream, the PC draws the game in the phone's shape, the phone crops to fill) or a client size
  1024x768 … 1920x1080 (stream of exactly that size, shown whole with black bars, never cropped; the launcher is told
  through `gcmap` bit 31). Launcher contract: `9D-build\tools\launcher\MOBILE-FRAME.md`. The old "Fill the phone screen" /
  "Automatic resolution" settings are gone. Only sizes the phone's decoder accepts are offered. Resuming uses the
  stored frame, but "Fit" is only trusted while the app has seen that session running without a gap (at most 60 s);
  a PC that no longer runs the game drops the stored frame; when in doubt the stream is shown whole, never cropped.
- Opening the keyboard in game hides the 9D keys (everything held is released) and shows what you type in a bar right
  above the keyboard (with a **Close** button); closing the keyboard brings the keys back.
- Exit key / Back: Switch / open another client / Quit game (close it on the PC) / Leave for now / Cancel.
- 1.2.1: left column top to bottom Near, Far, Close, Chat, Camera (saved places of these keys and of the top line are
  reset once); default places avoid the notch / camera hole. A **Client** key (top line, left of Exit) sends F24 = the
  launcher's "Switch client" screen; meanwhile the 9D keys are hidden except Client and a **Show keys** pill; they come
  back after a tap on a client card or "Quay lại" of that screen (not on empty space), Client again, Show keys, 60 s
  without a tap, or when the stream starts/ends. After a tap on the right card (may be "Mở thêm client", the PC screen
  may stay open) or Show keys, the app is not sure the PC screen is closed: the next Client press (within 60 s) keeps
  the keys and offers a **Hide keys** pill instead. Camera pad: sent once per display frame (Choreographer), lightly
  smoothed; a re-park at the drift limit keeps the right button up ~70 ms (was ~90), only ~35 ms of the movement made
  meanwhile is kept and caught up at 1.5x the finger speed (was 2x); when the finger rests after using >= 35% of the
  limit the cursor is re-parked right away (no visible stop) and the button pressed again as the finger moves on.
  Keyboard on Android 11+: still not up after ~750 ms -> one toggleSoftInput fallback.

### Away-from-home play via Tailscale (1.2.4)

Install **Tailscale** on the PC and the phone, signed in to the same account, and scan the launcher's QR code once at
home. The app also remembers the Tailscale address (100.64.0.0/10) found in the code (stored on its own, the LAN address
is not overwritten). Away from home (4G, another network) just turn Tailscale on in the phone: the app tries the LAN
address, the manual address, then the Tailscale address. No router port forwarding, UPnP or public IP needed. Scanning
again a code without a 100.x address keeps the saved Tailscale address.

## Building

Android Studio (or JDK 17 trở lên + Android SDK + NDK `29.0.14206865`):

```bash
git clone --recursive <your repo> moonlight-android
cd moonlight-android
git checkout 9d-mobile
./gradlew assembleNonRootDebug        # test APK: app/build/outputs/apk/nonRoot/debug/
```

**Signed release**: the release keystore is created and kept by the app owner **outside the repo**. Put its location in a
git-ignored `keystore.properties` at the repo root with only `storeFile` and `keyAlias` (no passwords on disk), pass the
passwords through the environment variables `NINED_KS_PASSWORD` and `NINED_KEY_PASSWORD` (defaults to the keystore
password), then run `./gradlew assembleNonRootRelease`. Without that file the release APK is unsigned. Legacy
`storePassword`/`keyPassword` entries in the file are still honoured but should not be used. Back up the keystore and its passwords:
losing it means installed apps can no longer be updated.

Never commit `keystore.properties`, `*.jks`, `*.keystore` or `local.properties` (all in `.gitignore`).
