# Commands

## English

Player commands require `valorialand.use` unless plugin permissions specify otherwise.

| Command | Purpose |
|---|---|
| `/land help`, `/land version` | Help and version |
| `/land browse`, `/land list` | Browse or list lands |
| `/land info <id>` | Land details |
| `/land rent <id>`, `/land renew <id>`, `/land buy <id>`, `/land abandon <id>` | Rental and ownership |
| `/land members [id]`, `/land add|trust|remove|untrust <player> [id]`, `/land role <player> <role> [id]` | Membership |
| `/land transfer <player> [id]` | Transfer an eligible contract |
| `/land language [vi_VN|en_US|default]` | Language preference |

Admin commands require `valorialand.admin`. Destructive actions require `/landadmin confirm` within 30 seconds.

| Command | Purpose |
|---|---|
| `/landadmin pos1`, `/landadmin pos2`, `/landadmin create <id>` | Select rectangle corners and create land |
| `/landadmin info <id>`, `/landadmin list`, `/landadmin edit <id> ...` | Inspect and edit |
| `/landadmin setprice <id> <price> [rent|sale]`, `/landadmin settype <id> <type>` | Configure land prices/type |
| `/landadmin enable|disable <id>`, `/landadmin delete <id>` | Availability and deletion |
| `/landadmin debug <id>` | Inspect persisted WorldGuard mapping state |
| `/landadmin backup`, `/landadmin restore <file>`, `/landadmin export` | Data operations |
| `/landadmin confirm`, `/landadmin reload`, `/landadmin status` | Confirmation, reload, status |

**Current limitation:** the WorldGuard mapping service and debug command are present, but `/landadmin create`/`delete` are not yet wired to the region transaction workflow. Do not treat land creation as protected by a matching WorldGuard region until that workflow is completed.

## Tiếng Việt

Người chơi cần quyền `valorialand.use`, trừ khi quyền cụ thể của plugin quy định khác.

| Lệnh | Mục đích |
|---|---|
| `/land help`, `/land version` | Trợ giúp và phiên bản |
| `/land browse`, `/land list` | Duyệt hoặc liệt kê đất |
| `/land info <id>` | Chi tiết lô đất |
| `/land rent <id>`, `/land renew <id>`, `/land buy <id>`, `/land abandon <id>` | Thuê và sở hữu |
| `/land members [id]`, `/land add|trust|remove|untrust <player> [id]`, `/land role <player> <role> [id]` | Quản lý thành viên |
| `/land transfer <player> [id]` | Chuyển nhượng hợp đồng hợp lệ |
| `/land language [vi_VN|en_US|default]` | Chọn ngôn ngữ |

Lệnh quản trị cần quyền `valorialand.admin`. Thao tác nguy hiểm cần chạy `/landadmin confirm` trong vòng 30 giây.

| Lệnh | Mục đích |
|---|---|
| `/landadmin pos1`, `/landadmin pos2`, `/landadmin create <id>` | Chọn hai góc và tạo đất hình chữ nhật |
| `/landadmin info <id>`, `/landadmin list`, `/landadmin edit <id> ...` | Xem và chỉnh sửa |
| `/landadmin setprice <id> <price> [rent|sale]`, `/landadmin settype <id> <type>` | Đặt giá/loại đất |
| `/landadmin enable|disable <id>`, `/landadmin delete <id>` | Bật/tắt và xóa |
| `/landadmin debug <id>` | Kiểm tra trạng thái mapping WorldGuard đã lưu |
| `/landadmin backup`, `/landadmin restore <file>`, `/landadmin export` | Sao lưu và xuất dữ liệu |
| `/landadmin confirm`, `/landadmin reload`, `/landadmin status` | Xác nhận, tải lại, trạng thái |

**Giới hạn hiện tại:** dịch vụ mapping WorldGuard và lệnh debug đã có, nhưng `/landadmin create`/`delete` chưa được nối vào quy trình giao dịch region. Không được coi đất đã tạo là có vùng WorldGuard tương ứng cho tới khi hoàn thiện luồng đó.
