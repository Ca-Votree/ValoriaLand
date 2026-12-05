# Public API

Depend on `valorialand-api` only.

```java
ValoriaLandAPI api =
        Bukkit.getServicesManager()
                .getRegistration(ValoriaLandAPI.class)
                .getProvider();
```

Database, economy, and API operations are completed asynchronously. Bukkit objects and Cancellable pre-events must be handled on the server main thread.
