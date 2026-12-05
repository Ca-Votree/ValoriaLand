# Installation

1. Run a Paper 1.21.4 or compatible server.
2. Install Java 21 or newer.
3. Copy the generated `ValoriaLand-<version>-<build-id>.jar` to `plugins/`.
4. Start the server once to generate configuration.
5. Configure `plugins/ValoriaLand/config.yml`.
6. Restart or run `/landadmin reload`.

## Player commands

The player commands are built into ValoriaLand and do not require Vault, WorldGuard, or another plugin:

GitHub build JAR names include the Actions run number and short commit hash:
`ValoriaLand-1.0.0-SNAPSHOT-build-<run-number>-<short-sha>.jar`.

```text
/land help
/land browse
/land info <id>
/land rent <id>
/land renew <id>
/land buy <id>
/land abandon <id>
/land list
/land members [id]
/land add|remove|trust|untrust <player> [id]
/land role <player> <MEMBER|TRUSTED|VISITOR> [id]
/land transfer <player> [id]
/land language [vi_VN|en_US]
```

Member-management and transfer commands act on a land the player owns or rents. If the player has multiple lands, include its ID. Member and transfer targets must be online. Transfers happen immediately; abandoning a land releases it for others.
