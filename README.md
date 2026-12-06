# ValoriaLand

ValoriaLand is a configurable Paper land rental and ownership framework.
# Installation

1. Run a Paper 26.2 or compatible server.
2. Install Java 25 or newer.
3. Copy the generated `ValoriaLand-<version>-<build-id>.jar` to `plugins/`.
4. Start the server once to generate configuration.
5. Configure `plugins/ValoriaLand/config.yml`.
6. Restart or run `/landadmin reload`.

## Player commands

Player commands are built into ValoriaLand, but WorldGuard, WorldEdit, and Vault remain hard dependencies for startup:

GitHub build JAR names include the Actions run number and short commit hash:
`ValoriaLand-2.0.0-SNAPSHOT-build-<run-number>-<short-sha>.jar`.

```text
/land help
/land version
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
/land language [vi_VN|en_US|default]
```

Member-management and transfer commands act on a land the player owns or rents. If the player has multiple lands, include its ID. Member and transfer targets must be online. Transfers happen immediately; abandoning a land releases it for others.

## Administration commands

Operators can create and manage lands without WorldEdit or another land plugin:

```text
/landadmin pos1
/landadmin pos2
/landadmin create <id>
/landadmin info <id>
/landadmin list
/landadmin setprice <id> <price> [rent|sale]
/landadmin setduration <id> <days>
/landadmin setdeposit <id> <amount>
/landadmin settype <id> <type>
/landadmin enable|disable <id>
/landadmin edit <id> [price|duration|deposit|type|enabled] <value>
/landadmin transfer <id> <player>
/landadmin force-expire|unlock|reset|delete <id>
/landadmin reload
```

Select both corners in the same world before creating a land. The rectangle includes the selected X, Y, and Z block bounds. The default language can be changed in `config.yml`; players can return to it with `/land language default`.


## Build

```powershell
.\gradlew.bat clean build
```

The release JAR is generated at:

```text
valorialand-platform\build\libs\ValoriaLand-2.0.0-SNAPSHOT-local.jar
```

GitHub Actions runs the build and tests on every push and pull request. Successful
pushes to `main` publish the plugin JAR as a prerelease in GitHub Releases.

## Run

Place the JAR in a Paper 26.2 server's `plugins` directory, then start the server.
The plugin creates `plugins/ValoriaLand/` configuration and a SQLite database.
