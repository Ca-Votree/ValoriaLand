package vn.valoria.land.api;

public interface ValoriaLandAPI {
    LandAPI getLandAPI();
    RentalAPI getRentalAPI();
    OwnershipAPI getOwnershipAPI();
    TransferAPI getTransferAPI();
    PermissionAPI getPermissionAPI();
    EconomyAPI getEconomyAPI();
    TransactionAPI getTransactionAPI();
    LandTypeAPI getLandTypeAPI();

    default BlockRulesAPI getBlockRulesAPI() { return null; }
    default CustomContentAPI getCustomContentAPI() { return null; }
}
