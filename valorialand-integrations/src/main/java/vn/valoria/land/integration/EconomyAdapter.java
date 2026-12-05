package vn.valoria.land.integration;

import java.util.UUID;

public interface EconomyAdapter {
    boolean connect();
    boolean withdraw(UUID player, double amount);
    boolean deposit(UUID player, double amount);
    String format(double amount);
}
