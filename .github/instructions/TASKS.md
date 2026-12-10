# TASKS.md – ValoriaLand V2.1 cho OpenCode

Quy ước: mỗi task nhỏ, làm **một task rồi dừng báo cáo**. `Dep` = task phải xong trước. `DoD` = điều kiện xong, phải chạy thật.
Spec: `docs/VALORIALAND_V2.1_SPEC.md`. Quy tắc: `AGENTS.md`.

## Prompt mẫu cho mỗi task
```text
Đọc AGENTS.md và phần spec liên quan. Thực hiện DUY NHẤT task <T-xxx>.
Liệt kê file sẽ tạo/sửa trước khi code. Build + test thật. Không giả lập kết quả.
Nếu không xác minh được version/API, hãy hỏi tôi. Báo cáo theo mẫu mục 15 của AGENTS.md rồi dừng.
```

---

## M0 – Discovery & Skeleton

**T-001 – Environment Discovery** · Dep: không
- **Người dùng cung cấp trước:** Minecraft version, Paper/Purpur build, Java, WorldGuard/WorldEdit(FAWE)/Vault/economy plugin/PlaceholderAPI version, (tùy) ItemsAdder/Oraxen/Floodgate version.
- Làm: xác minh từng dependency (Maven repo, API coordinates, Java toolchain tương thích Paper), ghi `docs/ENVIRONMENT_REPORT.md` gồm bảng tương thích, version quyết định, chiến lược shade/relocate, groupId/artifact.
- DoD: mọi dòng có nguồn xác minh hoặc ghi rõ "chưa xác minh – cần người dùng".

**T-002 – Gradle multi-module skeleton** · Dep: T-001
- Làm: 7 module theo spec mục 36, `plugin.yml` (depend WG/WE/Vault, softdepend còn lại, không folia), bootstrap chỉ log, Spotless, quy tắc dependency giữa module (kiểm tra bằng test/ArchUnit: core không import `org.bukkit`/Vault/WG).
- DoD: `./gradlew build` xanh; plugin load được, log "enabled/disabled" sạch; test kiến trúc xanh.

**T-003 – Packaging & CI script cục bộ** · Dep: T-002
- Làm: shadow jar + relocation theo T-001, script chạy Paper headless (nếu môi trường cho phép) hoặc hướng dẫn thủ công.
- DoD: jar chạy, không xung đột class; ghi rõ cách test thật.

## M1 – Foundation

**T-004 – ConfigManager** · Dep: T-002
- Làm: load đa file, default, `config-version`, merge key mới không ghi đè, backup trước migration, validate, reload atomic, log lỗi theo file/path.
- DoD: test YAML hỏng không crash, giữ config cũ; test merge key mới.

**T-005 – MessageService & Localization** · Dep: T-004
- Làm: `vi_VN`, `en_US`, MiniMessage + cache, fallback 4 tầng, log key thiếu một lần, hàm **escape** chuỗi người chơi, `@key` resolver.
- DoD: test thiếu key, đổi locale, injection `<click:...>` bị vô hiệu.

**T-006 – Command & Permission framework** · Dep: T-005
- Làm: bộ khung command, tab completion, validation, hằng số permission, `/landadmin reload|help|status` (status cơ bản), xác nhận hai bước tái sử dụng.
- DoD: MockBukkit test command; reload không crash khi config lỗi.

**T-007 – Integration Registry & Dependency Validation** · Dep: T-004
- Làm: kiểm tra hard dep (WG, WE, Vault + có economy provider), optional dep, báo lỗi rõ và disable an toàn nếu thiếu hard dep.
- DoD: test thiếu từng dependency → thông báo đúng, không NPE.

**T-008 – Executors & Scheduler lifecycle** · Dep: T-002
- Làm: DB executor, `Sync.main()`, hủy task khi disable, cấm chạm plugin sau disable.
- DoD: test shutdown sạch, không thread rò rỉ.

## M2 – Storage

**T-009 – Migration engine + schema v1 (SQLite)** · Dep: T-008
- Làm: `schema_version`, migration có version, backup trước migration, bảng core (lands, land_geometry, land_types, land_active_contracts với PK `land_id`, transactions, journal, land_history, name_cache, server_lock…).
- DoD: migrate từ DB rỗng; migration thất bại → plugin dừng; test restart giữ dữ liệu.

**T-010 – Money type, Land/LandType model, repositories, cache** · Dep: T-009
- Làm: `Money` (long minor unit) + chuyển đổi Vault biên, `Land`/`LandPricing` immutable, `PricingService` (override → type → global), repo async, Caffeine cache + invalidation, landId validator.
- DoD: CRUD Land/LandType; trùng `landId` (không phân biệt hoa thường) bị từ chối; giá âm bị từ chối; test overflow.

**T-011 – Backup/Restore + audit retention** · Dep: T-010
- Làm: `/landadmin backup|restore` có xác nhận, giữ N bản, export JSON, dọn audit theo retention.
- DoD: backup → restore giữ nguyên dữ liệu (test thật).

## M3 – Protection base, Geometry, Creation

**T-012 – WorldGuard Adapter** · Dep: T-007, T-010
- Làm: tạo/cập nhật/xóa region của ValoriaLand, mapping `land_id→region_id`, collision handling, owner/member sync, default flags theo Land Type, reconcile + `landadmin debug`, không xóa region ngoài plugin, xử lý world unload.
- DoD: test với server/WG thật hoặc ghi rõ cách test; kịch bản region bị xóa ngoài plugin được phát hiện.

**T-013 – Rectangle geometry + boundary convention** · Dep: T-010
- Làm: `LandGeometry`, Rectangle, `BoundingBox2D`, minY/maxY, block-inclusive, `getBlockArea`.
- DoD: unit test biên, kích thước 0, khác world.

**T-014 – Spatial index + overlap (async)** · Dep: T-013
- Làm: index chunk-grid/R-tree trong RAM, overlap theo world + khoảng Y, truy vấn "block→Land" O(1)/O(log n).
- DoD: test overlap, khác world, benchmark cơ bản N lớn.

**T-015 – Native Selection Tool** · Dep: T-013, T-006
- Làm: `selection pos1/pos2/finish/cancel`, preview particle, kiểm tra diện tích/tọa độ (chưa polygon).
- DoD: MockBukkit test luồng chọn + hủy.

**T-016 – WorldEdit Selection Adapter** · Dep: T-015, T-007
- Làm: adapter trả `LandGeometry` chuẩn; tắt được; Native vẫn chạy khi thiếu adapter.
- DoD: cả hai nguồn cho cùng kết quả cho cùng vùng.

**T-017 – Land creation/edit/delete workflow (command)** · Dep: T-012, T-014, T-016
- Làm: `/landadmin create|delete|edit|info|list|setname|settype|setprice…|enable|disable|setspawn`, transaction tạo Land (bản ghi + region, rollback/`NEEDS_RECONCILE`), history/audit, state machine Land (bảng 4.1) + test chuyển trạng thái hợp lệ/không hợp lệ.
- DoD: admin tạo/sửa/xóa đất thật, region WG đúng, không chồng lấn, restart giữ dữ liệu.

## M4 – Block Rules (v2.0 cơ bản)

**T-018 – BlockKey, BlockKeyRegistry, SPI CustomContentProvider (chưa provider)** · Dep: T-002
- Làm: `BlockKey`, id dày đặc, vanilla từ registry **[VERIFY]**, interface SPI, `ProviderRegistry` rỗng.
- DoD: unit test registry; core không import Bukkit.

**T-019 – Pattern parser + validator** · Dep: T-018
- Làm: parser theo Phụ lục A (`*`, `*!a,b`, glob, `#tag`, `@group`, group tự định nghĩa, phát hiện vòng lặp, giới hạn), lỗi theo file/dòng + gợi ý gần đúng, `blocks test`.
- DoD: bộ test ngữ pháp (hợp lệ/không hợp lệ), regex tắt mặc định.

**T-020 – Compile (BitSet) + Evaluator + scope** · Dep: T-019, T-017
- Làm: biên dịch theo `(scope, role, action)`, thuật toán 12.6, scope Land/Role/Type/World/Global, `default-mode: INHERIT`, `Decision{reason}`, bảng `land_block_rules`.
- DoD: test ưu tiên tầng, WHITELIST rỗng, "chỉ siết không nới", bitset khớp toàn registry.

**T-021 – Listeners break/place/interact/container + feedback + explain** · Dep: T-020, T-014
- Làm: listener thoát sớm ngoài đất, feedback (actionbar/sound/cooldown), `audit-mode`, `blocks explain|rules|set|reset`.
- DoD: test thật: người không quyền bị WG chặn, người có quyền bị Block Rules siết đúng; không query DB trong listener.

## M5 – Economy & Transaction

**T-022 – Vault adapter + EconomyService** · Dep: T-010, T-007
- Làm: gọi Vault trên main thread, chuyển `Money↔double` ở biên, kiểm tra provider, lỗi rõ ràng.
- DoD: test với economy giả (withdraw/deposit/insufficient/unavailable).

**T-023 – TransactionService + journal + state machine** · Dep: T-022
- Làm: luồng reserve-first (spec 9.2), idempotency key, `withdraw-intent`, striped lock theo landId, bù trừ.
- DoD: test song song nhiều request cùng land → một thành công; duplicate request không trừ hai lần.

**T-024 – Recovery + MANUAL_REVIEW + tx commands** · Dep: T-023
- Làm: bảng recovery 9.3, `/landadmin tx list|info|resolve`, thông báo admin.
- DoD: test kill giữa **từng** bước → kết quả đúng bảng 9.3.

## M6 – Rental & Ownership

**T-025 – RentalService (thuê) + limits** · Dep: T-023, T-017
- Làm: contract RESERVED→ACTIVE, `limits.yml` + `valorialand.limit.<group>`, `/land rent|info|list`.
- DoD: thuê thành công; concurrent rent; vượt giới hạn bị từ chối; WG sync tenant.

**T-026 – OwnershipService (mua)** · Dep: T-025
- Làm: purchase flow, `/land buy`, ownership record + lịch sử, không mua land không `AVAILABLE`.
- DoD: concurrent purchase; thuê và mua tranh nhau → một bên thắng.

**T-027 – Renew, deposit, abandon/refund, reminders** · Dep: T-025
- Làm: gia hạn (`max-total-days`), cọc, `abandon` + refund policy, nhắc hạn online/offline (`land_reminders`).
- DoD: test gia hạn cộng dồn, refund theo chế độ, nhắc không lặp.

**T-028 – Expiration scheduler + Grace/Lock + retrieval access** · Dep: T-027, T-012
- Làm: hết hạn → `EXPIRED_LOCKED(GRACE)` → `LOCKED`, thu quyền member, retrieval access, `unlock/force-expire/reset`, `auto-release` (mặc định tắt), `pause-timer-on-*`.
- DoD: giữ nguyên công trình; test thời gian bằng clock giả; restart giữa chừng vẫn đúng.

**T-029 – Admin rental/ownership commands + audit** · Dep: T-028
- DoD: toàn bộ acceptance Land/Rental/Ownership của v2.0 quản lý được bằng command.

## M7 – GUI

**T-030 – GUI Engine core** · Dep: T-029
- Làm: menu registry, item definition + provider + fallback, render (dữ liệu từ cache), click safety (cancel mọi đường), action registry whitelist, đường gọi vào Application Service.
- DoD: test không dupe/lấy item; menu YAML lỗi không crash.

**T-031 – Expression Engine** · Dep: T-030
- Làm: tokenizer/parser Phụ lục B, whitelist biến, giới hạn, lỗi khi load.
- DoD: test biểu thức sai, injection, vượt độ sâu.

**T-032 – States/toggle/cycle + Collection + title-states + show-if** · Dep: T-031
- DoD: Land Browser hiện đủ trạng thái màu khác nhau; phân trang 0/1/n; filter/sort đổi được.

**T-033 – Menu player mặc định** · Dep: T-032
- Làm: Main, Marketplace, Land Detail, Rental/Purchase Confirmation, My Lands/Rentals/Ownerships, Language (YAML mặc định vi/en).
- DoD: thuê/mua/gia hạn/abandon hoàn toàn bằng GUI; giá GUI = command.

**T-034 – Menu admin mặc định + Block Rules Editor cơ bản** · Dep: T-033, T-021
- DoD: admin quản lý Land + luật block bằng GUI.

**T-035 – GUI validation, reload atomic, `gui` commands, Bedrock mode** · Dep: T-034
- DoD: `/landadmin gui validate|reload`; reload lỗi giữ bản cũ; mọi hành động có đường left-click.

## M8 – Hardening v2.0

**T-036 – Concurrency, crash, memory, performance pass** · Dep: T-035
**T-037 – Docs v2.0 + TEST_REPORT.md thật + server test nghiệm thu** · Dep: T-036
- DoD: toàn bộ "Core acceptance" mục 38 của v2.0 đạt bằng test thực chạy → **tag v2.0**.

---

## M9 – v2.1

- **T-038 Polygon** (validate, shoelace, tự giao, `max-vertices`, conformance test với WG, WG polygonal region).
- **T-039 Transfer** (model, flow, cooldown, expiry, lock theo landId, `FAILED`).
- **T-040 MySQL/MariaDB** (Hikari, Testcontainers, `server_lock`).
- **T-041 Members/Roles/Permission inheritance + GUI** .
- **T-042 Auto-renew + upkeep tùy chọn**.
- **T-043 PlaceholderAPI + cache**.
- **T-044 Quota + action mở rộng** (`explode/fire/piston/fluid-flow/grow/bucket/trample`, preset, `recount`).
- **T-045 GUI template/extends/component, update-interval, then/else, theme**.
- **T-046 Teleport, border preview, sale sign, import V1**.
- **T-047 Hardening + tag v2.1**.

## M10 – v2.2

- **T-048 Public API + ServicesManager + versioning**.
- **T-049 Events (Pre/Post) + dedupe thread contract**.
- **T-050 [VERIFY] Đọc API thật ItemsAdder/Oraxen**, cập nhật `ENVIRONMENT_REPORT.md`.
- **T-051 ItemsAdderProvider** (block, furniture, item; lifecycle PENDING/READY/ORPHAN/INACTIVE).
- **T-052 OraxenProvider** (tương tự).
- **T-053 Custom content trong Block Rules** (pattern `provider:*`, `@custom/@furniture`, `FAIL_CLOSED/OPEN`, dedupe, furniture quota, `blocks custom …`).
- **T-054 Custom GUI adapter** (title glyph, icon, `bedrock-title`, fallback Chest).
- **T-055 Điều kiện `[…]`, schedule, drops, `protect-original`, Discord webhook**.
- **T-056 Hardening + docs đầy đủ + tag v2.2**.

---

## Việc người dùng cần làm trước khi bắt đầu
1. Đặt 3 file vào repo: `AGENTS.md` (root), `docs/VALORIALAND_V2.1_SPEC.md`, `docs/TASKS.md`.
2. Chuẩn bị thông tin cho T-001 (version MC/Paper/Java và các plugin).
3. Có một server test (Paper) cài WG/WE/Vault + plugin economy; sau này thêm ItemsAdder/Oraxen.
4. Duyệt báo cáo sau **mỗi** task trước khi cho agent làm task kế tiếp.
