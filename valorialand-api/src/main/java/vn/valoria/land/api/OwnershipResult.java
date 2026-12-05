package vn.valoria.land.api;

import vn.valoria.land.api.model.Ownership;

public record OwnershipResult(boolean success, String messageKey, Ownership ownership) {}
