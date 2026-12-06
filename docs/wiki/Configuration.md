# Configuration

## English

Configuration files are generated under `plugins/ValoriaLand/`. `/landadmin reload` reloads validated configuration and messages.

### Pricing order

Prices resolve in this order:

1. Per-land override (`/landadmin setprice <id> <price> [rent|sale]`)
2. Land type: `rental.default-price` and `ownership.price` in `land-types/<type>.yml`
3. Global fallback: `pricing.global-rental-price` and `pricing.global-sale-price` in `config.yml`

Prices must be non-negative with at most two fractional digits. Global fallbacks default to `0`.

### WorldGuard flags

Land type `protection.flags` is an optional map. Allowed flags are `mob-spawning`, `pvp`, `tnt`, `creeper-explosion`, `fire-spread`, `lava-flow`, `enderpearl`, and `entry`. Values must be `allow` or `deny`. Bundled examples leave flags empty, preserving WorldGuard defaults.

### Storage and backups

SQLite is the default. Configure MySQL under `database.mysql` only when using a MySQL-compatible server. ZIP database backup currently supports SQLite only. `backup.keep-count` defaults to 10; `audit.retention-days` defaults to 365 (`0` disables cleanup).

## Tiếng Việt

Các file cấu hình được tạo trong `plugins/ValoriaLand/`. Lệnh `/landadmin reload` tải lại cấu hình và thông báo đã được kiểm tra.

### Thứ tự áp dụng giá

Giá được chọn theo thứ tự:

1. Giá ghi đè riêng cho đất (`/landadmin setprice <id> <price> [rent|sale]`)
2. Land Type: `rental.default-price` và `ownership.price` trong `land-types/<type>.yml`
3. Giá dự phòng toàn cục: `pricing.global-rental-price` và `pricing.global-sale-price` trong `config.yml`

Giá không được âm và chỉ có tối đa hai chữ số thập phân. Giá toàn cục mặc định là `0`.

### WorldGuard flags

`protection.flags` trong file Land Type là cấu hình tùy chọn. Flag được hỗ trợ: `mob-spawning`, `pvp`, `tnt`, `creeper-explosion`, `fire-spread`, `lava-flow`, `enderpearl`, `entry`. Giá trị chỉ nhận `allow` hoặc `deny`. File mẫu để trống để giữ nguyên mặc định của WorldGuard.

### Lưu trữ và sao lưu

SQLite là mặc định. Chỉ cấu hình MySQL trong `database.mysql` khi sử dụng máy chủ MySQL tương thích. Sao lưu database dạng ZIP hiện chỉ hỗ trợ SQLite. `backup.keep-count` mặc định là 10; `audit.retention-days` mặc định là 365 (`0` để tắt dọn dữ liệu).
