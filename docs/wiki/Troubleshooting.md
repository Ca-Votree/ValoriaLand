# Troubleshooting

## English

- **Plugin disables during startup:** confirm WorldGuard, WorldEdit, and Vault are installed and enabled. If economy is enabled, confirm an Economy provider is registered with Vault.
- **Rent or purchase fails:** check `economy.provider`, provider availability, and the player's balance. `NONE` explicitly disables charges.
- **Price appears unexpected:** verify per-land price overrides, then the land type file, then the global fallback. Run `/landadmin info <id>` to view the effective price.
- **WorldGuard debug reports `UNMAPPED`:** no persistent land-to-region mapping exists yet. The land workflow must create one before a region can be diagnosed.
- **Debug reports missing/modified/unavailable:** inspect the named world and region manually. ValoriaLand reports discrepancies and avoids deleting regions it cannot verify as its own.
- **Restore completed but plugin stopped:** restart or re-enable the plugin before gameplay; shutdown prevents stale in-memory state from continuing.
- **Build fails:** use Java 25 and run `.\gradlew.bat clean build test` on Windows.

No live Paper/WorldGuard server test has been completed yet. See the installation guide for the manual validation procedure.

## Tiếng Việt

- **Plugin tự tắt khi khởi động:** kiểm tra WorldGuard, WorldEdit và Vault đã cài/bật. Nếu bật kinh tế, kiểm tra đã có provider Economy đăng ký với Vault.
- **Thuê hoặc mua thất bại:** kiểm tra `economy.provider`, provider và số dư người chơi. `NONE` sẽ tắt thu phí một cách tường minh.
- **Giá hiển thị không như mong đợi:** kiểm tra giá ghi đè của đất, rồi đến file Land Type, sau đó giá dự phòng toàn cục. Dùng `/landadmin info <id>` để xem giá hiệu lực.
- **WorldGuard debug báo `UNMAPPED`:** chưa có mapping đất-region được lưu. Luồng tạo đất cần tạo mapping trước khi có thể kiểm tra region.
- **Debug báo missing/modified/unavailable:** tự kiểm tra world và region được nêu. ValoriaLand báo sai lệch và không xóa region nếu chưa xác minh quyền sở hữu.
- **Plugin dừng sau restore:** khởi động/bật lại plugin trước khi chơi; thao tác dừng giúp tránh dùng trạng thái RAM cũ.
- **Build thất bại:** dùng Java 25 và chạy `.\gradlew.bat clean build test` trên Windows.

Chưa kiểm thử trên máy chủ Paper/WorldGuard thật. Xem hướng dẫn cài đặt để biết quy trình xác minh thủ công.
