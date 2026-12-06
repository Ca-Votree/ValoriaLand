# Architecture

## English

The Gradle build contains seven modules:

- `valorialand-api`: public models and API
- `valorialand-core`: configuration, localization, geometry, and application services
- `valorialand-platform`: Paper bootstrap, commands, listeners, and schedulers
- `valorialand-gui`: inventory menus
- `valorialand-storage`: database and repositories
- `valorialand-integrations`: Vault, WorldGuard, and WorldEdit adapters
- `valorialand-test`: automated tests

SQLite schema migrations are versioned. Land prices use integer minor units with per-land → type → global precedence. WorldGuard calls are intended for the server thread; DB calls use managed worker threads. Region mappings use persistent ownership records and fingerprints for collision protection and reconciliation.

Known incomplete work includes connecting land creation/deletion transactions to WorldGuard, live-server verification, full module-boundary cleanup, and the later selection, transaction recovery, and custom-content tasks.

## Tiếng Việt

Gradle build gồm bảy module:

- `valorialand-api`: model và API công khai
- `valorialand-core`: cấu hình, bản địa hóa, hình học và application service
- `valorialand-platform`: bootstrap Paper, lệnh, listener và scheduler
- `valorialand-gui`: giao diện inventory
- `valorialand-storage`: database và repository
- `valorialand-integrations`: adapter Vault, WorldGuard và WorldEdit
- `valorialand-test`: kiểm thử tự động

Migration SQLite được đánh version. Giá đất lưu bằng đơn vị tiền nhỏ nhất, ưu tiên giá từng đất → loại đất → toàn cục. Lệnh WorldGuard phải chạy trên main thread; database dùng worker thread có quản lý vòng đời. Mapping region dùng bản ghi quyền sở hữu và fingerprint để chống collision, reconcile.

Các phần còn thiếu gồm nối giao dịch tạo/xóa đất với WorldGuard, kiểm thử máy chủ thật, hoàn thiện ranh giới module và các task selection, phục hồi giao dịch, nội dung tùy chỉnh sau này.
