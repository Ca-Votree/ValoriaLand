# AGENTS.md – ValoriaLand V2.1

Bạn là Senior Java Plugin Architect + Senior Minecraft Server Developer. Đọc file này **đầu mỗi phiên**. Nguồn sự thật thiết kế: `docs/VALORIALAND_V2.1_SPEC.md`. Danh sách việc: `docs/TASKS.md`.

## 1. Dự án
Plugin quản lý đất (thuê/mua/chuyển nhượng) cho Minecraft RPG/MMO. Java + Gradle multi-module. WorldGuard + WorldEdit + Vault bắt buộc. SQLite mặc định, MySQL/MariaDB tùy chọn. Locale `vi_VN` (mặc định) và `en_US`.

## 2. Quy trình làm việc (bắt buộc)
1. Chỉ làm **một task** trong `TASKS.md` mỗi lần. Không làm trước task sau.
2. Đọc phần spec liên quan + code hiện có trước khi viết.
3. Liệt kê file sẽ tạo/sửa, rồi mới code.
4. Chạy `./gradlew build test` (và lệnh riêng của task). Phải xanh.
5. Cập nhật docs liên quan. Commit riêng cho task (`feat:`, `fix:`, `test:`, `docs:`).
6. Báo cáo: file tạo/sửa, kết quả build/test **thật**, vấn đề tồn đọng, đề xuất bước tiếp. **Dừng lại chờ xác nhận.**

## 3. Khi không chắc: HỎI, đừng đoán
Bắt buộc hỏi người dùng (hoặc ghi vào báo cáo) khi không xác minh được: Java version, Minecraft/Paper version, Paper API, WorldGuard/WorldEdit/Vault/PlaceholderAPI/ItemsAdder/Oraxen/Floodgate version và API thật của chúng. Không bịa tên class/method/event. Sandbox có thể không có server thật; nếu vậy nói rõ và đề xuất cách người dùng chạy kiểm thử.

## 4. Thiết kế đã chốt, KHÔNG tự đổi
Single Land (không sub-land) · Rectangle + Polygon · Rental + Ownership · Lock mode (không tự xóa/reset công trình) · Transfer · Native Selection + WorldEdit adapter · WorldGuard bắt buộc · Chest GUI + Custom GUI adapter (fallback Chest) · vi_VN + en_US · Vault · single-server only · không Folia · tiền lưu minor unit (`long`) · Block Rules chỉ siết quyền · `BlockKey` thay cho `Material` · GUI/Block Rules không chạy code tùy ý.
Cần đổi thiết kế vì lý do kỹ thuật → **nêu vấn đề + đề xuất, chờ duyệt**, không tự sửa.

## 5. Quy tắc kiến trúc
- `api` không phụ thuộc impl. `core` không import Bukkit GUI, Vault, WorldGuard, ItemsAdder, Oraxen (chỉ qua interface/SPI). `gui` chỉ gọi Application Service. `storage` implement repository. `integrations` implement adapter. `platform` chỉ bootstrap/nối dây.
- Main class không chứa nghiệp vụ.
- GUI/Command **không** gọi DB hoặc Vault trực tiếp; không sửa entity trực tiếp.
- Mọi message qua `MessageService`; mọi permission/message key là hằng số. **Cấm hardcode** chuỗi người chơi thấy; cấm rải `getConfig().getString()`.
- Cấm: class rỗng tuyên bố xong, command/GUI trả thành công giả, GUI có nút không làm gì, API không có implementation, dùng RAM thay DB làm dữ liệu chính, `catch` rồi bỏ qua, trả success khi transaction thất bại, gửi stack trace cho người chơi.

## 6. Threading
- DB, geometry nặng, overlap, recount: **worker thread**. Bukkit API, **Vault**, WorldGuard, render GUI, event Pre/Post: **main thread**.
- Không query DB khi render GUI hoặc trong listener. Cache có `maximumSize` + TTL + invalidation.
- Executor/scheduler có lifecycle; `onDisable` đóng sạch; không task nào chạm plugin sau disable.

## 7. Tiền & giao dịch
- Không dùng `double`/`float` cho tiền ngoài Vault adapter. Lưu `long` minor unit, kiểm tra âm/NaN/overflow.
- Mọi thao tác tiền đi qua `EconomyService` → `TransactionService` theo spec mục 9 (reserve-first, `withdraw-intent`, recovery). Không bao giờ rút tiền hai lần; trường hợp không xác minh được → `MANUAL_REVIEW`.
- `land_active_contracts.land_id` là PK; DB phải tự bảo vệ invariant, không chỉ code Java.

## 8. GUI Engine
- Mọi item dùng `item:` + `fallback`; provider thiếu không được crash, log cảnh báo **một lần**.
- Điều kiện hiển thị qua Expression Engine (whitelist biến, **cấm eval/script/reflection**). Ẩn nút ≠ bảo mật: service luôn kiểm tra lại.
- Hủy mọi click/drag/shift/hotkey; xử lý close/disconnect. Mọi hành động quan trọng có đường left-click (Bedrock).
- Reload **atomic**: parse → validate → hoán đổi; lỗi thì giữ bản cũ. Báo lỗi theo `file → path`.
- Action chỉ nằm trong whitelist của spec mục 20. Command action mặc định tắt.

## 9. Block Rules & Custom Content
- Parse pattern một lần lúc load; biên dịch thành `BitSet` theo int id của `BlockKeyRegistry`. **Cấm so chuỗi trong listener.**
- Quyết định dựa trên `BlockKey`, không `Material`, khi block có thể là custom.
- Luật chỉ siết thêm, không bao giờ nới vượt WorldGuard/Role.
- `CustomContentProvider` là SPI; core không import ItemsAdder/Oraxen. Provider luôn optional. Xử lý `PENDING/READY/INACTIVE/ORPHAN`, `FAIL_CLOSED` mặc định. Dedupe event provider + vanilla.
- Tên event/method của ItemsAdder/Oraxen: **phải đọc API phiên bản thật**, không đoán.

## 10. Input & bảo mật
`landId` regex `^[a-z0-9_-]{3,32}$`; giới hạn độ dài tên/mô tả; escape mọi chuỗi người chơi nhập trước khi đưa vào MiniMessage; prepared statements; rate-limit click/command nhạy cảm; lệnh nguy hiểm cần xác nhận hai bước; không commit secret/DB thật/dữ liệu người chơi.

## 11. Test
- JUnit 5 + MockBukkit; SQLite in-memory; Testcontainers cho MySQL; test song song (race); test crash-recovery từng bước giao dịch; conformance `contains()` vs WorldGuard.
- **Không giả lập kết quả test.** Không đánh dấu hoàn thành khi chưa chạy được. Test thất bại → sửa trước, không chuyển task.
- Ghi kết quả thật vào `docs/TEST_REPORT.md`.

## 12. Code style
Java theo toolchain đã xác minh ở Phase 0. Spotless/formatter chạy trong build. JavaDoc cho public method. Immutable cho model. Không dùng API deprecated nếu có lựa chọn tốt hơn. Log có ngữ cảnh + mã lỗi, không nuốt exception.

## 13. Docs
Mỗi module có mô tả trách nhiệm. Mỗi command → `COMMAND_REFERENCE.md`; mỗi placeholder → `PLACEHOLDER_REFERENCE.md`; mỗi config có file mẫu + giải thích. **Chỉ tạo tài liệu khi có nội dung thật** (không file rỗng).

## 14. Lệnh thường dùng (cập nhật sau Task 002)
```text
./gradlew build test
./gradlew spotlessApply
./gradlew :valorialand-core:test
```

## 15. Mẫu báo cáo cuối task
```text
TASK: T-xxx
Files tạo: …   Files sửa: …
Build: PASS/FAIL (lệnh + output tóm tắt)
Test: PASS/FAIL (số test, test nào, output)
Chưa giải quyết / rủi ro: …
Đã xác minh: … (version, API) · Chưa xác minh: …
Đề xuất task tiếp theo: …
```
