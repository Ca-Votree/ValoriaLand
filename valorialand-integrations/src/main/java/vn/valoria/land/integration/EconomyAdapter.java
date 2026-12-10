package vn.valoria.land.integration;

import java.util.UUID;

public interface EconomyAdapter {
    boolean connect();
    boolean withdraw(UUID player, double amount);
    boolean deposit(UUID player, double amount);
    default double balance(UUID player) { return 0.0; }
    String format(double amount);
}
