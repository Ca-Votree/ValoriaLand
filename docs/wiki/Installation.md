# Installation

## English

1. Use Paper 26.2 with Java 25 or newer.
2. Install WorldGuard, WorldEdit, and Vault.
3. If `economy.provider` is `VAULT` (default), install an economy plugin that registers a Vault Economy service. Use `NONE` to disable charges.
4. Download the `ValoriaLand-*.jar` artifact from the repository's latest successful GitHub Actions run or prerelease.
5. Place the JAR in `plugins/` and start the server once.
6. Edit `plugins/ValoriaLand/config.yml`, then restart or use `/landadmin reload`.

The source build command is `./gradlew clean build`. On Windows, use `.\gradlew.bat clean build`.

The plugin declares WorldGuard, WorldEdit, and Vault as hard dependencies even when economy charges are disabled.

## Tiếng Việt

1. Dùng Paper 26.2 với Java 25 trở lên.
2. Cài WorldGuard, WorldEdit và Vault.
3. Nếu `economy.provider` là `VAULT` (mặc định), cần plugin kinh tế đăng ký dịch vụ Vault Economy. Đặt `NONE` để tắt thu phí.
4. Tải artifact `ValoriaLand-*.jar` từ GitHub Actions thành công gần nhất hoặc bản prerelease.
5. Đặt JAR vào thư mục `plugins/` rồi khởi động máy chủ một lần.
6. Chỉnh `plugins/ValoriaLand/config.yml`, sau đó khởi động lại hoặc dùng `/landadmin reload`.

Lệnh build mã nguồn: `./gradlew clean build`. Trên Windows, dùng `.\gradlew.bat clean build`.

Plugin yêu cầu WorldGuard, WorldEdit và Vault kể cả khi đã tắt phí giao dịch.
