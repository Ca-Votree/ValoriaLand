# ValoriaLand

ValoriaLand is a configurable Paper land rental and ownership framework.

## Build

```powershell
.\gradlew.bat clean build
```

The release JAR is generated at:

```text
valorialand-core\build\libs\ValoriaLand-1.0.0-SNAPSHOT.jar
```

GitHub Actions runs the build and tests on every push and pull request. Successful
pushes to `main` publish the plugin JAR as a prerelease in GitHub Releases.

## Run

Place the JAR in a Paper 1.21.4 server's `plugins` directory, then start the server.
The plugin creates `plugins/ValoriaLand/` configuration and a SQLite database.
