# VALORIALAND
## MASTER DEVELOPMENT PLAN & TECHNICAL SPECIFICATION

**Project:** ValoriaLand  
**Developer:** Valoria Development Team  
**Project type:** Minecraft Land Management Framework  
**Primary language:** Vietnamese  
**Supported languages:** Vietnamese (`vi_VN`), English (`en_US`)  
**Configuration format:** YAML  
**Platform:** Paper / Paper-compatible servers  
**Database:** SQLite / MySQL  
**Build system:** Gradle  
**Implementation language:** Java  

---

# 1. TỔNG QUAN DỰ ÁN

## 1.1. Mục tiêu

ValoriaLand là plugin quản lý bất động sản trong Minecraft, cho phép quản trị viên tạo và quản lý các khu đất để người chơi có thể:

- Xem danh sách đất có thể thuê hoặc mua.
- Thuê đất theo thời hạn.
- Mua đất và sở hữu vĩnh viễn.
- Gia hạn hợp đồng thuê.
- Quản lý thành viên và quyền hạn trên đất.
- Chuyển nhượng hợp đồng thuê hoặc quyền sở hữu.
- Xem thông tin, lịch sử giao dịch và thời hạn sử dụng đất.
- Tương tác với hệ thống thông qua GUI và command.

Plugin phải được phát triển theo hướng **extensible framework** (framework có khả năng mở rộng).

Quản trị viên có thể thay đổi gần như toàn bộ hành vi và giao diện bằng cấu hình mà không cần chỉnh sửa mã Java.

Nhà phát triển plugin khác có thể tích hợp ValoriaLand thông qua Public API, Custom Events và PlaceholderAPI.

## 1.2. Nguyên tắc thiết kế

| Thành phần | Vai trò |
|---|---|
| Configuration | Điều khiển hành vi và quy tắc |
| Localization | Điều khiển ngôn ngữ |
| Message Engine | Quản lý thông báo |
| GUI Engine | Quản lý giao diện |
| Land Type System | Định nghĩa các loại đất |
| Rule Engine | Kiểm tra điều kiện nghiệp vụ |
| Public API | Tích hợp với plugin khác |
| Event System | Phát sự kiện khi nghiệp vụ xảy ra |
| PlaceholderAPI | Cung cấp dữ liệu động |
| Integration System | Kết nối plugin bên ngoài |
| Extension System | Hỗ trợ addon mở rộng |

**Nguyên tắc bắt buộc:**

1. Không hardcode các quy tắc nghiệp vụ có thể cấu hình.
2. Không hardcode nội dung thông báo cho người chơi.
3. Không hardcode layout GUI.
4. Không hardcode loại đất.
5. Không để GUI trực tiếp xử lý nghiệp vụ.
6. Không thực hiện truy vấn database đồng bộ trên main thread.
7. Không sử dụng Player Name làm định danh chính.
8. Không cho phép YAML thực thi mã Java, JavaScript hoặc shell tùy ý.
9. Tất cả thao tác kinh tế và dữ liệu phải có cơ chế chống giao dịch trùng lặp.
10. API phải được thiết kế ngay từ đầu, không phải bổ sung vào cuối dự án.

---

# 2. NGHIỆP VỤ QUẢN LÝ ĐẤT

## 2.1. Hai hình thức sử dụng đất

ValoriaLand hỗ trợ đồng thời hai hình thức.

### A. Rental – Thuê đất

Người chơi trả tiền để sử dụng đất trong một khoảng thời gian xác định.

Các chức năng:

- Thuê đất.
- Gia hạn.
- Thanh toán tiền thuê.
- Thanh toán tiền đặt cọc.
- Xem thời hạn còn lại.
- Chuyển nhượng hợp đồng thuê.
- Trả đất trước hạn nếu được cho phép.
- Tự động gia hạn nếu được bật.
- Nhận thông báo trước khi hết hạn.

Thông tin hợp đồng:

- Contract ID.
- Land ID.
- Tenant UUID.
- Start time.
- Expiration time.
- Rental price.
- Deposit.
- Renewal settings.
- Contract status.

### B. Ownership – Mua đất

Người chơi thanh toán một lần để sở hữu đất vĩnh viễn.

Các chức năng:

- Mua đất.
- Chuyển nhượng quyền sở hữu.
- Quản lý thành viên.
- Xem lịch sử mua bán.
- Bán hoặc chuyển quyền sở hữu theo chính sách server.
- Quản lý quyền sử dụng đất.

Thông tin sở hữu:

- Ownership ID.
- Land ID.
- Owner UUID.
- Purchase price.
- Purchased timestamp.
- Ownership status.

### Quy tắc quan trọng

- Một lô đất chỉ có tối đa một quyền sử dụng chính đang hoạt động.
- Không cho phép thuê và mua cùng một lô đất tại cùng thời điểm.
- Đất đã bán không thể tiếp tục được thuê.
- Đất đang thuê không thể bán cho người khác.
- Các giao dịch phải được kiểm tra lại trạng thái đất trước khi thanh toán.
- Quyền sử dụng đất và trạng thái hợp đồng phải được quản lý riêng biệt.

## 2.2. Trạng thái đất

Đề xuất enum:

```java
public enum LandStatus {
    AVAILABLE,
    RENTED,
    OWNED,
    EXPIRED_LOCKED,
    DISABLED,
    MAINTENANCE
}
```

Ý nghĩa:

| Status | Ý nghĩa |
|---|---|
| AVAILABLE | Đất đang mở cho thuê hoặc bán |
| RENTED | Đất đang có người thuê |
| OWNED | Đất đã có chủ sở hữu |
| EXPIRED_LOCKED | Hợp đồng hết hạn, đất đang khóa |
| DISABLED | Đất bị vô hiệu hóa |
| MAINTENANCE | Đất đang bảo trì |

## 2.3. Trạng thái hợp đồng thuê

```java
public enum RentalStatus {
    PENDING,
    ACTIVE,
    EXPIRED,
    TRANSFERRED,
    RETURNED,
    CANCELLED
}
```

## 2.4. Hết hạn hợp đồng thuê

Chế độ mặc định: `LOCK`.

Khi hợp đồng hết hạn:

1. Chuyển RentalStatus thành `EXPIRED`.
2. Thu hồi quyền xây dựng của người thuê.
3. Thu hồi quyền của thành viên được người thuê thêm.
4. Giữ nguyên WorldGuard protection.
5. Giữ nguyên toàn bộ công trình và vật phẩm.
6. Chuyển LandStatus thành `EXPIRED_LOCKED`.
7. Không tự động cho người khác thuê lại.
8. Gửi thông báo cho người thuê và quản trị viên.
9. Yêu cầu quản trị viên kiểm tra và chủ động giải phóng đất.

Các chế độ có thể mở rộng trong tương lai:

- `LOCK`: Khóa quyền sử dụng.
- `RESET`: Đặt lại đất theo cơ chế được cấu hình.
- `ADMIN_REVIEW`: Chuyển sang trạng thái chờ quản trị viên xử lý.

Không được tự ý xóa công trình của người chơi khi chưa có chính sách rõ ràng và cơ chế xác nhận.

---

# 3. GEOMETRY SYSTEM – HỆ THỐNG HÌNH DẠNG ĐẤT

Hỗ trợ hai dạng vùng đất.

## 3.1. Rectangle

Vùng đất hình chữ nhật được xác định bởi hai góc đối diện.

Dữ liệu:

- World UUID hoặc World Name.
- Minimum X.
- Maximum X.
- Minimum Z.
- Maximum Z.
- Minimum Y.
- Maximum Y.

## 3.2. Polygon

Vùng đất đa giác được xác định bởi danh sách các đỉnh.

Ví dụ:

```yaml
geometry:
  type: POLYGON
  world: world
  min-y: 60
  max-y: 120
  vertices:
    - x: 100
      z: 100
    - x: 150
      z: 110
    - x: 140
      z: 160
    - x: 90
      z: 150
```

Yêu cầu:

- Các đỉnh được lưu theo thứ tự.
- Không cho phép đa giác tự cắt.
- Không cho phép cạnh có độ dài bằng 0.
- Kiểm tra vùng giao nhau giữa các lô đất.
- Tính diện tích bằng công thức Shoelace.
- Kiểm tra điểm nằm trong đa giác.
- Hỗ trợ vùng có tọa độ Y giới hạn.

## 3.3. WorldEdit Integration

Cho phép quản trị viên:

1. Dùng WorldEdit chọn khu vực.
2. Chọn Rectangle hoặc Polygon.
3. Tạo lô đất từ vùng đã chọn.
4. Chỉnh sửa ranh giới.
5. Kiểm tra diện tích.
6. Kiểm tra xung đột với đất hiện có.

WorldEdit là dependency tùy chọn hoặc soft dependency.

---

# 4. LAND TYPE SYSTEM – HỆ THỐNG LOẠI ĐẤT

Loại đất phải được định nghĩa bằng YAML.

Không yêu cầu chỉnh sửa Java khi thêm một loại đất mới.

Các loại mặc định:

- Residential – Đất ở.
- Business – Đất kinh doanh.
- Farming – Đất nông nghiệp.
- Industrial – Đất công nghiệp.

Ví dụ file `land-types/business.yml`:

```yaml
id: business

display:
  name: "<gold>Đất kinh doanh"
  description:
    - "<gray>Đất dành cho hoạt động kinh doanh."
  icon: GOLD_INGOT

settings:
  enabled: true

rental:
  enabled: true
  default-price: 1500
  default-duration-days: 30
  deposit: 500
  min-duration-days: 7
  max-duration-days: 365

ownership:
  enabled: true
  price: 50000

limits:
  max-area: 2500
  max-members: 10
  max-per-player: 3

permissions:
  build: true
  break: true
  place: true
  interact: true
  container: true
  pvp: false
  explosions: false

gui:
  material: GOLD_INGOT
  slot: 12
  custom-model-data: 0

features:
  allow-transfer: true
  allow-renewal: true
  allow-sublease: false
```

Các giá trị trong file này là mặc định. Quyền và chính sách thực tế phải được kiểm tra thêm qua cấu hình server và Rule Engine.

---

# 5. CONFIGURATION SYSTEM – HỆ THỐNG CẤU HÌNH

Đây là một trong những thành phần quan trọng nhất của ValoriaLand.

Quản trị viên phải có khả năng điều chỉnh gần như toàn bộ hành vi plugin bằng YAML.

## 5.1. Cấu trúc thư mục

```text
plugins/
└── ValoriaLand/
    ├── config.yml
    ├── database.yml
    │
    ├── settings/
    │   ├── general.yml
    │   ├── rental.yml
    │   ├── ownership.yml
    │   ├── transfer.yml
    │   ├── protection.yml
    │   ├── geometry.yml
    │   ├── economy.yml
    │   ├── limits.yml
    │   ├── permissions.yml
    │   └── notifications.yml
    │
    ├── land-types/
    │   ├── residential.yml
    │   ├── business.yml
    │   ├── farming.yml
    │   └── industrial.yml
    │
    ├── gui/
    │   ├── main.yml
    │   ├── browse.yml
    │   ├── land-detail.yml
    │   ├── rental.yml
    │   ├── ownership.yml
    │   ├── transfer.yml
    │   ├── members.yml
    │   └── confirmation.yml
    │
    ├── messages/
    │   ├── vi_VN.yml
    │   ├── en_US.yml
    │   └── custom/
    │       └── server.yml
    │
    ├── integrations/
    │   ├── vault.yml
    │   ├── worldguard.yml
    │   ├── worldedit.yml
    │   ├── luckperms.yml
    │   └── placeholderapi.yml
    │
    └── cache/
        └── README.txt
```

## 5.2. Main Configuration

Ví dụ `config.yml`:

```yaml
config-version: 1

plugin:
  debug: false
  language: vi_VN

language:
  default: vi_VN
  player-selectable: true
  fallback: en_US

modules:
  rental: true
  ownership: true
  transfer: true
  gui: true
  placeholderapi: true

database:
  type: SQLITE

integrations:
  vault: true
  worldguard: true
  worldedit: true
  luckperms: true
  placeholderapi: true

performance:
  async-database: true
  cache-enabled: true
  cache-expire-seconds: 300
```

## 5.3. Module Configuration

Mỗi module có cấu hình riêng.

Ví dụ `settings/rental.yml`:

```yaml
enabled: true

duration:
  min-days: 7
  max-days: 365
  default-days: 30

renewal:
  enabled: true
  allow-before-expiration: true
  allow-after-expiration: false

expiration:
  mode: LOCK
  preserve-buildings: true
  revoke-member-permissions: true

notifications:
  enabled: true
  before-expiration:
    - 7
    - 3
    - 1

transfer:
  enabled: true
  require-recipient-acceptance: true
  inherit-remaining-duration: true
  transfer-deposit: true
  cooldown-seconds: 60

limits:
  max-rentals-per-player: 3
```

## 5.4. Config Reload

Lệnh:

```text
/landadmin reload
```

Yêu cầu:

- Reload từng module.
- Kiểm tra YAML hợp lệ.
- Kiểm tra Material.
- Kiểm tra slot GUI.
- Kiểm tra giá trị âm hoặc không hợp lệ.
- Kiểm tra cấu hình phụ thuộc.
- Chỉ áp dụng khi toàn bộ cấu hình liên quan hợp lệ.
- Không làm mất dữ liệu.
- Không ảnh hưởng hợp đồng đang hoạt động.
- Không tự ý thay đổi database schema.
- Có thể reload riêng từng module.

Sử dụng cơ chế cấu hình theo snapshot:

1. Đọc cấu hình mới.
2. Parse thành cấu trúc dữ liệu mới.
3. Validate.
4. Nếu hợp lệ, thay thế runtime configuration.
5. Nếu lỗi, giữ nguyên cấu hình đang chạy và báo lỗi cụ thể.

---

# 6. LOCALIZATION SYSTEM – HỖ TRỢ TIẾNG VIỆT VÀ TIẾNG ANH

**Đây là yêu cầu bắt buộc từ phiên bản đầu tiên.**

ValoriaLand phải hỗ trợ đầy đủ hai ngôn ngữ:

- `vi_VN`: Vietnamese.
- `en_US`: English.

Không chỉ dịch message, mà phải dịch toàn bộ giao diện và nội dung hiển thị cho người chơi.

## 6.1. Nguyên tắc đa ngôn ngữ

- Tiếng Việt là ngôn ngữ mặc định.
- Tiếng Anh được hỗ trợ đầy đủ ngay khi phát hành.
- Người chơi có thể chọn ngôn ngữ riêng nếu được bật.
- Quản trị viên có thể ép toàn server dùng một ngôn ngữ.
- Có fallback language khi thiếu key.
- Không để key chưa dịch xuất hiện trực tiếp trên giao diện.
- Nội dung tùy chỉnh của server có thể ghi đè bản dịch mặc định.

## 6.2. Cấu trúc file

```text
messages/
├── vi_VN.yml
├── en_US.yml
└── custom/
    └── server.yml
```

## 6.3. Ví dụ bản dịch tiếng Việt

`messages/vi_VN.yml`

```yaml
prefix: "<gradient:#55FF55:#00AA00>[ValoriaLand]</gradient>"

general:
  no-permission: "{prefix} <red>Bạn không có quyền sử dụng lệnh này."
  player-only: "{prefix} <red>Lệnh này chỉ dành cho người chơi."
  player-not-found: "{prefix} <red>Không tìm thấy người chơi."
  invalid-number: "{prefix} <red>Giá trị không hợp lệ."
  reload-success: "{prefix} <green>Đã tải lại cấu hình thành công."
  reload-failed: "{prefix} <red>Tải lại cấu hình thất bại."

land:
  not-found: "{prefix} <red>Không tìm thấy khu đất."
  unavailable: "{prefix} <red>Khu đất này hiện không khả dụng."
  already-owned: "{prefix} <red>Khu đất đã có chủ sở hữu."
  already-rented: "{prefix} <red>Khu đất đang được thuê."
  info:
    name: "<yellow>Tên đất: <white>{land_name}"
    type: "<yellow>Loại đất: <white>{land_type}"
    area: "<yellow>Diện tích: <white>{land_area}"

rental:
  success: "{prefix} <green>Bạn đã thuê thành công <yellow>{land_name}"
  failed: "{prefix} <red>Không thể thuê khu đất này."
  expired: "{prefix} <red>Hợp đồng thuê đất của bạn đã hết hạn."
  renewed: "{prefix} <green>Gia hạn hợp đồng thành công."
  remaining: "{prefix} <yellow>Thời gian còn lại: <white>{remaining_time}"

ownership:
  purchase-success: "{prefix} <green>Bạn đã mua thành công <yellow>{land_name}"
  purchase-failed: "{prefix} <red>Không thể mua khu đất này."

transfer:
  sent: "{prefix} <green>Đã gửi yêu cầu chuyển nhượng."
  accepted: "{prefix} <green>Bạn đã chấp nhận chuyển nhượng."
  rejected: "{prefix} <red>Yêu cầu chuyển nhượng bị từ chối."

gui:
  previous-page: "<yellow>Trang trước"
  next-page: "<yellow>Trang tiếp theo"
  close: "<red>Đóng"
  confirm: "<green>Xác nhận"
  cancel: "<red>Hủy"
```

## 6.4. Ví dụ bản dịch tiếng Anh

`messages/en_US.yml`

```yaml
prefix: "<gradient:#55FF55:#00AA00>[ValoriaLand]</gradient>"

general:
  no-permission: "{prefix} <red>You do not have permission to use this command."
  player-only: "{prefix} <red>This command can only be used by players."
  player-not-found: "{prefix} <red>Player not found."
  invalid-number: "{prefix} <red>Invalid value."
  reload-success: "{prefix} <green>Configuration reloaded successfully."
  reload-failed: "{prefix} <red>Failed to reload configuration."

land:
  not-found: "{prefix} <red>Land not found."
  unavailable: "{prefix} <red>This land is currently unavailable."
  already-owned: "{prefix} <red>This land already has an owner."
  already-rented: "{prefix} <red>This land is currently rented."
  info:
    name: "<yellow>Land name: <white>{land_name}"
    type: "<yellow>Land type: <white>{land_type}"
    area: "<yellow>Land area: <white>{land_area}"

rental:
  success: "{prefix} <green>You have successfully rented <yellow>{land_name}"
  failed: "{prefix} <red>Unable to rent this land."
  expired: "{prefix} <red>Your rental contract has expired."
  renewed: "{prefix} <green>Your rental contract has been renewed."
  remaining: "{prefix} <yellow>Remaining time: <white>{remaining_time}"

ownership:
  purchase-success: "{prefix} <green>You have successfully purchased <yellow>{land_name}"
  purchase-failed: "{prefix} <red>Unable to purchase this land."

transfer:
  sent: "{prefix} <green>Transfer request sent."
  accepted: "{prefix} <green>You accepted the transfer."
  rejected: "{prefix} <red>The transfer request was rejected."

gui:
  previous-page: "<yellow>Previous page"
  next-page: "<yellow>Next page"
  close: "<red>Close"
  confirm: "<green>Confirm"
  cancel: "<red>Cancel"
```

## 6.5. Language Selection

Cho phép người chơi chọn ngôn ngữ:

```text
/land language
/land language vi_VN
/land language en_US
```

Cấu hình:

```yaml
language:
  default: vi_VN
  fallback: en_US

  player-selectable: true

  supported:
    - vi_VN
    - en_US

  selection:
    persist-player-preference: true
```

Thứ tự ưu tiên ngôn ngữ:

1. Ngôn ngữ được người chơi lựa chọn.
2. Ngôn ngữ server nếu server ép ngôn ngữ.
3. Ngôn ngữ mặc định trong config.
4. Ngôn ngữ fallback.

Nếu server bật chế độ khóa ngôn ngữ, lựa chọn riêng của người chơi không được áp dụng.

## 6.6. Custom Translation Override

Cho phép server tự chỉnh sửa bản dịch mà không phải thay file mặc định.

Ví dụ:

```yaml
# messages/custom/server.yml

rental:
  success: "{prefix} <green>Chúc mừng! Bạn đã sở hữu quyền sử dụng khu đất <yellow>{land_name}"
```

Thứ tự ưu tiên:

1. `custom/server.yml`.
2. File ngôn ngữ tương ứng.
3. File fallback.
4. Thông báo mặc định an toàn.

## 6.7. Message Engine

Phát triển riêng:

```text
message/
├── MessageService.java
├── LanguageManager.java
├── TranslationProvider.java
├── MessageFormatter.java
├── PlaceholderResolver.java
└── MessageChannel.java
```

Yêu cầu:

- Hỗ trợ MiniMessage.
- Hỗ trợ Hex Color.
- Hỗ trợ Gradient.
- Hỗ trợ Hover và Click Event.
- Hỗ trợ Chat.
- Hỗ trợ ActionBar.
- Hỗ trợ Title và Subtitle.
- Hỗ trợ nhiều dòng.
- Hỗ trợ placeholder động.
- Hỗ trợ fallback translation.
- Không truy xuất file YAML liên tục khi gửi message.
- Cache bản dịch đã parse.
- Kiểm tra placeholder chưa được khai báo.

Ví dụ sử dụng:

```java
messageService.send(
    player,
    "rental.success",
    placeholders
);
```

Không được viết:

```java
player.sendMessage(
    plugin.getConfig().getString("messages.success")
);
```

Toàn bộ message phải đi qua MessageService.

---

# 7. GUI ENGINE – HỆ THỐNG GIAO DIỆN

GUI phải tùy chỉnh được bằng YAML.

## 7.1. Các GUI mặc định

- Main Menu.
- Browse Lands.
- Land Details.
- Rent Land.
- Purchase Land.
- Rental Management.
- Ownership Management.
- Transfer Menu.
- Member Management.
- Confirmation Menu.
- Language Selection.

## 7.2. Ví dụ GUI

`gui/browse.yml`

```yaml
enabled: true

title: "<dark_green>Land Marketplace"
size: 54

pagination:
  enabled: true
  previous-slot: 45
  next-slot: 53

items:
  available-land:
    material: GRASS_BLOCK
    slot: AUTO

    name: "<green>{land_name}"

    lore:
      - "<gray>Land ID: <white>{land_id}"
      - "<gray>Type: <white>{land_type}"
      - "<gray>Area: <white>{land_area}"
      - ""
      - "<yellow>Rental price: {rent_price}"
      - "<gold>Purchase price: {sale_price}"
      - ""
      - "<green>Click to view details"

    actions:
      - type: OPEN_MENU
        menu: land-detail
        arguments:
          land-id: "{land_id}"

  previous-page:
    material: ARROW
    slot: 45
    name: "<yellow>Previous Page"
    actions:
      - type: PREVIOUS_PAGE

  next-page:
    material: ARROW
    slot: 53
    name: "<yellow>Next Page"
    actions:
      - type: NEXT_PAGE
```

GUI phải hỗ trợ:

- Custom title.
- Inventory size.
- Custom slot.
- Custom material.
- Custom Model Data.
- Display name.
- Lore.
- Enchantment.
- Hide attributes.
- Pagination.
- Conditional visibility.
- Dynamic placeholders.
- Click actions.
- Permission conditions.
- Language-aware content.

## 7.3. GUI Actions

Chỉ cho phép các action an toàn được định nghĩa sẵn:

```text
OPEN_MENU
CLOSE_MENU
NEXT_PAGE
PREVIOUS_PAGE
RENT_LAND
RENEW_RENTAL
PURCHASE_LAND
TRANSFER_LAND
ACCEPT_TRANSFER
REJECT_TRANSFER
ADD_MEMBER
REMOVE_MEMBER
OPEN_CONFIRMATION
SEND_MESSAGE
PLAY_SOUND
RUN_ALLOWED_COMMAND
SELECT_LANGUAGE
```

Không hỗ trợ:

- Thực thi Java tùy ý.
- Thực thi JavaScript tùy ý.
- Shell command tùy ý.
- Reflection.
- Arbitrary class loading.

`RUN_ALLOWED_COMMAND` phải có danh sách lệnh được cho phép và kiểm soát quyền thực thi.

---

# 8. RULE ENGINE – HỆ THỐNG QUY TẮC

Mục tiêu là cho phép server thay đổi điều kiện nghiệp vụ mà không phải sửa Java.

Ví dụ:

- Người chơi phải có ít nhất một số tiền nhất định.
- Người chơi phải đạt cấp độ.
- Người chơi bị giới hạn số lô đất.
- Người chơi không thể thuê đất nếu đang có hợp đồng vi phạm.
- Người chơi cần có permission cụ thể.
- Loại đất yêu cầu điều kiện riêng.

Ví dụ YAML:

```yaml
rules:
  rental:
    conditions:
      - type: PLAYER_PERMISSION
        value: "valorialand.rent"

      - type: MAX_RENTALS
        value: 3

      - type: MIN_BALANCE
        value: 1500

  ownership:
    conditions:
      - type: PLAYER_PERMISSION
        value: "valorialand.buy"

      - type: MAX_OWNED_LANDS
        value: 2
```

Rule Engine sử dụng registry các điều kiện đã được Java đăng ký.

Cho phép addon đăng ký condition mới thông qua Public API.

Không cho phép cấu hình tự gọi code bên ngoài.

---

# 9. ECONOMY SYSTEM – HỆ THỐNG KINH TẾ

Tích hợp Vault Economy.

Các nghiệp vụ:

- Thanh toán tiền thuê.
- Thanh toán tiền mua đất.
- Thanh toán tiền đặt cọc.
- Thanh toán tiền gia hạn.
- Thanh toán phí chuyển nhượng.
- Hoàn tiền.
- Hoàn cọc.
- Phí quản lý đất nếu được bật.

Cấu hình:

```yaml
economy:
  enabled: true

  currency:
    display-name: "Vàng"
    symbol: "G"

  rental:
    enabled: true

  ownership:
    enabled: true

  deposit:
    enabled: true

  transfer:
    fee-enabled: true
    fee: 500

  refund:
    enabled: true
```

## 9.1. Transaction Safety

Vault và Database không thể tham gia chung một transaction nguyên tử.

Vì vậy cần xây dựng Transaction Manager.

Mỗi giao dịch phải có:

- Transaction ID.
- Idempotency Key.
- Player UUID.
- Land ID.
- Transaction Type.
- Amount.
- Transaction Status.
- Created Timestamp.
- Completed Timestamp.
- Failure Reason.

Trạng thái:

```java
public enum TransactionStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED,
    REFUND_PENDING,
    REFUNDED
}
```

Yêu cầu:

- Không trừ tiền hai lần.
- Không tạo hợp đồng hai lần.
- Có cơ chế xử lý khi server crash.
- Có cơ chế đối soát giao dịch.
- Có cơ chế hoàn tiền khi cần.
- Có transaction journal lưu trạng thái bền vững.
- Có idempotency key cho mọi giao dịch.
- Không cho phép hai người cùng thuê một lô đất do race condition.

Cần thiết kế quy trình phục hồi giao dịch khi plugin khởi động lại.

---

# 10. TRANSFER SYSTEM – CHUYỂN NHƯỢNG

Hỗ trợ chuyển nhượng cả hợp đồng thuê và quyền sở hữu.

## 10.1. Rental Transfer

Quy trình:

1. Người thuê gửi yêu cầu chuyển nhượng.
2. Người nhận nhận thông báo.
3. Người nhận chấp nhận hoặc từ chối.
4. Kiểm tra điều kiện.
5. Kiểm tra hợp đồng còn hiệu lực.
6. Kiểm tra chính sách tiền đặt cọc.
7. Chuyển quyền thuê.
8. Cập nhật quyền thành viên.
9. Ghi lịch sử giao dịch.
10. Phát sự kiện.

Cấu hình:

```yaml
transfer:
  rental:
    enabled: true
    require-acceptance: true
    inherit-remaining-duration: true
    transfer-deposit: true
    expiration-inheritance: true
```

## 10.2. Ownership Transfer

Quy trình:

1. Chủ sở hữu tạo yêu cầu.
2. Người nhận xác nhận.
3. Kiểm tra điều kiện.
4. Thanh toán phí nếu có.
5. Thay đổi chủ sở hữu.
6. Cập nhật quyền.
7. Lưu lịch sử.
8. Phát sự kiện.

## 10.3. Transfer State

```java
public enum TransferStatus {
    PENDING,
    ACCEPTED,
    COMPLETED,
    REJECTED,
    CANCELLED,
    EXPIRED
}
```

Yêu cầu:

- Có thời hạn yêu cầu.
- Có cooldown.
- Chống chuyển nhượng đồng thời.
- Không chuyển nhượng hợp đồng đã hết hạn.
- Không chuyển nhượng đất đang bảo trì.
- Không chuyển nhượng nếu chính sách loại đất cấm.
- Ghi đầy đủ lịch sử.

---

# 11. PERMISSION & PROTECTION SYSTEM

Tích hợp WorldGuard.

Các quyền cơ bản:

```java
public enum LandPermission {
    BUILD,
    BREAK,
    PLACE,
    INTERACT,
    CONTAINER,
    DOOR,
    SWITCH,
    ENTITY_INTERACT,
    PVP
}
```

Các nhóm quyền:

- Owner.
- Tenant.
- Member.
- Visitor.
- Admin.

Member role có thể tùy chỉnh.

Ví dụ:

```yaml
roles:
  trusted:
    display-name: "Trusted"
    permissions:
      build: true
      break: true
      interact: true
      container: true

  visitor:
    display-name: "Visitor"
    permissions:
      build: false
      break: false
      interact: true
      container: false
```

Yêu cầu:

- Đồng bộ quyền với WorldGuard.
- Thu hồi quyền khi hết hạn thuê.
- Không xóa protection khi hết hạn.
- Hỗ trợ quyền riêng từng thành viên.
- Có permission bypass dành cho quản trị viên.
- Có cơ chế phát hiện region bị chỉnh sửa bên ngoài.
- Có reconciliation để đồng bộ lại region và database.

WorldGuard là lớp bảo vệ thế giới; database ValoriaLand là nguồn dữ liệu nghiệp vụ chính.

---

# 12. MEMBER MANAGEMENT

Người thuê hoặc chủ sở hữu có thể quản lý thành viên.

Chức năng:

- Thêm thành viên.
- Xóa thành viên.
- Xem danh sách thành viên.
- Chỉnh sửa role.
- Chỉnh sửa quyền riêng.
- Giới hạn số lượng thành viên.
- Kiểm tra người chơi có quyền quản lý hay không.

Commands:

```text
/land add <player>
/land remove <player>
/land trust <player>
/land untrust <player>
/land members
/land role <player> <role>
```

Không sử dụng Player Name làm khóa chính. Lưu UUID và chỉ dùng tên để hiển thị.

---

# 13. PUBLIC API – HỆ THỐNG API CHO PLUGIN KHÁC

ValoriaLand phải cung cấp Public API độc lập.

Package:

```text
vn.valoria.land.api
```

Các API chính:

```text
LandAPI
RentalAPI
OwnershipAPI
TransferAPI
PermissionAPI
EconomyAPI
TransactionAPI
LandTypeAPI
```

## 13.1. API Example

Lấy đất:

```java
ValoriaLandAPI api = ValoriaLandProvider.get();

LandAPI landAPI = api.getLandAPI();

Optional<Land> land = landAPI.getLand("market_001");
```

Kiểm tra quyền:

```java
boolean canBuild = api.getPermissionAPI().hasPermission(
    player.getUniqueId(),
    location,
    LandPermission.BUILD
);
```

Lấy danh sách đất của người chơi:

```java
List<Land> lands = api.getLandAPI()
    .getPlayerLands(player.getUniqueId());
```

Thuê đất:

```java
CompletableFuture<RentalResult> future =
    api.getRentalAPI().rent(
        player.getUniqueId(),
        "residential_001"
    );
```

## 13.2. API Requirements

- API phải có tài liệu.
- Có semantic versioning.
- Có compatibility policy.
- Không công khai internal repository.
- Không cho addon sửa trực tiếp database.
- Model ưu tiên immutable.
- Các thao tác database/economy trả về CompletableFuture.
- Ghi rõ thread contract của từng method.
- Không yêu cầu addon truy cập class nội bộ.

## 13.3. API Packaging

Sử dụng Gradle multi-module:

```text
ValoriaLand/
├── valorialand-api/
├── valorialand-core/
├── valorialand-integrations/
├── valorialand-test/
├── docs/
└── build.gradle
```

Addon chỉ phụ thuộc vào `valorialand-api`.

API được cung cấp qua Bukkit ServicesManager hoặc một Provider ổn định.

Không đóng gói trùng API classes vào addon JAR.

---

# 14. CUSTOM EVENT SYSTEM

Cung cấp Bukkit Custom Events.

## 14.1. Pre Events

Các sự kiện có thể hủy:

```text
PreLandCreateEvent
PreLandDeleteEvent
PreLandRentEvent
PreLandRenewEvent
PreLandPurchaseEvent
PreLandTransferEvent
PreLandPermissionChangeEvent
```

## 14.2. Post Events

Các sự kiện sau khi nghiệp vụ hoàn tất:

```text
LandCreateEvent
LandDeleteEvent
LandRentEvent
LandRenewEvent
LandPurchaseEvent
LandExpireEvent
LandTransferEvent
LandPermissionChangeEvent
```

Ví dụ:

```java
@EventHandler
public void onLandRent(LandRentEvent event) {
    Player player = event.getPlayer();

    player.sendMessage(
        "Chúc mừng bạn đã thuê đất!"
    );
}
```

Yêu cầu:

- Pre Event hỗ trợ cancel.
- Post Event chỉ phát sau khi nghiệp vụ thành công.
- Không phát sự kiện thành công trước khi database commit.
- Quy định rõ thread chạy event.
- Cancellable Bukkit Event phải được xử lý trên main thread.
- Không gọi Bukkit API không an toàn từ database worker thread.

---

# 15. PLACEHOLDERAPI INTEGRATION

Tích hợp PlaceholderAPI bằng expansion riêng.

Identifier:

```text
%valorialand_...%
```

## 15.1. Land Placeholders

```text
%valorialand_land_id%
%valorialand_land_name%
%valorialand_land_type%
%valorialand_land_status%
%valorialand_land_area%
%valorialand_land_world%
%valorialand_land_owner%
%valorialand_land_tenant%
```

Dữ liệu phụ thuộc vào vị trí người chơi hoặc ngữ cảnh được xác định.

## 15.2. Player Placeholders

```text
%valorialand_player_total%
%valorialand_player_rented%
%valorialand_player_owned%
%valorialand_player_memberships%
%valorialand_player_next_expiry%
```

## 15.3. Contract Placeholders

```text
%valorialand_rental_price%
%valorialand_sale_price%
%valorialand_rental_expires%
%valorialand_rental_remaining%
%valorialand_rental_status%
```

## 15.4. Server Placeholders

```text
%valorialand_server_total%
%valorialand_server_available%
%valorialand_server_rented%
%valorialand_server_owned%
%valorialand_server_expired%
```

## 15.5. Placeholder Requirements

- Cache dữ liệu.
- Có cơ chế invalidate cache.
- Không query database liên tục khi TAB hoặc scoreboard cập nhật.
- Có giá trị fallback khi không có dữ liệu.
- Không làm treo main thread.
- Hỗ trợ placeholder trong GUI.
- Hỗ trợ placeholder trong messages.
- Có tài liệu đầy đủ.

Có thể bổ sung parameterized placeholders trong tương lai, nhưng không cho phép truy vấn database tùy ý thông qua placeholder.

---

# 16. DATABASE SYSTEM

Hỗ trợ:

- SQLite: mặc định.
- MySQL: tùy chọn.

Có thể bổ sung MariaDB tương thích MySQL sau khi kiểm thử.

## 16.1. Các bảng chính

### `lands`

Lưu thông tin lô đất.

### `land_geometry`

Lưu hình dạng và tọa độ đất.

### `rentals`

Lưu hợp đồng thuê.

### `ownerships`

Lưu quyền sở hữu.

### `land_active_contracts`

Quản lý quyền sử dụng chính đang hoạt động.

Dùng `land_id` làm PRIMARY KEY để đảm bảo mỗi lô đất chỉ có một hợp đồng hoặc quyền sở hữu active.

### `land_members`

Lưu thành viên và quyền hạn.

### `land_transfers`

Lưu yêu cầu chuyển nhượng.

### `transactions`

Lưu lịch sử giao dịch kinh tế.

### `land_history`

Lưu lịch sử thao tác.

## 16.2. Database Requirements

- UUID người chơi.
- Foreign keys.
- Index cho truy vấn thường xuyên.
- Migration có version.
- Backup.
- Transaction.
- Idempotency.
- Không query đồng bộ trên main thread.
- Connection pooling phù hợp.
- Prepared statements.
- Xử lý lỗi database.
- Tự động khôi phục trạng thái giao dịch khi khởi động.

## 16.3. Data Migration

Không được xóa hoặc thay đổi dữ liệu cũ một cách phá hủy khi nâng cấp plugin.

Mỗi phiên bản schema có migration riêng.

Ví dụ:

```text
migrations/
├── V001__create_core_tables.sql
├── V002__add_transfer_system.sql
├── V003__add_active_contracts.sql
└── V004__add_player_language.sql
```

---

# 17. COMMAND SYSTEM

## 17.1. Player Commands

```text
/land
/land help
/land browse
/land info <id>
/land rent <id>
/land renew <id>
/land buy <id>
/land abandon <id>
/land list
/land members
/land add <player>
/land remove <player>
/land trust <player>
/land untrust <player>
/land transfer <player>
/land language
```

## 17.2. Admin Commands

```text
/landadmin create <id>
/landadmin delete <id>
/landadmin edit <id>
/landadmin setprice <id> <price>
/landadmin setduration <id> <days>
/landadmin setdeposit <id> <amount>
/landadmin settype <id> <type>
/landadmin enable <id>
/landadmin disable <id>
/landadmin info <id>
/landadmin list
/landadmin reload
/landadmin force-expire <id>
/landadmin unlock <id>
/landadmin reset <id>
/landadmin transfer <id> <player>
```

## 17.3. Permission Nodes

```text
valorialand.use
valorialand.browse
valorialand.rent
valorialand.buy
valorialand.renew
valorialand.transfer
valorialand.manage
valorialand.admin
valorialand.bypass
valorialand.unlimited
valorialand.reload
```

Hỗ trợ permission theo từng tính năng.

Không chỉ dựa vào LuckPerms; plugin phải hoạt động với Bukkit Permission API và có thể tích hợp LuckPerms khi được cài đặt.

---

# 18. INTEGRATION SYSTEM

Các integration được tách thành adapter độc lập.

| Plugin | Chức năng |
|---|---|
| Vault | Thanh toán |
| WorldGuard | Bảo vệ vùng đất |
| WorldEdit | Chọn vùng |
| LuckPerms | Tích hợp permission |
| PlaceholderAPI | Placeholder |
| MiniMessage | Định dạng message |

Nguyên tắc:

- Dependency tùy chọn phải được kiểm tra trước khi khởi tạo.
- Không để thiếu một integration khiến toàn plugin không hoạt động nếu integration đó không bắt buộc.
- Mỗi integration có file cấu hình riêng.
- Có thể bật/tắt integration.
- Có thông báo rõ ràng trong console.
- Không truy cập trực tiếp implementation của plugin bên ngoài nếu API công khai đã đáp ứng nhu cầu.

---

# 19. EXTENSION SYSTEM – HỆ THỐNG ADDON

ValoriaLand phải cho phép plugin khác mở rộng chức năng.

Ví dụ addon trong tương lai:

- ValoriaLandTax: Thu thuế đất.
- ValoriaLandAuction: Đấu giá bất động sản.
- ValoriaLandBank: Ngân hàng đất.
- ValoriaLandBusiness: Quản lý doanh nghiệp.
- ValoriaLandRentShop: Cửa hàng cho thuê.
- ValoriaLandStatistics: Thống kê bất động sản.

Addon có thể:

- Đăng ký Land Type mới.
- Đăng ký Rule Condition mới.
- Đăng ký GUI Action mới.
- Lắng nghe Custom Event.
- Đăng ký service mới.
- Truy cập dữ liệu thông qua Public API.

Không cho addon truy cập trực tiếp database nội bộ.

---

# 20. SOURCE CODE ARCHITECTURE

Cấu trúc package đề xuất:

```text
vn.valoria.land/
│
├── ValoriaLand.java
│
├── api/
│   ├── ValoriaLandAPI.java
│   ├── provider/
│   ├── service/
│   ├── model/
│   ├── event/
│   └── builder/
│
├── core/
│   ├── land/
│   ├── rental/
│   ├── ownership/
│   ├── transfer/
│   ├── geometry/
│   ├── protection/
│   ├── permission/
│   ├── economy/
│   └── transaction/
│
├── configuration/
│   ├── ConfigManager.java
│   ├── ConfigRegistry.java
│   ├── ConfigValidator.java
│   ├── ConfigReloadService.java
│   └── ModuleConfig.java
│
├── localization/
│   ├── LanguageManager.java
│   ├── TranslationProvider.java
│   ├── MessageService.java
│   ├── MessageFormatter.java
│   └── PlaceholderResolver.java
│
├── gui/
│   ├── engine/
│   ├── action/
│   ├── condition/
│   ├── pagination/
│   └── menu/
│
├── rules/
│   ├── RuleEngine.java
│   ├── RuleRegistry.java
│   └── conditions/
│
├── placeholder/
│   ├── LandExpansion.java
│   └── PlaceholderRegistry.java
│
├── integration/
│   ├── vault/
│   ├── worldguard/
│   ├── worldedit/
│   ├── luckperms/
│   └── placeholderapi/
│
├── extension/
│   ├── ExtensionManager.java
│   ├── ServiceRegistry.java
│   └── HookManager.java
│
├── storage/
│   ├── database/
│   ├── repository/
│   ├── migration/
│   └── transaction/
│
├── command/
├── listener/
├── scheduler/
└── util/
```

Kiến trúc phải phân chia rõ:

- API layer.
- Core business layer.
- Storage layer.
- Integration layer.
- Presentation layer.
- Extension layer.

Không để command hoặc GUI thao tác trực tiếp repository.

---

# 21. PERFORMANCE & SECURITY

## Performance

- Database operation chạy async.
- Cache land data.
- Cache permission.
- Cache PlaceholderAPI.
- Không load toàn bộ dữ liệu không cần thiết.
- Pagination cho danh sách đất.
- Tối ưu truy vấn.
- Có scheduler xử lý hợp đồng hết hạn.
- Không kiểm tra hết hạn bằng vòng lặp truy vấn database liên tục.
- Có cơ chế batch operation khi phù hợp.

## Security

- Kiểm tra quyền trên server.
- Không tin dữ liệu gửi từ GUI.
- Kiểm tra trạng thái đất trước khi giao dịch.
- Chống race condition.
- Chống double transaction.
- Chống giả mạo UUID.
- Validate tất cả dữ liệu YAML.
- Không thực thi code từ cấu hình.
- Chống SQL injection.
- Kiểm tra quyền khi thao tác thành viên.
- Không cho phép người chơi tự chỉnh sửa region ngoài quyền hạn.

---

# 22. DEVELOPMENT ROADMAP

Triển khai theo từng giai đoạn. Mỗi giai đoạn phải có code chạy được và test.

## Phase 01 – Foundation

- Khởi tạo Gradle multi-module.
- Thiết lập Java và Paper API.
- Tạo plugin bootstrap.
- Tạo dependency manager.
- Tạo Config System.
- Tạo Language System với `vi_VN` và `en_US`.
- Tạo Message Service.
- Tạo Public API skeleton.
- Tạo Logging System.

**Kết quả:** Plugin khởi động được, load cấu hình và hỗ trợ hai ngôn ngữ.

## Phase 02 – Database

- SQLite.
- MySQL.
- Repository.
- Database migration.
- Connection pooling.
- Transaction Manager.
- Idempotency.
- Backup.

**Kết quả:** Hệ thống lưu trữ hoạt động ổn định.

## Phase 03 – Land Core

- Land model.
- Land repository.
- Rectangle geometry.
- Polygon geometry.
- Geometry validation.
- Area calculation.
- Overlap detection.
- Land Type System.

**Kết quả:** Quản trị viên tạo và quản lý được các lô đất.

## Phase 04 – Rental & Ownership

- Thuê đất.
- Gia hạn.
- Mua đất.
- Hợp đồng.
- Đặt cọc.
- Hết hạn.
- Lock protection.
- Transaction recovery.

**Kết quả:** Hoạt động thuê và mua đất hoàn chỉnh.

## Phase 05 – Protection & Permission

- WorldGuard adapter.
- Permission API.
- Member management.
- Role management.
- Region synchronization.
- Expiration permission revocation.

**Kết quả:** Đất được bảo vệ đúng theo quyền sử dụng.

## Phase 06 – Transfer

- Rental transfer.
- Ownership transfer.
- Acceptance flow.
- Expiration.
- Cooldown.
- Transfer fee.
- Transaction safety.

**Kết quả:** Chuyển nhượng an toàn.

## Phase 07 – GUI Engine

- YAML GUI loader.
- Menu renderer.
- Pagination.
- Conditions.
- Actions.
- Placeholder resolver.
- Language-aware GUI.

**Kết quả:** GUI có thể chỉnh sửa hoàn toàn bằng YAML.

## Phase 08 – Rule Engine

- Condition registry.
- Built-in conditions.
- Custom rule registration.
- Per-land-type rules.
- Per-player limits.

**Kết quả:** Server có thể tùy chỉnh điều kiện nghiệp vụ.

## Phase 09 – Public API & Events

- API service implementation.
- Provider.
- Custom Events.
- API documentation.
- Compatibility policy.
- Addon example.

**Kết quả:** Plugin khác có thể tích hợp ValoriaLand.

## Phase 10 – PlaceholderAPI & Integrations

- Placeholder expansion.
- Cache.
- Vault.
- WorldGuard.
- WorldEdit.
- LuckPerms.
- Optional dependency handling.

**Kết quả:** Hoàn thiện hệ sinh thái tích hợp.

## Phase 11 – Testing & Optimization

- Unit test.
- Integration test.
- Economy test.
- Database recovery test.
- Geometry test.
- Concurrency test.
- GUI test.
- Localization test.
- Performance test.

**Kết quả:** Bản release candidate.

## Phase 12 – Documentation & Release

- Hoàn thiện tài liệu.
- Hoàn thiện config mẫu.
- Hoàn thiện bản dịch.
- Hướng dẫn cài đặt.
- Hướng dẫn API.
- Changelog.
- Build release JAR.

**Kết quả:** ValoriaLand phiên bản phát hành đầu tiên.

---

# 23. TEST PLAN

Các trường hợp bắt buộc phải kiểm thử:

### Land

- Tạo Rectangle.
- Tạo Polygon.
- Polygon tự cắt.
- Hai vùng giao nhau.
- Sai world.
- Xóa đất đang thuê.
- Xóa đất đang sở hữu.

### Rental

- Thuê đất thành công.
- Không đủ tiền.
- Hai người thuê cùng lúc.
- Gia hạn.
- Hết hạn.
- Hết hạn khi server offline.
- Hết hạn nhưng giữ nguyên công trình.
- Thu hồi quyền thành viên.

### Ownership

- Mua đất.
- Không đủ tiền.
- Hai người mua cùng lúc.
- Chuyển quyền sở hữu.
- Kiểm tra trạng thái sau chuyển nhượng.

### Economy

- Vault mất kết nối.
- Database lỗi sau khi trừ tiền.
- Server crash trong giao dịch.
- Giao dịch bị gửi lại.
- Refund.
- Recovery.

### Localization

- Tiếng Việt đầy đủ.
- Tiếng Anh đầy đủ.
- Thiếu key.
- Thiếu file ngôn ngữ.
- Người chơi chọn ngôn ngữ riêng.
- Server ép ngôn ngữ.
- Custom override.
- Placeholder không tồn tại.

### GUI

- Mở menu.
- Pagination.
- Click action.
- Invalid slot.
- Invalid material.
- Missing translation.
- Invalid placeholder.
- Không thể thực hiện action khi không đủ quyền.

### API

- Addon lấy Land.
- Addon lấy Rental.
- Addon kiểm tra Permission.
- Addon lắng nghe Event.
- Addon đăng ký Rule.
- Addon tương thích với phiên bản API.

---

# 24. DOCUMENTATION REQUIREMENTS

Thư mục `docs/` cần có:

```text
docs/
├── ARCHITECTURE.md
├── DATABASE_SCHEMA.md
├── DEVELOPMENT_PLAN.md
├── CONFIGURATION_SYSTEM.md
├── LOCALIZATION_SYSTEM.md
├── MESSAGE_SYSTEM.md
├── GUI_ENGINE.md
├── CUSTOM_ACTIONS.md
├── RULE_ENGINE.md
├── PUBLIC_API.md
├── API_COMPATIBILITY.md
├── EVENT_REFERENCE.md
├── PLACEHOLDER_REFERENCE.md
├── EXTENSION_SYSTEM.md
├── INTEGRATION_GUIDE.md
├── COMMAND_REFERENCE.md
├── PERMISSION_REFERENCE.md
├── TEST_PLAN.md
├── INSTALLATION.md
└── CHANGELOG.md
```

Tất cả tài liệu hướng dẫn người quản trị phải có tiếng Việt và tiếng Anh nếu phù hợp.

Public API documentation cần có ví dụ Java.

---

# 25. DEFINITION OF DONE

Plugin chỉ được coi là hoàn thành khi đáp ứng các yêu cầu sau:

| Hạng mục | Tiêu chí |
|---|---|
| Rental | Thuê, gia hạn, hết hạn hoạt động |
| Ownership | Mua và sở hữu vĩnh viễn |
| Geometry | Rectangle và Polygon |
| Land Type | Thêm loại đất bằng YAML |
| Config | Không hardcode chính sách nghiệp vụ |
| Localization | Có đủ `vi_VN` và `en_US` |
| Messages | Không hardcode message |
| GUI | Tùy chỉnh bằng YAML |
| Rule Engine | Đăng ký điều kiện mở rộng |
| Economy | Transaction-safe |
| Protection | Tích hợp WorldGuard |
| Database | SQLite và MySQL |
| Transfer | Chuyển nhượng an toàn |
| API | Có Public API độc lập |
| Events | Có Pre/Post Events |
| PlaceholderAPI | Có tài liệu placeholder |
| Integration | Adapter độc lập |
| Reload | Validate trước khi áp dụng |
| Security | Có kiểm tra quyền và chống exploit |
| Testing | Có Unit và Integration Test |
| Documentation | Đầy đủ tài liệu triển khai |

---

# 26. HƯỚNG DẪN CHO AI CODING AGENT

Khi bắt đầu triển khai, AI Coding Agent phải tuân thủ các nguyên tắc sau:

1. Đọc toàn bộ tài liệu dự án trước khi viết code.
2. Kiểm tra môi trường hiện tại và phiên bản Java, Paper API, Gradle.
3. Không tự ý chọn phiên bản dependency chưa xác minh tương thích.
4. Tạo cấu trúc Gradle multi-module.
5. Thiết kế API, Configuration và Localization ngay từ đầu.
6. Không viết toàn bộ plugin trong một class.
7. Không tạo các method giả chỉ để project biên dịch.
8. Không để TODO thay thế chức năng cốt lõi.
9. Không bỏ qua kiểm thử.
10. Sau mỗi phase phải build và test.
11. Nếu phát hiện lỗi kiến trúc, phải sửa trước khi triển khai phase tiếp theo.
12. Mọi thay đổi database phải có migration.
13. Mọi message phải có bản dịch tiếng Việt và tiếng Anh.
14. Mọi GUI phải hỗ trợ localization.
15. Mọi tính năng mới phải được xem xét khả năng cấu hình và mở rộng API.
16. Không phá vỡ Public API mà không tăng phiên bản phù hợp.
17. Không tự ý thay đổi các quyết định nghiệp vụ đã chốt.

## Thứ tự ưu tiên triển khai

Ưu tiên chất lượng theo thứ tự:

1. Tính đúng đắn của nghiệp vụ.
2. An toàn dữ liệu và giao dịch.
3. Khả năng mở rộng.
4. Khả năng tùy chỉnh.
5. Hiệu năng.
6. Trải nghiệm người dùng.
7. Tài liệu.

Không hy sinh tính đúng đắn của database hoặc transaction để hoàn thành GUI nhanh hơn.

---

# 27. KẾT LUẬN

ValoriaLand được định hướng là một framework quản lý đất đai và bất động sản cho Minecraft.

Plugin có ba nhóm người dùng chính:

**Server Administrator**
- Cấu hình YAML.
- Tạo loại đất.
- Tùy chỉnh GUI.
- Tùy chỉnh message.
- Chọn ngôn ngữ.
- Điều chỉnh giá, thời hạn và chính sách.

**Server Developer**
- Sử dụng Public API.
- Lắng nghe Custom Events.
- Sử dụng PlaceholderAPI.
- Tích hợp với hệ thống kinh tế và gameplay riêng.

**Plugin Developer**
- Phát triển addon.
- Đăng ký Land Type.
- Đăng ký Rule Condition.
- Đăng ký GUI Action.
- Mở rộng tính năng mà không sửa core plugin.

**Yêu cầu phát hành:** Ngay từ phiên bản đầu tiên, ValoriaLand phải hỗ trợ hoàn chỉnh tiếng Việt và tiếng Anh. Không được xem tiếng Anh là tính năng bổ sung trong tương lai hoặc chỉ dịch một phần giao diện.

Mục tiêu cuối cùng là tạo ra một plugin có thể dùng lâu dài trong Valoria, có thể tùy chỉnh theo nhiều mô hình server khác nhau và có nền tảng đủ tốt để phát triển thêm các hệ thống bất động sản, kinh doanh, đấu giá và thuế đất sau này.