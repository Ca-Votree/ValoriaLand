package vn.valoria.land.api;

import vn.valoria.land.api.model.Rental;

public record RentalResult(boolean success, String messageKey, Rental rental) {}
